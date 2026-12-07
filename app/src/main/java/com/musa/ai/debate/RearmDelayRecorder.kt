package com.musa.ai.debate

/**
 * Pure WorkManager re-arm delay recorder for the Musa AI debate loop.
 *
 * Council Round 4, item C-035 (ChatGPT's Round 3 critique, accepted in
 * MERGE_R3_CRITIQUES.md): WorkManager is NOT a precise alarm. A periodic
 * worker scheduled every 15 minutes runs when the system allows it —
 * Doze, battery optimization and MagicOS's own scheduling can delay a
 * tick by minutes or hours — so the gap between the scheduled re-arm
 * time and the actual re-arm time is a MEASUREMENT, never a failure.
 * A late re-arm does not fail the FGS test; it is recorded in the debate
 * log and reported next to the cooldown result.
 *
 * How the scheduled time is known: a window ends at the resume point's
 * `updatedAtMs` (written when the window-end resume point is saved), so
 * the scheduled re-arm is `updatedAtMs + cooldownMs`. The worker
 * compares that against the clock when it actually runs. Only
 * window-paused resume points have a scheduled re-arm; a RUNNING point
 * re-armed by an ordinary keep-alive tick has no scheduled time, so no
 * delay is recorded for it.
 *
 * Purity rules (same as ForegroundWindowPolicy): no Android classes, no
 * WorkManager, no Room, no clock access. Every function takes explicit
 * inputs. No placeholders, no stubs.
 */
object RearmDelayRecorder {

    /** Stage of the debate-log entry that carries a re-arm delay. */
    const val STAGE: String = "worker-rearm"

    /** One measured re-arm delay. `delayMinutes` is signed: positive is late, negative is early. */
    data class RearmDelay(
        val scheduledAtMs: Long,
        val actualAtMs: Long
    ) {
        /** Whole minutes between scheduled and actual, truncated toward zero. */
        val delayMinutes: Long get() = (actualAtMs - scheduledAtMs) / 60_000L

        /** True when the worker ran after its scheduled re-arm time. */
        val isLate: Boolean get() = delayMinutes > 0
    }

    /** The instant a window-paused loop is scheduled to be re-armed. */
    fun scheduledRearmAtMs(windowEndedAtMs: Long, cooldownMs: Long): Long =
        windowEndedAtMs + cooldownMs

    /** Measures the delay between a scheduled and an actual re-arm. */
    fun record(scheduledAtMs: Long, actualAtMs: Long): RearmDelay =
        RearmDelay(scheduledAtMs = scheduledAtMs, actualAtMs = actualAtMs)

    /**
     * The debate-log entry for a re-arm that carries its delay. The
     * delay is a measurement, so it goes in BOTH the human-readable
     * summary and the machine-readable detailJson
     * ({"scheduledAtMs":…,"actualAtMs":…,"delayMinutes":…}).
     */
    fun logEntry(
        itemId: String,
        round: Int,
        delay: RearmDelay,
        nowMs: Long
    ): DebateLogEntry = DebateLogEntry(
        timestampMs = nowMs,
        itemId = itemId,
        round = round,
        stage = STAGE,
        summary = "WorkManager tick: re-arming the foreground service. " +
            "Scheduled re-arm was ${delay.delayMinutes} minute(s) ago " +
            "(scheduled=${delay.scheduledAtMs}, actual=${delay.actualAtMs}); " +
            "the delay is a WorkManager scheduling measurement, not a failure.",
        geminiPosition = null,
        chatGptPosition = null,
        musaPosition = null,
        costUsd = null,
        detailJson = "{\"scheduledAtMs\":${delay.scheduledAtMs}," +
            "\"actualAtMs\":${delay.actualAtMs}," +
            "\"delayMinutes\":${delay.delayMinutes}}"
    )

    // ------------------------------------------------------------------
    // C-046 (Round 6) — summary across re-arms. One re-arm delay is a
    // single measurement; the CYCLE_24H phase needs the shape of
    // several: the earliest, the latest and the median. A summary is
    // still a measurement, never a verdict — no threshold here makes
    // a late re-arm a failure.
    // ------------------------------------------------------------------

    /** Min / max / median of several measured re-arm delays, in minutes. */
    data class RearmDelaySummary(
        val count: Int,
        val minDelayMinutes: Long,
        val maxDelayMinutes: Long,
        val medianDelayMinutes: Long
    )

    /**
     * Summarises [delays] (at least one). The median is the middle
     * value of the sorted delays; for an even count it is the mean of
     * the two middle values, truncated toward zero. Returns null for
     * an empty list — no re-arms measured means no summary, never a
     * zero-delay claim.
     */
    fun summarize(delays: List<RearmDelay>): RearmDelaySummary? {
        if (delays.isEmpty()) return null
        val sorted = delays.map { it.delayMinutes }.sorted()
        val median = if (sorted.size % 2 == 1) {
            sorted[sorted.size / 2]
        } else {
            (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
        }
        return RearmDelaySummary(
            count = delays.size,
            minDelayMinutes = sorted.first(),
            maxDelayMinutes = sorted.last(),
            medianDelayMinutes = median
        )
    }
}
