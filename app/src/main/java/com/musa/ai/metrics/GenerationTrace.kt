package com.musa.ai.metrics

import android.util.Log

/**
 * Fix 9 — per-turn generation diagnostic trace (2026-12-06).
 *
 * One trace per turn, so the refusal source can be pinned from evidence
 * instead of guessed: if plannerOutput shows a Reply plan but the
 * displayed output is a tools-refusal, the refusal came from generation
 * (or the final assembly); if operatorAction is a Navigate, the turn was
 * misrouted by the Planner; if reflectorOutput is NoChange/Failed, the
 * Reflector killed a good reply.
 *
 * Fields (follow-up 3 spec): requestId, modelId, route,
 * thinkingEnabled, startTimeMs, firstTokenTimeMs, finishTimeMs,
 * rawCharCount, visibleCharCount, emptyFinal, errorType, finishReason.
 * The trace also keeps the planner / operator / reflector trail
 * (follow-up 2) — same evidence, one record.
 *
 * Privacy: traces stay IN MEMORY ONLY (never written to disk, never
 * uploaded). NO raw thinking text is logged: [rawCharCount] is a COUNT
 * of raw generated chars (thinking included), never the text itself;
 * [displayedFinalOutput] is only what the user actually saw, truncated
 * and PII-redacted. Free-text fields are truncated to 500 chars and
 * passed through the PII redactor by the ViewModel before being stored,
 * so no email / phone / ID / card / key can land in a trace. The Proof
 * dashboard can show `GenerationTraceLog.snapshot()` later — wiring the
 * display is a follow-up, not part of this change.
 *
 * Verdict 2 note: there is no true token count here — LiteRT-LM does
 * not expose one to the app, so the trace records CHAR counts
 * (rawCharCount / visibleCharCount). The device test uses them plus
 * finishReason to judge whether a full 2048-token output is ever
 * produced (chars ≈ 4× tokens for Arabic/English mix, rough only).
 *
 * Limitation (honest): the exact Reflector enum (Confirmed vs NoChange
 * vs Failed) is not threaded through AgentEvent yet — StepDone is
 * recorded as "Confirmed" and StepFailed as "Failed: <detail>". The
 * before/after screen hashes (reflectorInput) are likewise not exposed
 * by the runner yet, so reflectorInput records the step's screen-change
 * expectation instead.
 */
data class GenerationTrace(
    val requestId: String,
    val conversationId: String,
    val modelId: String,
    /**
     * C-033 — the cloud model that actually answered this turn
     * (e.g. "gemini-3.5-flash-lite"), null for on-device turns.
     * [modelId] stays the locally selected model (TurnTrace.modelId is
     * a val set at send() time), so for route=CLOUD this field — not
     * modelId — is the authoritative model. Together with route=CLOUD
     * and finishTimeMs - startTimeMs it records every cloud call.
     */
    val cloudModelId: String? = null,
    /** DIRECT_CHAT | AGENT_TASK | CLOUD */
    val route: String,
    /** Was Thinking ON for this turn's generation (null if no generation ran). */
    val thinkingEnabled: Boolean?,
    val startTimeMs: Long,
    /** send() → first non-empty visible token (null if none arrived). */
    val firstTokenTimeMs: Long?,
    val finishTimeMs: Long?,
    /** Raw generated chars (thinking included) — a COUNT, never text. */
    val rawCharCount: Int?,
    /** Visible chars the user actually saw. */
    val visibleCharCount: Int?,
    /** True when the final visible text was empty (before the fallback). */
    val emptyFinal: Boolean,
    /**
     * Fix C (re-audit) — how many times the library executed a MusaTools
     * function during this turn's generation (null when no generation ran
     * or no stats exist). A large count with an empty answer is the
     * signature of the automatic tool-call loop.
     */
    val toolCallCount: Int?,
    /** Error text / type for failed turns, null otherwise. */
    val errorType: String?,
    /** COMPLETED | COMPLETED_AFTER_THINKING_RETRY | EMPTY_AFTER_RETRY | ERROR | AGENT_FAILED | ... */
    val finishReason: String?,
    /**
     * C-034 — Thinking-retry trail (agent + chat paths). [thinkingWas]
     * is the thinking flag of the FIRST attempt (null if no generation
     * ran); [retryAttempt] is the attempt index that produced the final
     * outcome (0 = first attempt, 1 = after one Thinking-OFF retry);
     * [retryReason] is why a retry happened ("THINKING_OVERFLOW" /
     * "EMPTY_THINKING_RETRY", null when no retry ran); [thoughtChars]
     * is the counted thought-channel length for the turn (null when no
     * stats exist). Counts only — never thought text, never a quality
     * score.
     */
    val thinkingWas: Boolean?,
    val retryAttempt: Int?,
    val retryReason: String?,
    val thoughtChars: Int?,
    /**
     * C-038 — thinking-phase duration in ms (stream start → first
     * visible chunk, from GenStats.thinkingMs; null when thinking
     * was off or no visible chunk arrived). Shown ONLY in the
     * Proof dashboard's advanced performance section, never in
     * the chat bubble. A measurement, never a quality score.
     */
    val thinkingMs: Long?,
    /**
     * C-038 — cloud wait time in ms for route=CLOUD turns: the
     * elapsed time of the Gemini call (all attempts, from
     * CloudCallOutcome.elapsedMs), null for on-device turns.
     * Together with [cloudAttempts] it is the per-request latency
     * record the C-033 follow-up asks for; the multi-request
     * summary (median over recent calls) lives in CloudLatencyLog.
     */
    val cloudElapsedMs: Long?,
    /** C-038 — HTTP attempts for the cloud call (1–2), null for on-device turns. */
    val cloudAttempts: Int?,
    // Planner / operator / reflector trail (PII-redacted, truncated).
    val plannerInput: String?,
    val plannerOutput: String?,
    val operatorAction: String?,
    val toolName: String?,
    val toolResult: String?,
    val reflectorInput: String?,
    val reflectorOutput: String?,
    /** What the user actually saw (truncated, PII-redacted). */
    val displayedFinalOutput: String?,
    val timestampMs: Long
)

/** Mutable per-turn builder; the ViewModel fills it as the turn progresses. */
class TurnTrace(
    val requestId: String,
    val conversationId: String,
    val modelId: String
) {
    var route: String = "UNKNOWN"
    /** C-033 — cloud model id for route=CLOUD turns, null otherwise (see [GenerationTrace.cloudModelId]). */
    var cloudModelId: String? = null
    var thinkingEnabled: Boolean? = null
    val startTimeMs: Long = System.currentTimeMillis()
    var firstTokenTimeMs: Long? = null
    var finishTimeMs: Long? = null
    var rawCharCount: Int? = null
    var visibleCharCount: Int? = null
    var emptyFinal: Boolean = false
    var toolCallCount: Int? = null
    var errorType: String? = null
    var finishReason: String? = null
    /** C-034 — Thinking-retry trail (see GenerationTrace). */
    var thinkingWas: Boolean? = null
    var retryAttempt: Int? = null
    var retryReason: String? = null
    var thoughtChars: Int? = null
    /** C-038 — thinking-phase duration in ms (see GenerationTrace.thinkingMs). */
    var thinkingMs: Long? = null
    /** C-038 — cloud wait time in ms (see GenerationTrace.cloudElapsedMs). */
    var cloudElapsedMs: Long? = null
    /** C-038 — HTTP attempts for the cloud call (see GenerationTrace.cloudAttempts). */
    var cloudAttempts: Int? = null
    var plannerInput: String? = null
    var plannerOutput: String? = null
    var operatorAction: String? = null
    var toolName: String? = null
    var toolResult: String? = null
    var reflectorInput: String? = null
    var reflectorOutput: String? = null
    var displayedFinalOutput: String? = null

    fun toTrace(): GenerationTrace = GenerationTrace(
        requestId = requestId,
        conversationId = conversationId,
        modelId = modelId,
        cloudModelId = cloudModelId,
        route = route,
        thinkingEnabled = thinkingEnabled,
        startTimeMs = startTimeMs,
        firstTokenTimeMs = firstTokenTimeMs,
        finishTimeMs = finishTimeMs ?: System.currentTimeMillis(),
        rawCharCount = rawCharCount,
        visibleCharCount = visibleCharCount,
        emptyFinal = emptyFinal,
        toolCallCount = toolCallCount,
        errorType = errorType,
        finishReason = finishReason,
        thinkingWas = thinkingWas,
        retryAttempt = retryAttempt,
        retryReason = retryReason,
        thoughtChars = thoughtChars,
        thinkingMs = thinkingMs,
        cloudElapsedMs = cloudElapsedMs,
        cloudAttempts = cloudAttempts,
        plannerInput = plannerInput?.take(MAX_TEXT_CHARS),
        plannerOutput = plannerOutput?.take(MAX_TEXT_CHARS),
        operatorAction = operatorAction?.take(MAX_TEXT_CHARS),
        toolName = toolName,
        toolResult = toolResult?.take(MAX_TEXT_CHARS),
        reflectorInput = reflectorInput?.take(MAX_TEXT_CHARS),
        reflectorOutput = reflectorOutput?.take(MAX_TEXT_CHARS),
        displayedFinalOutput = displayedFinalOutput?.take(MAX_TEXT_CHARS),
        timestampMs = System.currentTimeMillis()
    )

    companion object {
        const val MAX_TEXT_CHARS = 500
    }
}

/** In-memory ring (latest 50 traces). Read by the Proof dashboard later. */
object GenerationTraceLog {
    private const val MAX_TRACES = 50
    private val traces = ArrayDeque<GenerationTrace>()

    @Synchronized
    fun add(trace: GenerationTrace) {
        if (traces.size >= MAX_TRACES) traces.removeFirst()
        traces.addLast(trace)
        // P0 fix — the in-memory list is invisible from a bug report:
        // mirror every trace to logcat (counts + reason only, never raw
        // text) so a failed generation can be diagnosed from a capture.
        Log.i(
            "MusaTrace",
            "req=${trace.requestId} route=${trace.route} model=${trace.modelId} " +
                "cloudModel=${trace.cloudModelId ?: "-"} " +
                "thinking=${trace.thinkingEnabled} finish=${trace.finishReason} " +
                "thinkingWas=${trace.thinkingWas} retryAttempt=${trace.retryAttempt} " +
                "retryReason=${trace.retryReason} thoughtChars=${trace.thoughtChars} " +
                "thinkingMs=${trace.thinkingMs} " +
                "cloudElapsedMs=${trace.cloudElapsedMs} cloudAttempts=${trace.cloudAttempts} " +
                "rawChars=${trace.rawCharCount} visibleChars=${trace.visibleCharCount} " +
                "emptyFinal=${trace.emptyFinal} toolCalls=${trace.toolCallCount} " +
                "error=${trace.errorType}"
        )
    }

    @Synchronized
    fun snapshot(): List<GenerationTrace> = traces.toList()

    @Synchronized
    fun clear() {
        traces.clear()
    }
}
