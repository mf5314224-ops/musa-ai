package com.musa.ai

import com.musa.ai.debate.DebateLogEntry
import com.musa.ai.debate.DebateResumePoint
import com.musa.ai.debate.ForegroundWindowTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [ForegroundWindowTimeout] — no Android, no
 * WorkManager, no Room, plain JUnit 4.
 *
 * Council Round 4, item C-035. The headline result is pinned here in
 * code, not just in the C-035 document: `Service.onTimeout(int, int)`
 * — the dataSync timeout callback — is API 35+, and this app targets
 * API 34, so the callback CANNOT apply to this service today; the
 * one-argument `onTimeout(int)` that does exist in API 34 fires only
 * for shortService. The tests below pin the applicability matrix, and
 * pin the window-end path the app actually uses (its own watchdog):
 * a PAUSED resume point marked WINDOW_EXHAUSTED_MARKER that preserves
 * the item and the round number, and a log entry that carries the real
 * item/round instead of "none"/0.
 *
 * Evidence: developer.android.com/develop/background-work/services/fgs/timeout
 * ("introduced in Android 15", "only applies to dataSync and
 * mediaProcessing", "If an app targets Android 15 or higher..."),
 * read 2026-12-06.
 */
class ForegroundWindowTimeoutTest {

    companion object {
        private const val NOW: Long = 1_700_000_000_000L
    }

    private fun runningPoint(): DebateResumePoint = DebateResumePoint(
        currentItemId = "item-7",
        currentItemTitle = "Fix the flicker",
        roundInItem = 3,
        totalRoundsCompleted = 42L,
        status = "RUNNING",
        updatedAtMs = NOW - 5L * 3_600_000L,
        lastError = null
    )

    // The API matrix: what the system actually calls, and when.

    @Test
    fun twoArgOnTimeout_doesNotExistInApi34() {
        // This app today: device API 34, targetSdk 34.
        assertFalse(ForegroundWindowTimeout.dataSyncTimeoutCallbackApplies(34, 34))
        assertEquals(
            ForegroundWindowTimeout.SystemTimeoutBehaviour.NO_CALLBACK_WATCHDOG_ONLY,
            ForegroundWindowTimeout.systemTimeoutBehaviour(34, 34)
        )
    }

    @Test
    fun twoArgOnTimeout_needsDevice35AndTarget35() {
        // Device on Android 15 but app still targeting 34: no callback
        // (the docs gate the restriction on targeting Android 15+).
        assertFalse(ForegroundWindowTimeout.dataSyncTimeoutCallbackApplies(35, 34))
        // Target 35 on a device below 35: the method does not exist there.
        assertFalse(ForegroundWindowTimeout.dataSyncTimeoutCallbackApplies(34, 35))
        // Both at 35: the callback applies to dataSync.
        assertTrue(ForegroundWindowTimeout.dataSyncTimeoutCallbackApplies(35, 35))
        assertEquals(
            ForegroundWindowTimeout.SystemTimeoutBehaviour.TWO_ARG_CALLBACK,
            ForegroundWindowTimeout.systemTimeoutBehaviour(35, 35)
        )
        assertEquals(35, ForegroundWindowTimeout.ON_TIMEOUT_TWO_ARG_MIN_API)
    }

    @Test
    fun oneArgOnTimeout_neverAppliesToDataSync() {
        // onTimeout(int) exists since API 34 but fires ONLY for
        // shortService (3-minute timeout). It must never be treated as
        // the dataSync cap callback.
        assertFalse(ForegroundWindowTimeout.oneArgTimeoutAppliesToDataSync())
        assertEquals(34, ForegroundWindowTimeout.ON_TIMEOUT_ONE_ARG_MIN_API)
        assertEquals(6L, ForegroundWindowTimeout.DATA_SYNC_CAP_HOURS)
    }

    // The window-end path the watchdog (and a future onTimeout) uses.

    @Test
    fun windowEndResumePoint_pausesAndPreservesItemAndRound() {
        val paused = ForegroundWindowTimeout.windowEndResumePoint(
            current = runningPoint(),
            windowHours = 5L,
            cooldownHours = 19L,
            nowMs = NOW
        )
        assertEquals("PAUSED", paused.status)
        assertEquals("item-7", paused.currentItemId)
        assertEquals("Fix the flicker", paused.currentItemTitle)
        assertEquals(3, paused.roundInItem)
        assertEquals(42L, paused.totalRoundsCompleted)
        assertEquals(NOW, paused.updatedAtMs)
        assertTrue(
            paused.lastError?.startsWith("FOREGROUND_WINDOW_EXHAUSTED") == true
        )
    }

    @Test
    fun windowEndResumePoint_testWindowUsesTestHoursInMarker() {
        val paused = ForegroundWindowTimeout.windowEndResumePoint(
            current = runningPoint(),
            windowHours = 1L,
            cooldownHours = 23L,
            nowMs = NOW
        )
        assertEquals("PAUSED", paused.status)
        assertEquals(3, paused.roundInItem)
        assertTrue(paused.lastError?.contains("1h") == true)
        assertTrue(paused.lastError?.contains("23h") == true)
    }

    @Test
    fun windowEndLastError_startsWithMarker() {
        val error = ForegroundWindowTimeout.windowEndLastError(5L, 19L)
        assertTrue(error.startsWith("FOREGROUND_WINDOW_EXHAUSTED"))
        assertTrue(error.contains("5h"))
        assertTrue(error.contains("19h"))
    }

    @Test
    fun windowEndLogEntry_carriesRealItemAndRound_notNoneAndZero() {
        val entry: DebateLogEntry = ForegroundWindowTimeout.windowEndLogEntry(
            itemId = "item-7",
            round = 3,
            windowHours = 5L,
            cooldownHours = 19L,
            nowMs = NOW
        )
        assertEquals("foreground-window-exhausted", entry.stage)
        assertEquals("item-7", entry.itemId)
        assertEquals(3, entry.round)
        assertEquals(NOW, entry.timestampMs)
        assertTrue(entry.summary.contains("5h"))
        assertTrue(entry.summary.contains("19h"))
    }
}
