package com.musa.ai.probe

import android.content.Context
import com.musa.ai.debate.ThinkingChannelBudget
import com.musa.ai.metrics.formatTimestampUtc
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * C-045 — the 10-minute overall-cap hit, recorded as an event.
 *
 * The cap (`ThinkingChannelBudget.TOTAL_GENERATION_CAP_MS` =
 * 600_000 ms) is a CHOSEN value, not a measured result: the longest
 * generation ever observed on device was 426s, still under the cap,
 * so no run has ever tripped it and the value has never been
 * validated. Any run that DOES reach it must be recorded as a
 * cap-hit event — with run id, elapsed time and the state the
 * generation was in — and must NEVER be silently treated as a
 * normal finish (never `finishReason = COMPLETED`, never a
 * Thinking-OFF retry: re-running a 10-minute generation would only
 * burn the same time again, which is why the engine raises
 * `GenerationTotalTimeoutException` as a HARD failure).
 *
 * This file is the RECORDING SINK only (pure event formatting +
 * an append-only file). The wiring that calls it lives in
 * production code and is documented — not edited — in
 * council/round6/C-045_DEVICE_PROOFS_THINKING_OCR.md §9:
 * `LlmEngine.generateStreaming`'s watchdog catch (the site that
 * knows the elapsed time and the thinking/answering state) and
 * `ChatViewModel.streamOnDeviceOnce`'s catch (the site that owns
 * the trace's finishReason). Until that wiring lands, a cap-hit
 * would surface only as the logcat line the watchdog already
 * writes — which is why the wiring is a P0 follow-up, not a
 * nice-to-have.
 *
 * The file is append-only: `filesDir/generation_cap_hits.txt`
 * keeps EVERY hit, newest last, so a second hit can never erase
 * the first. A cap-hit is expected to be rare (zero so far); an
 * empty file means "never tripped", not "not recorded".
 */

/** The trace finishReason a cap-hit must carry — never COMPLETED. */
const val TOTAL_CAP_FINISH_REASON: String = "TOTAL_CAP_HIT"

/**
 * One cap-hit event. [state] is the phase the generation was in
 * when the watchdog fired: "thinking" (no visible chunk had arrived
 * yet) or "answering" (visible content was already streaming).
 * [elapsedMs] is the generation's age at the trip (monotonic clock,
 * always > [capMs]). No text is ever recorded — ids and counts only.
 */
data class CapHitEvent(
    /** The generation's id (trace requestId / probe run id). */
    val runId: String,
    val modelId: String,
    val elapsedMs: Long,
    /** "thinking" or "answering" — the phase at the trip. */
    val state: String,
    val thinkingOn: Boolean,
    val timestampMs: Long,
    val capMs: Long = ThinkingChannelBudget.TOTAL_GENERATION_CAP_MS
) {
    fun toLine(): String =
        "[cap-hit] runId=$runId model=$modelId elapsedMs=$elapsedMs " +
            "capMs=$capMs state=$state thinkingOn=$thinkingOn " +
            "timestampUtc=${formatTimestampUtc(timestampMs)} timestampMs=$timestampMs " +
            "finishReason=$TOTAL_CAP_FINISH_REASON — HARD failure, never a normal finish, never retried."
}

/** Append-only cap-hit log: `filesDir/generation_cap_hits.txt`. */
object CapHitLog {
    const val FILE_NAME: String = "generation_cap_hits.txt"

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    /** Appends [event] to the log (never overwrites — history is kept). Device-only. */
    suspend fun record(context: Context, event: CapHitEvent) {
        withContext(Dispatchers.IO) {
            file(context).appendText(event.toLine() + "\n")
        }
    }
}
