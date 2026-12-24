package com.musa.ai.shadow

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Parses raw local-model output into exactly ONE [ShadowStepSuggestion].
 *
 * One-step enforcement lives here as well as in the controller: a reply
 * containing an array of actions, or more than one JSON action object,
 * is rejected whole — the trial never queues a plan. Unknown action
 * names (send_message, delete, pay, shell, ...) are rejected by name,
 * before the safety gate even sees them.
 */
object ShadowSuggestionParser {

    sealed class ParseResult {
        data class Parsed(val suggestion: ShadowStepSuggestion) : ParseResult()
        data class Rejected(val category: ShadowBlockCategory, val reasonAr: String) : ParseResult()
    }

    fun parse(
        rawModelText: String,
        task: String,
        stepIndex: Int,
        modelLabelAr: String,
        nowMs: Long = System.currentTimeMillis()
    ): ParseResult {
        val cleaned = stripThinkBlocks(rawModelText).trim()
        if (cleaned.isEmpty()) {
            return rejected("النموذج ما ردش بحاجة — مفيش خطوة.")
        }

        // An array means a multi-step plan. The trial is one step only.
        if (cleaned.startsWith("[")) {
            val array = runCatching { JSONArray(cleaned) }.getOrNull()
            if (array != null && array.length() != 1) {
                return rejected(
                    "النموذج اقترح ${array.length()} خطوات مرة واحدة — التجربة خطوة واحدة بس كل مرة."
                )
            }
        }

        val jsonObjects = extractJsonObjects(cleaned)
        if (jsonObjects.isEmpty()) {
            return rejected("رد النموذج مش بصيغة خطوة مفهومة — مفيش تنفيذ.")
        }
        if (jsonObjects.size > 1) {
            return rejected(
                "النموذج اقترح أكتر من خطوة في رد واحد — التجربة خطوة واحدة بس كل مرة."
            )
        }

        val json = runCatching { JSONObject(jsonObjects.single()) }.getOrNull()
            ?: return rejected("رد النموذج مش JSON سليم — مفيش تنفيذ.")

        // Nested plan fields are a multi-step attempt too.
        for (planField in listOf("steps", "actions", "plan")) {
            val nested = json.optJSONArray(planField)
            if (nested != null && nested.length() > 1) {
                return rejected(
                    "النموذج اقترح خطة من ${nested.length()} خطوات — التجربة خطوة واحدة بس كل مرة."
                )
            }
        }

        val actionName = json.optString("action_type", json.optString("action", ""))
            .trim().lowercase()
        val actionType = ShadowActionType.fromWireName(actionName)
            ?: return ParseResult.Rejected(
                ShadowBlockCategory.DANGEROUS_ACTION,
                "النموذج اقترح فعل مش مسموح في التجربة («$actionName») — مرفوض تمامًا."
            )

        val suggestion = ShadowStepSuggestion(
            id = UUID.randomUUID().toString(),
            task = task.take(ShadowTrialLimits.MAX_TASK_CHARS),
            stepIndex = stepIndex,
            actionType = actionType,
            targetLabel = json.optString("target_label", "")
                .ifBlank { json.optString("label", "") }
                .trim().take(ShadowTrialLimits.MAX_LABEL_CHARS).ifBlank { null },
            targetPackage = json.optString("target_package", "")
                .ifBlank { json.optString("package", "") }
                .trim().lowercase().ifBlank { null },
            textToType = json.optString("text", "").trim()
                .take(ShadowTrialLimits.MAX_TYPED_TEXT_CHARS + 1).ifBlank { null },
            reasonAr = json.optString("reason_ar", json.optString("reason", ""))
                .trim().take(200)
                .ifBlank { "النموذج ما كتبش سبب." },
            modelLabelAr = modelLabelAr,
            createdAtMs = nowMs
        )
        return ParseResult.Parsed(suggestion)
    }

    private fun rejected(reasonAr: String) =
        ParseResult.Rejected(ShadowBlockCategory.MALFORMED_SUGGESTION, reasonAr)

    private fun stripThinkBlocks(text: String): String =
        text.replace(Regex("(?s)<think>.*?</think>"), " ")
            .replace("```json", " ")
            .replace("```", " ")

    /**
     * Extracts top-level `{...}` objects, respecting quoted strings.
     * Used only to count how many actions the model proposed.
     */
    private fun extractJsonObjects(text: String): List<String> {
        val objects = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            objects += text.substring(start, i + 1)
                            start = -1
                        }
                    }
                }
            }
        }
        return objects
    }
}
