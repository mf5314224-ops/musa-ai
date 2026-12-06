package com.musa.ai

import com.google.ai.edge.litertlm.RepetitionPenaltyConfig

/**
 * Fix 8 — generation settings, ONE variable at a time (Correction E +
 * Verdicts 1–2, 2026-12-06).
 *
 * The original bundle (maxOutputToken 2048 + temperature 0.6 + topK 20
 * + topP split) was untestable as one change, so it is staged here:
 * STAGE 1 applies maxOutputToken = 2048 ALONE and keeps every other
 * value at the build52 original (temperature 0.7, topK 40, topP 0.95).
 * The next stages are recorded as constants below — they are NOT
 * applied until the device test of the previous stage is measured
 * (TTFT / Tokens-sec / total tokens / thinking duration / answer
 * duration / Finish Reason / Peak RAM).
 *
 * Staged values (Qwen3 official split, from the ChatGPT reply):
 *  - Stage 2: temperature Thinking ON 0.6 (OFF stays 0.7).
 *  - Stage 3: topK 20 (from 40 — better for the small 1.7B model).
 *  - Stage 4: topP Thinking OFF 0.8 (ON stays 0.95).
 *  - Penalty stage: repetitionPenalty 1.1 — SUPPORTED by
 *    litertlm-android 0.19.1, but NOT in SamplerConfig: the library has
 *    a separate RepetitionPenaltyConfig, passed per-send to
 *    sendMessageAsync (see LlmEngine.generateStreaming). It is
 *    DISABLED by default ([repetitionPenalty] = null) and must be
 *    tested on its own, measuring answer quality vs repetition.
 *
 * maxOutputToken 2048 is a REQUESTED cap, not a guarantee (Verdict 2):
 * ConversationConfig.maxOutputToken is Int? and only requires positive
 * or null, but the real output is capped by the model's CONTEXT
 * capacity — the published Qwen3-1.7B package defaults to Context
 * 4096 tokens, and Total = Prompt + History + Output. A long
 * conversation may leave far less than 2048 for the answer. The trace
 * records finishReason + char counts so the device test can prove
 * whether a full 2048 is ever produced; do NOT claim 2048 is
 * "supported" on this device until the on-phone .litertlm metadata
 * is read. The 2048 raise applies to Qwen3-1.7B ONLY — 0.6B and Gemma
 * stay at 1024 (see LlmEngine.ensureConversation).
 */
data class GenerationConfig(
    val maxOutputToken: Int = 2048,
    val temperatureThinkingOn: Double = 0.7,
    val temperatureThinkingOff: Double = 0.7,
    val topK: Int = 40,
    val topPThinkingOn: Double = 0.95,
    val topPThinkingOff: Double = 0.95,
    /** Null = penalties disabled (default). Set to test one penalty value. */
    val repetitionPenalty: Float? = null,
    val stage: String = STAGE_1_MAX_OUTPUT_ONLY
) {
    /** Per-send penalty config, or null when penalties are disabled. */
    fun penaltyConfig(): RepetitionPenaltyConfig? =
        repetitionPenalty?.let { RepetitionPenaltyConfig(repetitionPenalty = it) }

    companion object {
        const val STAGE_1_MAX_OUTPUT_ONLY = "stage1-max-output-2048-only"

        // Staged values — NOT applied yet (see the class doc).
        const val STAGED_TEMPERATURE_THINKING_ON = 0.6
        const val STAGED_TOP_K = 20
        const val STAGED_TOP_P_THINKING_OFF = 0.8
        const val STAGED_REPETITION_PENALTY = 1.1f

        /** The config this build runs with: stage 1, penalties off. */
        val STAGE_1 = GenerationConfig()
    }
}
