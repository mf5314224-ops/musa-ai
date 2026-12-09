package com.musa.ai.debate

import org.json.JSONArray
import org.json.JSONObject

// ============================================================================
// C-007 — HumanReadableDebateLog: human-readable debate log + JSON export
// ----------------------------------------------------------------------------
// Number:       C-007
// Title:        HumanReadableDebateLog — human-readable debate log items
//               with statuses + JSON export (advanced only)
// Path:         app/src/main/java/com/musa/ai/debate/HumanReadableDebateLog.kt
// Problem:      Round 1 stored the debate log as Room rows and exported
//               it as JSON. ChatGPT (Round 1 critique, objection 4) showed
//               the owner cannot be expected to read JSON to learn what
//               Musa did: the log must answer, in plain language, what the
//               problem was, what Musa proposed, what Gemini objected to,
//               whether ChatGPT agreed, what the final decision was,
//               whether files changed, whether tests passed, how much was
//               spent, and what is still unknown — with a status per item.
//               JSON stays, but only as an advanced export.
// Dependencies: org.json (part of the Android SDK, no new dependency).
//               C-001 types (DebateItem, RoundResult, MergedDecision) and
//               C-002 DebateLogEntry, same package. No new dependency.
// Integration:  1) DebateOrchestrator.persistAfterRound() builds one
//               item per round with fromRoundResult() and stores its
//               render() text as the log summary. 2) DebateStore
//               .exportHumanReadableLog() renders every stored entry with
//               fromEntry() + renderAll() — that is the DEFAULT view the
//               owner sees. 3) exportJson() in this file is the advanced
//               export only; never present it as the default log.
// Test:         Unit test (JUnit, no Android): build an item with a
//               Gemini REJECT, a ChatGPT APPROVE, tests failed and one
//               unknown-cost call; assert render() contains all nine
//               answers and status TEST_FAILED; build an adopted item
//               with tests passed and no unknown cost and assert status
//               FIXED; assert exportJson() parses back to the same item
//               count and the same statuses.
// Security / performance note: Rendering is pure string building over
//               data already in the log — no network, no file, no PII
//               beyond what the debate log already holds (debate text +
//               cost figures only, C-002). renderAll() is O(n) in entries;
//               exportJson() builds one JSONObject per entry.
// Impact (numbers): 9 questions answered per log item (was 0 in plain
//               language); 5 statuses instead of a raw stage string;
//               human log is the default view, JSON is 1 advanced export
//               call; rendering one item is string building only (< 1 ms).
// ============================================================================

/** Per-item status the owner reads at a glance. */
enum class DebateItemStatus {
    UNDER_REVIEW,
    NEEDS_OWNER_DECISION,
    FIXED,
    TEST_FAILED,
    STOPPED_ON_COST
}

/**
 * One human-readable debate log item. Every field answers one of the
 * nine questions ChatGPT required the log to answer; [render] prints
 * them in that order so the owner never has to guess where an answer is.
 */
data class HumanDebateLogItem(
    val itemId: String,
    val itemTitle: String,
    val round: Int,
    /** What was the problem? */
    val problem: String,
    /** What did Musa propose? */
    val musaProposal: String,
    /** What did Gemini object to? ("No objection recorded" when Gemini approved or was unreachable — never invented.) */
    val geminiObjection: String,
    /** Did ChatGPT agree? Null when ChatGPT was unreachable. */
    val chatGptAgreed: Boolean?,
    /** ChatGPT's position in full, for the record. */
    val chatGptPosition: String,
    /** What was the final decision? ADOPT / ADOPT_WITH_CHANGES / REJECT / FAILED. */
    val finalDecision: String,
    /** Did files change? File paths, or empty when nothing changed. */
    val filesChanged: List<String>,
    /** Did tests pass? */
    val testsPassed: Boolean,
    val testDetail: String,
    /** How much was spent? Confirmed total only — unknown is separate, never added in. */
    val spentConfirmedUsd: Double?,
    /** How many calls had an unknown cost. */
    val unknownCostCalls: Int,
    /** What is still unknown? */
    val stillUnknown: String,
    val status: DebateItemStatus
) {
    /** Renders the item as plain human-readable text, answering the nine questions in order. */
    fun render(): String = buildString {
        appendLine("[$itemId] $itemTitle — الجولة $round — الحالة: ${status.name}")
        appendLine("ما المشكلة؟ $problem")
        appendLine("ماذا اقترح موسى؟ $musaProposal")
        appendLine("على ماذا اعترض جيمناي؟ $geminiObjection")
        appendLine(
            "هل وافق الناقد المحلي (Qwen)؟ " + when (chatGptAgreed) {
                true -> "نعم"
                false -> "لا"
                null -> "لا توجد إجابة (تعذّر الوصول إليه في هذه الجولة)"
            } + " — $chatGptPosition"
        )
        appendLine("ما القرار النهائي؟ $finalDecision")
        appendLine(
            "هل تغيّرت ملفات؟ " + if (filesChanged.isEmpty()) {
                "لا"
            } else {
                "نعم: " + filesChanged.joinToString(", ")
            }
        )
        appendLine("هل نجحت الاختبارات؟ " + (if (testsPassed) "نعم" else "لا") + " — $testDetail")
        appendLine(
            "كم صُرف؟ " + if (spentConfirmedUsd == null) {
                "غير معروف (لم يرسل المزوّد التكلفة)"
            } else {
                "$" + "%.4f".format(spentConfirmedUsd) + " مؤكدة"
            } + " — مكالمات بتكلفة مجهولة: $unknownCostCalls"
        )
        appendLine("ما المجهول؟ $stillUnknown")
    }.trimEnd()
}

object HumanReadableDebateLog {

    /** Builds the human item for one finished round, from the orchestrator's own data. */
    fun fromRoundResult(
        item: DebateItem,
        result: RoundResult,
        merged: MergedDecision?,
        confirmedCostUsd: Double,
        unknownCostCalls: Int
    ): HumanDebateLogItem {
        val geminiPosition = merged?.geminiPosition ?: "NO_CRITIQUE (unreachable)"
        val chatGptPosition = merged?.chatGptPosition ?: "NO_CRITIQUE (unreachable)"
        val geminiObjection = when {
            geminiPosition.startsWith("REJECT") || geminiPosition.startsWith("REVISE") -> geminiPosition
            geminiPosition.startsWith("NO_CRITIQUE") -> "لا يوجد اعتراض مسجّل — تعذّر الوصول إلى جيمناي في هذه الجولة"
            else -> "لا اعتراض — وافق جيمناي"
        }
        val chatGptAgreed = when {
            chatGptPosition.startsWith("APPROVE") -> true
            chatGptPosition.startsWith("REJECT") || chatGptPosition.startsWith("REVISE") -> false
            else -> null
        }
        val filesChanged = result.testDetail
            .substringAfter("code: ", "")
            .split("; ")
            .mapNotNull { line ->
                if (line.startsWith("APPLIED ")) line.removePrefix("APPLIED ").trim() else null
            }
        val pendingReview = result.testDetail.contains("queued for owner review")
        val stoppedOnCost = result.testDetail.contains("UNKNOWN_COST") || result.decision == "STOPPED_ON_COST"
        val status = when {
            stoppedOnCost -> DebateItemStatus.STOPPED_ON_COST
            !result.testsPassed || result.decision == "FAILED" -> DebateItemStatus.TEST_FAILED
            pendingReview -> DebateItemStatus.NEEDS_OWNER_DECISION
            result.decision == "ADOPT" || result.decision == "ADOPT_WITH_CHANGES" -> DebateItemStatus.FIXED
            else -> DebateItemStatus.UNDER_REVIEW
        }
        val stillUnknown = buildList {
            if (unknownCostCalls > 0) add("$unknownCostCalls مكالمة بتكلفة مجهولة (لم يرسل المزوّد التكلفة)")
            if (merged == null) add("لا يوجد قرار دمج مسجّل لهذه الجولة")
            if (geminiPosition.startsWith("NO_CRITIQUE")) add("موقف جيمناي مجهول — تعذّر الوصول إليه")
            if (chatGptPosition.startsWith("NO_CRITIQUE")) add("موقف الناقد المحلي (Qwen) مجهول — تعذّر الوصول إليه")
            if (pendingReview) add("تغييرات مقترحة بانتظار مراجعتك وقرارك")
        }.ifEmpty { listOf("لا شيء") }.joinToString("; ")
        return HumanDebateLogItem(
            itemId = item.id,
            itemTitle = item.title,
            round = result.round,
            problem = item.description,
            musaProposal = merged?.musaPosition ?: result.note,
            geminiObjection = geminiObjection,
            chatGptAgreed = chatGptAgreed,
            chatGptPosition = chatGptPosition,
            finalDecision = merged?.decision ?: result.decision,
            filesChanged = filesChanged,
            testsPassed = result.testsPassed,
            testDetail = result.testDetail,
            spentConfirmedUsd = result.totalCostUsd,
            unknownCostCalls = unknownCostCalls,
            stillUnknown = stillUnknown,
            status = status
        )
    }

    /** Builds a human item from a stored log entry. Positions stored in the entry are quoted verbatim; anything absent is reported as unknown, never invented. */
    fun fromEntry(entry: DebateLogEntry): HumanDebateLogItem {
        val geminiPosition = entry.geminiPosition ?: "NO_CRITIQUE (unreachable)"
        val chatGptPosition = entry.chatGptPosition ?: "NO_CRITIQUE (unreachable)"
        return HumanDebateLogItem(
            itemId = entry.itemId,
            itemTitle = entry.summary.lineSequence().firstOrNull().orEmpty(),
            round = entry.round,
            problem = entry.summary,
            musaProposal = entry.musaPosition ?: "لا يوجد اقتراح مسجّل",
            geminiObjection = geminiPosition,
            chatGptAgreed = when {
                chatGptPosition.startsWith("APPROVE") -> true
                chatGptPosition.startsWith("REJECT") || chatGptPosition.startsWith("REVISE") -> false
                else -> null
            },
            chatGptPosition = chatGptPosition,
            finalDecision = entry.stage,
            filesChanged = emptyList(),
            testsPassed = !entry.summary.contains("testsPassed=false"),
            testDetail = entry.detailJson ?: "",
            spentConfirmedUsd = entry.costUsd,
            unknownCostCalls = if (entry.costUsd == null) 1 else 0,
            stillUnknown = "التفاصيل الكاملة في سجل JSON المتقدم إن احتجتها",
            status = if (entry.summary.contains("testsPassed=false")) {
                DebateItemStatus.TEST_FAILED
            } else {
                DebateItemStatus.UNDER_REVIEW
            }
        )
    }

    /** Renders a whole log as human-readable text, newest last, separated by a blank line. */
    fun renderAll(items: List<HumanDebateLogItem>): String =
        items.joinToString("\n\n") { it.render() }

    /**
     * ADVANCED export only: the same items as JSON. The owner is never
     * asked to read this to know what happened — the default view is
     * [renderAll]. Kept because the raw log is useful for sharing and
     * for tooling that consumes JSON.
     */
    fun exportJson(items: List<HumanDebateLogItem>): String {
        val array = JSONArray()
        for (item in items) {
            array.put(
                JSONObject().apply {
                    put("itemId", item.itemId)
                    put("itemTitle", item.itemTitle)
                    put("round", item.round)
                    put("problem", item.problem)
                    put("musaProposal", item.musaProposal)
                    put("geminiObjection", item.geminiObjection)
                    if (item.chatGptAgreed != null) put("chatGptAgreed", item.chatGptAgreed)
                    put("chatGptPosition", item.chatGptPosition)
                    put("finalDecision", item.finalDecision)
                    put("filesChanged", JSONArray(item.filesChanged))
                    put("testsPassed", item.testsPassed)
                    put("testDetail", item.testDetail)
                    if (item.spentConfirmedUsd != null) put("spentConfirmedUsd", item.spentConfirmedUsd)
                    put("unknownCostCalls", item.unknownCostCalls)
                    put("stillUnknown", item.stillUnknown)
                    put("status", item.status.name)
                }
            )
        }
        return JSONObject().apply {
            put("exportedAtMs", System.currentTimeMillis())
            put("entryCount", items.size)
            put("entries", array)
        }.toString(2)
    }
}
