package com.musa.ai.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.musa.ai.LiquidGlassCard
import com.musa.ai.ui.theme.MusaColors

// Gemini Batch3 block 75, adapted to the real repo (2026-12-15):
// - LocalAccentColor does not exist (Batch2 verified) -> accent is
//   MaterialTheme.colorScheme.primary. MusaColors.TextPrimary/TextSecondary
//   are not in the real ui/theme/Color.kt -> onSurface / onSurfaceVariant,
//   which also keeps WCAG AA contrast in BOTH light and dark themes
//   (Gemini's hardcoded dark hexes would fail on the light palette).
//   MusaColors.Success / Error are real and kept.
// - LiquidGlassIconButton does not exist -> a real 48dp Material3 IconButton
//   (48dp touch target, TalkBack label) around a 20dp icon.
// - The whole card sits in the real LiquidGlassCard (root package
//   com.musa.ai, DesignSystem.kt) instead of hand-rolled glass hexes.
// - Parser additionally accepts a JSON-ish contract object
//   ({"summary":..,"completed":[..],"notCompleted":[..],"evidence":..,
//   "nextStep":..}) with a dependency-free extractor, so it stays unit-
//   testable on the JVM (org.json stubs throw there). Anything that is
//   neither contract markdown nor that JSON shape parses to null and the
//   caller falls back to plain markdown rendering.

data class ParsedResponseContract(
    val summary: String,
    val completedItems: List<String>,
    val notCompletedItems: List<String>,
    val evidence: String,
    val nextStep: String?
)

object ResponseContractParser {
    private val SUMMARY_REGEX = Regex("\\*\\*الخلاصة:\\*\\*\\s*(.+)")
    private val EVIDENCE_REGEX =
        Regex("\\*\\*الدليل:\\*\\*\\s*([\\s\\S]+?)(?=\\n\\n\\*\\*الخطوة التالية:\\*\\*|\\Z)")
    private val NEXT_STEP_REGEX = Regex("\\*\\*الخطوة التالية:\\*\\*\\s*(.+)")

    /** Null when [raw] is not a recognisable contract (caller: plain text). */
    fun parseOrNull(raw: String): ParsedResponseContract? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return if (text.startsWith("{")) parseJsonOrNull(text) else parseMarkdownOrNull(text)
    }

    private fun parseMarkdownOrNull(markdown: String): ParsedResponseContract? {
        if (!markdown.contains("**الخلاصة:**") || !markdown.contains("**الدليل:**")) return null
        val summary = SUMMARY_REGEX.find(markdown)?.groupValues?.get(1)?.trim().orEmpty()
        val evidence = EVIDENCE_REGEX.find(markdown)?.groupValues?.get(1)?.trim().orEmpty()
        if (summary.isBlank() || evidence.isBlank()) return null

        val completed = mutableListOf<String>()
        val notCompleted = mutableListOf<String>()
        markdown.lines().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("- تم:") -> completed.add(trimmed.removePrefix("- تم:").trim())
                trimmed.startsWith("- لم يتم:") ->
                    notCompleted.add(trimmed.removePrefix("- لم يتم:").trim())
            }
        }
        val nextStep = NEXT_STEP_REGEX.find(markdown)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotBlank() }

        return ParsedResponseContract(summary, completed, notCompleted, evidence, nextStep)
    }

    private fun parseJsonOrNull(json: String): ParsedResponseContract? {
        val summary = jsonStringField(json, "summary")?.trim().orEmpty()
        val evidence = jsonStringField(json, "evidence")?.trim().orEmpty()
        if (summary.isBlank() || evidence.isBlank()) return null
        return ParsedResponseContract(
            summary = summary,
            completedItems = jsonStringArrayField(json, "completed"),
            notCompletedItems = jsonStringArrayField(json, "notCompleted"),
            evidence = evidence,
            nextStep = jsonStringField(json, "nextStep")?.trim()?.takeIf { it.isNotBlank() }
        )
    }

    /** Extracts `"key": "value"` (with basic \" \\ \n unescaping), or null. */
    private fun jsonStringField(json: String, key: String): String? {
        val pattern = Regex(
            "\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\""
        )
        val raw = pattern.find(json)?.groupValues?.get(1) ?: return null
        return unescapeJson(raw)
    }

    /** Extracts `"key": ["a", "b"]` string items; empty when absent. */
    private fun jsonStringArrayField(json: String, key: String): List<String> {
        val arrayPattern = Regex(
            "\"" + Regex.escape(key) + "\"\\s*:\\s*\\[([\\s\\S]*?)]"
        )
        val body = arrayPattern.find(json)?.groupValues?.get(1) ?: return emptyList()
        return Regex("\"((?:\\\\.|[^\"\\\\])*)\"").findAll(body)
            .map { unescapeJson(it.groupValues[1]).trim() }
            .filter { it.isNotEmpty() }
            .toList()
    }

    private fun unescapeJson(raw: String): String = raw
        .replace("\\n", "\n")
        .replace("\\t", "\t")
        .replace("\\\"", "\"")
        .replace("\\\\", "\\")
}

/**
 * بطاقة عقد الرد المنظّم: خلاصة بارزة، ما تم/ما لم يتم، دليل موضوعي قابل
 * للطي والنسخ، وخطوة تالية قابلة للتنفيذ. كل هدف لمس ≥ 48dp، وكل عنصر
 * له وصف TalkBack، والألوان من الثيم (تباين WCAG AA في الفاتح والداكن).
 */
@Composable
fun StructuredResponseContractCard(
    contract: ParsedResponseContract,
    onCopyEvidence: (String) -> Unit,
    onExecuteNextStep: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val onSurface = MaterialTheme.colorScheme.onSurface
    var evidenceExpanded by remember(contract.evidence) { mutableStateOf(false) }

    LiquidGlassCard(modifier = modifier.testTag("response-contract-card")) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {

            // 1) بطاقة الخلاصة البارزة
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                    .border(BorderStroke(1.dp, accent.copy(alpha = 0.45f)), RoundedCornerShape(14.dp))
                    .padding(12.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = "الخلاصة: ${contract.summary}"
                    },
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "الخلاصة",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
                Text(
                    text = contract.summary,
                    style = MaterialTheme.typography.bodyLarge,
                    color = onSurface,
                    modifier = Modifier.testTag("contract-summary-text")
                )
            }

            // 2) قائمة ما تم / ما لم يتم بوضوح بصري وصوتي لـ TalkBack
            if (contract.completedItems.isNotEmpty() || contract.notCompletedItems.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .border(
                            BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                            RoundedCornerShape(14.dp)
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    contract.completedItems.forEach { item ->
                        ContractItemRow(
                            item = item,
                            done = true,
                            textColor = onSurface
                        )
                    }
                    contract.notCompletedItems.forEach { item ->
                        ContractItemRow(
                            item = item,
                            done = false,
                            textColor = onSurface
                        )
                    }
                }
            }

            // 3) كبسولة الدليل الموضوعي القابلة للتوسيع + زر نسخ 48dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MusaColors.Success.copy(alpha = 0.13f))
                    .border(
                        BorderStroke(1.dp, MusaColors.Success.copy(alpha = 0.32f)),
                        RoundedCornerShape(14.dp)
                    )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("contract-evidence-toggle")
                        .semantics {
                            contentDescription = "عرض الدليل الموضوعي"
                            stateDescription = if (evidenceExpanded) "موسّع" else "مطوي"
                        }
                        .clickable(role = Role.Button) { evidenceExpanded = !evidenceExpanded }
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = MusaColors.Success,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "الدليل الموضوعي",
                        style = MaterialTheme.typography.labelLarge,
                        color = onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { onCopyEvidence(contract.evidence) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("contract-evidence-copy")
                            .semantics { contentDescription = "نسخ الدليل الموضوعي" }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Icon(
                        imageVector = if (evidenceExpanded) {
                            Icons.Rounded.ExpandLess
                        } else {
                            Icons.Rounded.ExpandMore
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
                AnimatedVisibility(visible = evidenceExpanded) {
                    Text(
                        text = contract.evidence,
                        style = MaterialTheme.typography.bodyMedium,
                        color = onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("contract-evidence-body")
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    )
                }
            }

            // 4) شريط الخطوة التالية (بلمس 48dp عند وجود إجراء)
            val nextStep = contract.nextStep?.takeIf { it.isNotBlank() }
            if (nextStep != null) {
                val clickableModifier = if (onExecuteNextStep != null) {
                    Modifier.clickable(role = Role.Button) { onExecuteNextStep(nextStep) }
                } else {
                    Modifier
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.40f))
                        .border(
                            BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
                            RoundedCornerShape(14.dp)
                        )
                        .then(clickableModifier)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("contract-next-step")
                        .semantics(mergeDescendants = true) {
                            contentDescription = if (onExecuteNextStep != null) {
                                "تنفيذ الخطوة التالية: $nextStep"
                            } else {
                                "الخطوة التالية: $nextStep"
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "الخطوة التالية: $nextStep",
                        style = MaterialTheme.typography.bodyMedium,
                        color = onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun ContractItemRow(
    item: String,
    done: Boolean,
    textColor: androidx.compose.ui.graphics.Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = if (done) "تم: $item" else "لم يتم: $item"
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel,
            contentDescription = null,
            tint = if (done) MusaColors.Success else MusaColors.Error,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = item,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor
        )
    }
}
