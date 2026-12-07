package com.musa.ai

import com.musa.ai.debate.RearmDelayRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [RearmDelayRecorder] — no Android, no
 * WorkManager, no Room, plain JUnit 4.
 *
 * Council Round 4, item C-035. WorkManager is not a precise alarm, so
 * the gap between a scheduled re-arm and the actual re-arm is a
 * measurement, never a failure. These tests pin the arithmetic
 * (scheduled = window-end + cooldown; delay in whole minutes, signed)
 * and the log entry that carries it (stage "worker-rearm", delay in
 * both the human summary and the machine-readable detailJson).
 */
class RearmDelayRecorderTest {

    companion object {
        private const val HOUR_MS: Long = 3_600_000L
        private const val MINUTE_MS: Long = 60_000L
    }

    @Test
    fun scheduledRearm_isWindowEndPlusCooldown() {
        val windowEndedAt = 1_700_000_000_000L
        assertEquals(
            windowEndedAt + 19L * HOUR_MS,
            RearmDelayRecorder.scheduledRearmAtMs(windowEndedAt, 19L * HOUR_MS)
        )
        // 1h smoke-test window: 23h cooldown, still a 24h cycle.
        assertEquals(
            windowEndedAt + 23L * HOUR_MS,
            RearmDelayRecorder.scheduledRearmAtMs(windowEndedAt, 23L * HOUR_MS)
        )
    }

    @Test
    fun onTimeRearm_hasZeroDelay() {
        val scheduled = 1_700_000_000_000L
        val delay = RearmDelayRecorder.record(scheduled, scheduled)
        assertEquals(0L, delay.delayMinutes)
        assertFalse(delay.isLate)
    }

    @Test
    fun lateRearm_reportsWholeMinutesLate() {
        val scheduled = 1_700_000_000_000L
        // 37 minutes and 30 seconds late: truncated to 37 whole minutes.
        val delay = RearmDelayRecorder.record(scheduled, scheduled + 37L * MINUTE_MS + 30_000L)
        assertEquals(37L, delay.delayMinutes)
        assertTrue(delay.isLate)
    }

    @Test
    fun earlyRearm_reportsNegativeDelay_notHidden() {
        // WorkManager may also run a tick early; the signed value keeps
        // that visible instead of clamping it to zero.
        val scheduled = 1_700_000_000_000L
        val delay = RearmDelayRecorder.record(scheduled, scheduled - 5L * MINUTE_MS)
        assertEquals(-5L, delay.delayMinutes)
        assertFalse(delay.isLate)
    }

    @Test
    fun logEntry_carriesDelayInSummaryAndDetailJson() {
        val scheduled = 1_700_000_000_000L
        val actual = scheduled + 42L * MINUTE_MS
        val delay = RearmDelayRecorder.record(scheduled, actual)
        val entry = RearmDelayRecorder.logEntry(
            itemId = "item-7",
            round = 3,
            delay = delay,
            nowMs = actual
        )
        assertEquals("worker-rearm", entry.stage)
        assertEquals("item-7", entry.itemId)
        assertEquals(3, entry.round)
        assertEquals(actual, entry.timestampMs)
        assertTrue(entry.summary.contains("42"))
        assertTrue(entry.summary.contains("not a failure"))
        assertEquals(
            "{\"scheduledAtMs\":$scheduled,\"actualAtMs\":$actual,\"delayMinutes\":42}",
            entry.detailJson
        )
        assertEquals("worker-rearm", RearmDelayRecorder.STAGE)
    }
}
