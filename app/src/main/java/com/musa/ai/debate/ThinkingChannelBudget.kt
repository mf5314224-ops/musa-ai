package com.musa.ai.debate

import android.os.SystemClock
import com.google.ai.edge.litertlm.Channel
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ThinkingConfig

// ============================================================================
// C-026 — ThinkingChannelBudget: thought-channel read + token/wall-clock
// thinking budget (replaces the 2048-char abort as the real fix)
// ----------------------------------------------------------------------------
// Number:       C-026
// Title:        ThinkingChannelBudget — thought-channel read + token
//               budget (512) + wall-clock cap (25s) for thinking
// Path:         app/src/main/java/com/musa/ai/debate/ThinkingChannelBudget.kt
// Problem:      The 2048-char thinking abort (THINKING_CHAR_CAP in
//               ThinkParser.kt) stops the 504.8-second freeze, but it is
//               the wrong fix: 2048 Arabic chars are ~600-900 tokens, so
//               aborting and retrying with Thinking OFF pays the prefill
//               twice and throws away 600-900 generated tokens. Gemini's
//               Round 1 verdict (question 2) is: the char abort stays
//               ONLY as a temporary emergency brake; the mandatory
//               replacement is (1) reading the thought channel and
//               (2) a token budget and a wall-clock cap for thinking
//               instead of counting characters, with the output cap set
//               explicitly so generation cannot hit the 4096 context cap.
// Support — VERIFIED, not assumed (web search 2026-12-06, official
// LiteRT-LM Android guide, developers.google.com/edge/litert-lm/
// android, "Thinking and Reasoning"): litertlm-android supports a
// dedicated "thought" channel — ThinkingConfig(enableThinking,
// thinkingTokenBudget) configures it, and the reasoning tokens arrive
// in response.channels["thought"], separate from the answer text. The
// project's own LlmEngine.kt records the same verification against
// the 0.19.1 Config.kt/Engine.kt sources. The channel IS supported in
// 0.19.1 — no fallback for a missing channel is needed.
// HONEST CORRECTION on maxNumTokens: the task asked for maxNumTokens
// set explicitly in EngineConfig — but the Kotlin EngineConfig in
// litertlm-android 0.19.1 HAS NO maxNumTokens parameter. The official
// guide's EngineConfig takes modelPath / backend / cacheDir /
// visionBackend / audioBackend only, and the project's call site
// (LlmEngine.kt) uses modelPath / backend / cacheDir only.
// "maxNumTokens" is an iOS-side name (per the litert-community
// LFM2.5-1.2B card: "on iOS set maxNumTokens to 1024"). Inventing an
// EngineConfig.maxNumTokens argument in Kotlin would not compile.
// The equivalent explicit cap in the Kotlin API is
// ConversationConfig.maxOutputToken — already set explicitly
// (2048 for Qwen3-1.7B, 1024 for 0.6B/Gemma) — and this file adds the
// context-fit check (prompt + history + maxOutput <= 4096) so the
// 4096 context cap is respected by arithmetic, not by hope.
// CONFLICT, stated plainly: the app currently DISABLES channels on
// purpose (LlmEngine.kt, build61 P0 fix: channels = emptyList()).
// With channels enabled, output arrived split into Message.channels
// and Message.toString() returned contents only, so every generation
// came back EMPTY. Enabling the thought channel therefore REQUIRES
// the LlmEngine.kt change (channels = thoughtChannelList() + read
// the thought via extractThought, never via toString()) — that change
// is owned by the separate fix subagent and is NOT made here. This
// file is the budget + channel-reading policy that change calls.
// C-030 ACTIVATION (2026-12-06) — the LlmEngine.kt change above IS
// now made (C-030): channels = channelsForThinking(thinking) +
// thinkingConfig(enabled = thinking) + extractThought/extractAnswer
// in the streaming loop + the 25s WallClock cap. The CONFLICT with
// the P0 fix is CLOSED by evidence, not by assumption: the build61
// root cause was .sample(40) dropping Done (ChatViewModel.kt,
// re-audit fix 2026-12-06), NOT channels — proven by Mahmoud's own
// use of build75: two real answers with stats, zero empty rows,
// zero "لم يصل رد واضح". Disabling channels is therefore no longer
// a survival requirement; it was a precaution whose supposed cause
// is disproven. All P0 guarantees are kept by C-030 (answer from
// content via extractAnswer/toString(), visibleChunkText safety
// net, thought counted only, never shown or logged).
// Known 0.19.1 hazard (documented in the litert-community
// Qwen3.5-35B-A3B card, 0.19.1): multi-turn chat with thinking ON
// and the default filter_channel_content_from_kv_cache=true can run
// a later turn's thought to the token limit without an answer. The
// 512-token budget caps that damage; single-turn generations (like
// debate proposals) are unaffected.
// Dependencies: litertlm-android 0.19.1 (already in the app —
//               ThinkingConfig, Message.channels), Android SDK
//               (SystemClock). No new dependency.
// Integration:  1) LlmEngine.kt — DONE in C-030 (2026-12-06):
//               channels = ThinkingChannelBudget.channelsForThinking
//               (thinking) and the thought is read with extractThought()
//               in the streaming loop; the answer still comes from
//               extractAnswer() (Message.toString()), never the
//               thought channel. 2) In ensureConversation, pass
//               thinkingConfig = ThinkingChannelBudget.thinkingConfig
//               (enabled = thinking) (same 512 budget already wired
//               there, now owned here; budget 0 when thinking is off,
//               exactly as before).
//               3) Keep maxOutputToken explicit from the budget (2048
//               for Qwen3-1.7B, 1024 otherwise); never rely on a
//               default. 4) Enforce the 25s wall-clock cap in the
//               streaming loop with WallClock: when exceeded(), abort
//               the stream and retry once with Thinking OFF (the
//               existing retry path) — do not wait for the token
//               budget alone. 5) Keep THINKING_CHAR_CAP = 2048 in
//               ThinkParser.kt as the EMERGENCY BRAKE ONLY until the
//               proof test below passes; removing it is a later item,
//               not this one. 6) Call fitsInContext() before sending
//               whenever prompt/history token counts are known; when
//               they are unknown, skip the check — never invent counts.
// Test:         Unit tests (JUnit, no Android): fitsInContext(1000,
//               500, 2048) == true; fitsInContext(3000, 500, 2048) ==
//               false (5548 > 4096); emergencyBrakeTripped(2048) ==
//               false; emergencyBrakeTripped(2049) == true;
//               WallClock(capMs = 0).exceeded() == true immediately;
//               ThinkingBudget(thinkingTokenBudget = 0) throws
//               (a zero budget disables thinking — it must be set
//               through ThinkingConfig directly, not smuggled in as a
//               budget). On-device proof (the gate for removing the
//               emergency brake): the physics 1000+ word prompt with
//               Thinking ON completes WITH an answer, thinking time
//               <= 25s wall-clock, and the 2048-char abort never trips.
//               With channels enabled, extractThought() returns the
//               reasoning and extractAnswer() returns the answer with
//               no <think> text in it.
// Security / performance note: Thought text is reasoning, not an
//               answer: it is never shown in the UI, never logged in
//               full (GenerationTrace counts only), and never sent
//               anywhere — it stays on the device. The budget is the
//               performance fix: thinking is capped at 512 tokens AND
//               25s wall-clock, so the 504.8s burn cannot recur; the
//               char abort remains only as the last-resort brake. No
//               network, no file, no permission, no new dependency.
// Impact (numbers): thinking capped at 512 tokens (was: unlimited
//               until the char abort fired) + 25s wall-clock (was:
//               504.8s observed); maxOutputToken 2048 explicit against
//               a 4096 context (prompt + history + output checked by
//               fitsInContext); the 2048-char abort stays ONLY as the
//               emergency brake until the on-device proof passes; 0
//               invented EngineConfig parameters.
// ============================================================================

/**
 * The thinking budget. Defaults are the council-mandated values:
 * 512 thinking tokens, 25s wall-clock, 2048 max output tokens
 * against a 4096-token context (Qwen3-1.7B default).
 */
data class ThinkingBudget(
    /** Maximum reasoning tokens. 512 is the budget already wired in LlmEngine (Correction E). */
    val thinkingTokenBudget: Int = ThinkingChannelBudget.DEFAULT_THINKING_TOKEN_BUDGET,
    /** Wall-clock cap for the thinking phase. 25s is Gemini's mandated cap (Round 1, question 2). */
    val wallClockCapMs: Long = ThinkingChannelBudget.DEFAULT_WALL_CLOCK_CAP_MS,
    /** Explicit output cap (ConversationConfig.maxOutputToken). 2048 for Qwen3-1.7B, 1024 otherwise. */
    val maxOutputToken: Int = ThinkingChannelBudget.DEFAULT_MAX_OUTPUT_TOKEN,
    /** Model context window in tokens. 4096 is the Qwen3-1.7B default (Prompt + History + Output). */
    val contextTokens: Int = ThinkingChannelBudget.DEFAULT_CONTEXT_TOKENS
) {
    init {
        require(thinkingTokenBudget > 0) {
            "thinkingTokenBudget must be positive: 0 disables thinking and belongs in ThinkingConfig directly, not in a budget."
        }
        require(wallClockCapMs > 0) { "wallClockCapMs must be positive." }
        require(maxOutputToken > 0) { "maxOutputToken must be positive." }
        require(contextTokens > maxOutputToken) {
            "contextTokens ($contextTokens) must exceed maxOutputToken ($maxOutputToken) or no prompt fits."
        }
    }
}

/**
 * Thought-channel reading + thinking budget policy for LiteRT-LM
 * 0.19.1. This object owns the numbers and the channel name; the
 * engine wiring (LlmEngine.kt) calls it — it never duplicates the
 * numbers inline.
 */
// C-034 ACTIVATION (2026-12-06) — the silence timer + agent retry +
// measured display + OCR measurement:
//  - SILENCE_TIMEOUT_MS below: a PARALLEL watchdog coroutine in
//    LlmEngine.generateStreaming (launch { delay(25s); ... } +
//    streamDeferred.cancel()) is the PRIMARY abort for total
//    silence (no chunks at all). It is NOT withTimeoutOrNull —
//    the C-034 comments that said withTimeoutOrNull were wrong
//    (Gemini Round 4 final verdict, corrected in C-038) and are
//    fixed here. The per-chunk WallClock check stays as a
//    SECONDARY guard only — it can never fire when no chunk
//    arrives. Cancelling the collector does NOT stop the native
//    engine: after a timeout the conversation is closed and rebuilt
//    (LlmEngine.newConversation, same as the chat path's
//    repository.newSession() before its Thinking-OFF retry) —
//    under the single conversationMutex (C-038), so the close
//    cannot race a JNI prefill still running on the native thread.
//  - formatThinkingLine(): measured counters only (thinking time
//    + thoughtChars + retry flag). There is NO "reasons summary"
//    generated from thought content: no honest summary can be
//    produced from counters alone, and inventing one from raw
//    thought text is forbidden. C-038 moves this line OUT of the
//    user-facing chat bubble into the Proof dashboard's advanced
//    performance section (it is still the same measured line,
//    only its audience changed).
//  - thoughtChars is NEVER a quality metric: it counts how much
//    reasoning the model emitted, not how good it was. 0 is a
//    documented measurement (channel emitted nothing), not a hidden
//    failure.
object ThinkingChannelBudget {

    /** Channel name LiteRT-LM uses for reasoning tokens (official Android guide, verified 2026-12-06). */
    const val THOUGHT_CHANNEL_NAME: String = "thought"

    /** Thinking token budget (Gemini Round 1, question 2). Already wired in LlmEngine; owned here now. */
    const val DEFAULT_THINKING_TOKEN_BUDGET: Int = 512

    /** Wall-clock cap for thinking, in milliseconds (Gemini Round 1, question 2). */
    const val DEFAULT_WALL_CLOCK_CAP_MS: Long = 25_000L

    /**
     * C-034 — independent silence timeout for the thinking phase, in
     * milliseconds. Deliberately the SAME value as
     * [DEFAULT_WALL_CLOCK_CAP_MS] (25s) but a DIFFERENT mechanism:
     * the WallClock is checked per streamed chunk and can never fire
     * during total silence (no chunks arrive to check against);
     * this timeout is enforced by a PARALLEL watchdog coroutine in
     * LlmEngine.generateStreaming (launch + delay + cancel of the
     * streaming job — NOT withTimeoutOrNull; the earlier comment
     * naming withTimeoutOrNull was wrong and is corrected in
     * C-038), so a stream that emits nothing for 25s is aborted
     * even though no chunk ever arrived. C-038: the watchdog's
     * clock RESETS on every chunk from any channel (thought or
     * content) — it measures TRUE silence, not time since the
     * request started. Applies to the thinking phase ONLY (until
     * the first visible chunk): a long legitimate answer must
     * never be aborted for taking more than 25s to stream once
     * thinking is over.
     */
    const val SILENCE_TIMEOUT_MS: Long = DEFAULT_WALL_CLOCK_CAP_MS

    /**
     * C-038 — total generation cap, in milliseconds (10 minutes).
     * A CONSERVATIVE, UNMEASURED guardrail: no generation in this
     * app should ever run this long (the longest observed on
     * device was a 426s anomalous turn, still under 10 min), so
     * tripping it means the session is stuck, not slow. The
     * watchdog cancels the stream and the engine raises
     * GenerationTotalTimeoutException — a HARD failure, never a
     * Thinking-OFF retry (re-running a 10-minute generation would
     * only burn the same time again). 10 minutes is a chosen
     * round number, not a measured threshold; the device proof
     * must record any trip before the value is tuned.
     */
    const val TOTAL_GENERATION_CAP_MS: Long = 600_000L

    /**
     * C-038 — pure silence check, unit-testable: true once more
     * than [SILENCE_TIMEOUT_MS] has passed since the last chunk
     * from ANY channel ([lastActivityMs] and [nowMs] are both
     * elapsedRealtime values). The watchdog in LlmEngine calls
     * this every second; the 25s is a strict "more than", so a
     * chunk arriving exactly at the boundary still counts.
     */
    fun silenceExceeded(lastActivityMs: Long, nowMs: Long): Boolean =
        nowMs - lastActivityMs > SILENCE_TIMEOUT_MS

    /**
     * C-038 — pure total-cap check, unit-testable: true once the
     * generation has run longer than [TOTAL_GENERATION_CAP_MS]
     * since [startMs] (both elapsedRealtime values).
     */
    fun totalCapExceeded(startMs: Long, nowMs: Long): Boolean =
        nowMs - startMs > TOTAL_GENERATION_CAP_MS

    /** Explicit output cap for Qwen3-1.7B (ConversationConfig.maxOutputToken). */
    const val DEFAULT_MAX_OUTPUT_TOKEN: Int = 2048

    /** Qwen3-1.7B default context window in tokens (Prompt + History + Output). */
    const val DEFAULT_CONTEXT_TOKENS: Int = 4096

    /**
     * Emergency brake, kept ONLY until the token/wall-clock budget is
     * proven on device (see the header). The 2048-char abort in
     * ThinkParser.kt must not be removed by this item and must never
     * become the primary budget again — char counting is the wrong
     * unit for thinking.
     */
    const val EMERGENCY_CHAR_CAP: Int = 2048

    /** The default budget (512 tokens, 25s, 2048 output, 4096 context). */
    val DEFAULT: ThinkingBudget = ThinkingBudget()

    /**
     * Builds the LiteRT-LM ThinkingConfig for a conversation. The
     * 512-token budget is enforced by the runtime, not by counting
     * characters after the fact. [enabled] is the generation's real
     * thinking flag (thinkingEnabled && model.thinkingCapable): when
     * false the budget is 0, exactly as LlmEngine wired it before
     * C-030, so a Thinking-OFF turn keeps the P0-verified behaviour
     * byte for byte. The no-arg call keeps enableThinking = true.
     */
    fun thinkingConfig(
        enabled: Boolean = true,
        budget: ThinkingBudget = DEFAULT
    ): ThinkingConfig =
        ThinkingConfig(
            enableThinking = enabled,
            thinkingTokenBudget = if (enabled) budget.thinkingTokenBudget else 0
        )

    /**
     * C-030 — the channel list for a generation, as a pure function
     * of its thinking flag. Thinking ON enables ONLY the thought
     * channel; Thinking OFF returns emptyList(), i.e. the exact
     * P0-verified channels-disabled behaviour — the activation
     * changes nothing for a Thinking-OFF turn. MUST be paired with
     * [extractThought] below — enabling the channel without reading
     * it reintroduces the empty-generation bug.
     * CI #116: ConversationConfig.channels is List<Channel>, not
     * List<String> (litertlm-android 0.19.1, verified against the
     * real AAR: Channel(channelName, start, end)); the thought
     * channel is delimited by <think> / </think>.
     */
    fun channelsForThinking(thinkingEnabled: Boolean): List<Channel> =
        if (thinkingEnabled) listOf(Channel(THOUGHT_CHANNEL_NAME, "<think>", "</think>")) else emptyList()

    /**
     * The channel list to pass as ConversationConfig.channels to
     * enable ONLY the thought channel. Kept for the C-026 callers
     * that name it; delegates to [channelsForThinking] (ON).
     */
    fun thoughtChannelList(): List<Channel> = channelsForThinking(true)

    /**
     * Reads the reasoning tokens from a response message. Returns
     * null when channels are disabled (the current build61 state) or
     * when the model produced no thought — null means "no thought
     * available", never an error. NEVER use toString() for thought:
     * toString() returns contents only.
     */
    fun extractThought(message: Message): String? =
        message.channels[THOUGHT_CHANNEL_NAME]?.takeIf { it.isNotEmpty() }

    /**
     * Reads the final answer text from a response message.
     * Message.toString() returns the content text only — with the
     * thought channel enabled, thinking lives in [extractThought]
     * and never leaks into this string.
     */
    fun extractAnswer(message: Message): String = message.toString()

    /**
     * True when prompt + history + the requested output cap fit inside
     * the context window. Call before sending whenever the token
     * counts are known; when they are unknown, do not call it — never
     * invent counts to satisfy the check. A false result means: trim
     * history or lower maxOutputToken before sending, or the send
     * will fail (on 0.19.1 a message that does not fit also poisons
     * every later message in that conversation).
     */
    fun fitsInContext(
        promptTokens: Int,
        historyTokens: Int,
        maxOutputTokens: Int,
        contextTokens: Int = DEFAULT_CONTEXT_TOKENS
    ): Boolean = promptTokens + historyTokens + maxOutputTokens <= contextTokens

    /**
     * C-034 — the thinking summary line, built from MEASURED
     * COUNTERS ONLY. [thinkingMs] is the thinking-phase duration
     * (stream start → first visible chunk, null when thinking was
     * off or no visible chunk arrived); [thoughtChars] is the
     * counted thought-channel length (0 when the model emitted no
     * thought — a measurement, never an error); [retried] is true
     * when the turn was retried once with Thinking OFF after a
     * ThinkingOverflow. C-038: this line is shown ONLY in the
     * Proof dashboard's advanced performance section, never in
     * the user-facing chat bubble — an ordinary user sees the
     * answer, not its counters. The line NEVER contains raw
     * thought text and NEVER invents a "reasons summary" from
     * thought content — no honest summary can be produced from
     * counters alone, so the measured line IS the summary.
     * thoughtChars is NOT a quality metric: a larger count means
     * more reasoning was emitted, nothing more.
     */
    fun formatThinkingLine(
        thinkingMs: Long?,
        thoughtChars: Int,
        retried: Boolean
    ): String {
        val parts = StringBuilder("— التفكير على الجهاز: ")
        if (thinkingMs != null) {
            parts.append("%.1f ث".format(thinkingMs / 1000.0))
        } else {
            parts.append("زمن التفكير غير مسجّل")
        }
        parts.append(" • thought = $thoughtChars حرفاً")
        if (thoughtChars == 0) {
            parts.append(" (لم يبثّ النموذج تفكيراً في قناة thought)")
        }
        parts.append(
            if (retried) " • أُعيدت المحاولة مرة واحدة بلا تفكير"
            else " • بلا إعادة محاولة"
        )
        return parts.toString()
    }

    /**
     * The emergency brake: true when the thinking draft exceeds 2048
     * chars without closing. This is the LAST resort only — the token
     * budget and the wall-clock cap are the real limits. Kept until
     * the on-device proof (see the header) passes; removing it is a
     * later item.
     */
    fun emergencyBrakeTripped(thinkingChars: Int): Boolean =
        thinkingChars > EMERGENCY_CHAR_CAP

    /**
     * Monotonic wall-clock guard for the thinking phase. Built when
     * thinking starts; [exceeded] is checked on every streamed chunk
     * and aborts the stream when the 25s cap is passed. Uses
     * elapsedRealtime, so wall-clock changes cannot fool it.
     */
    class WallClock(private val capMs: Long) {
        private val startedAtMs: Long = SystemClock.elapsedRealtime()

        /** Milliseconds elapsed since thinking started. */
        fun elapsedMs(): Long = SystemClock.elapsedRealtime() - startedAtMs

        /** True once the thinking phase has run longer than the cap. */
        fun exceeded(): Boolean = elapsedMs() > capMs
    }
}
