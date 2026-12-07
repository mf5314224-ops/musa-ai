package com.musa.ai

import com.musa.ai.debate.HourlyWindowTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [HourlyWindowTelemetry] — no Android, no
 * clock, plain JUnit 4.
 *
 * Council Round 5, item C-040. Every value is injected, so each test
 * fixes the readings exactly. No device, no battery, no temperature is
 * measured here; the device plan is council/round5/C-040_FGS_SMOKE_1H.md.
 */
class HourlyWindowTelemetryTest {

    companion object {
        private const val HOUR_MS: Long = 3_600_000L
        private const val START: Long = 1_700_000_000_000L

        private fun sample(
            hour: Int,
            battery: Int,
            tempTenths: Int? = 350,
            charging: Boolean = false,
            rounds: Long = hour.toLong() * 2L,
            notification: Boolean = true
        ) = HourlyWindowTelemetry.HourlySample(
            hourIndex = hour,
            batteryPercent = battery,
            temperatureCelsiusTenths = tempTenths,
            isCharging = charging,
            roundsCompleted = rounds,
            notificationVisible = notification
        )
    }

    @Test
    fun hourIndexFor_countsWholeHoursFromWindowStart() {
        val t = HourlyWindowTelemetry
        assertEquals(0, t.hourIndexFor(START, START))
        assertEquals(0, t.hourIndexFor(START + 59L * 60_000L, START))
        assertEquals(1, t.hourIndexFor(START + HOUR_MS, START))
        assertEquals(5, t.hourIndexFor(START + 5L * HOUR_MS, START))
    }

    @Test
    fun hourIndexFor_rejectsTimeBeforeWindowStart() {
        try {
            HourlyWindowTelemetry.hourIndexFor(START - 1L, START)
            throw AssertionError("expected IllegalArgumentException before window start")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun sample_rejectsBatteryOutside0To100() {
        try {
            sample(hour = 0, battery = 101)
            throw AssertionError("expected IllegalArgumentException for battery 101")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
        try {
            sample(hour = 0, battery = -1)
            throw AssertionError("expected IllegalArgumentException for battery -1")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
        // Boundaries are valid.
        sample(hour = 0, battery = 0)
        sample(hour = 0, battery = 100)
    }

    @Test
    fun sample_rejectsNegativeHourAndNegativeRounds() {
        try {
            sample(hour = -1, battery = 80)
            throw AssertionError("expected IllegalArgumentException for hour -1")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
        try {
            sample(hour = 0, battery = 80, rounds = -1L)
            throw AssertionError("expected IllegalArgumentException for rounds -1")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun sample_temperatureInTenths_convertsToWholeDegrees() {
        assertEquals(35, sample(hour = 0, battery = 80, tempTenths = 350).temperatureCelsius)
        assertEquals(45, sample(hour = 0, battery = 80, tempTenths = 450).temperatureCelsius)
        assertNull(sample(hour = 0, battery = 80, tempTenths = null).temperatureCelsius)
    }

    @Test
    fun safetyStop_batteryBelow15OrTempAtOrAbove45() {
        val t = HourlyWindowTelemetry
        // Battery 14 stops; 15 does not.
        assertTrue(t.safetyStop(sample(hour = 0, battery = 14)))
        assertFalse(t.safetyStop(sample(hour = 0, battery = 15)))
        // Temperature 45.0°C stops; 44.9°C does not.
        assertTrue(t.safetyStop(sample(hour = 0, battery = 80, tempTenths = 450)))
        assertFalse(t.safetyStop(sample(hour = 0, battery = 80, tempTenths = 449)))
        // No temperature reading never stops on temperature.
        assertFalse(t.safetyStop(sample(hour = 0, battery = 80, tempTenths = null)))
        // Either trigger alone is enough.
        assertTrue(t.safetyStop(sample(hour = 0, battery = 14, tempTenths = null)))
    }

    @Test
    fun summarize_fiveHourWindow_batteryDropRoundsAndStalls() {
        val samples = listOf(
            sample(hour = 0, battery = 90, tempTenths = 320, rounds = 0L),
            sample(hour = 1, battery = 87, tempTenths = 350, rounds = 2L),
            sample(hour = 2, battery = 84, tempTenths = 380, rounds = 4L),
            sample(hour = 3, battery = 81, tempTenths = 390, rounds = 4L),
            sample(hour = 4, battery = 78, tempTenths = 400, rounds = 6L),
            sample(hour = 5, battery = 75, tempTenths = 410, rounds = 8L)
        )
        val summary = HourlyWindowTelemetry.summarize(samples)
        assertEquals(15, summary.batteryDropPercent)
        assertEquals(75, summary.minBatteryPercent)
        assertEquals(410, summary.maxTemperatureCelsiusTenths)
        assertEquals(0, summary.chargingHours)
        assertEquals(8L, summary.roundsCompletedInWindow)
        // Hour 3 has the same counter as hour 2: one stalled hour.
        assertEquals(1, summary.stalledHours)
        assertEquals(0, summary.notificationMissingHours)
    }

    @Test
    fun summarize_chargingHoursAndMissingNotificationAreCounted() {
        val samples = listOf(
            sample(hour = 0, battery = 50, charging = true, rounds = 0L),
            sample(hour = 1, battery = 55, charging = true, rounds = 1L, notification = false)
        )
        val summary = HourlyWindowTelemetry.summarize(samples)
        // Charger added charge: the drop is negative, not hidden.
        assertEquals(-5, summary.batteryDropPercent)
        assertEquals(2, summary.chargingHours)
        assertEquals(1, summary.notificationMissingHours)
        assertEquals(1L, summary.roundsCompletedInWindow)
    }

    @Test
    fun summarize_noTemperatureAnyHour_maxIsNull() {
        val samples = listOf(
            sample(hour = 0, battery = 90, tempTenths = null, rounds = 0L),
            sample(hour = 1, battery = 88, tempTenths = null, rounds = 1L)
        )
        val summary = HourlyWindowTelemetry.summarize(samples)
        assertNull(summary.maxTemperatureCelsiusTenths)
    }

    @Test
    fun summarize_rejectsEmptyOutOfOrderAndBackwardsRounds() {
        try {
            HourlyWindowTelemetry.summarize(emptyList())
            throw AssertionError("expected IllegalArgumentException for empty samples")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
        try {
            HourlyWindowTelemetry.summarize(
                listOf(sample(hour = 1, battery = 88), sample(hour = 0, battery = 90))
            )
            throw AssertionError("expected IllegalArgumentException for out-of-order hours")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
        try {
            HourlyWindowTelemetry.summarize(
                listOf(
                    sample(hour = 0, battery = 90, rounds = 5L),
                    sample(hour = 1, battery = 88, rounds = 4L)
                )
            )
            throw AssertionError("expected IllegalArgumentException for backwards rounds")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun logEntry_carriesSampleInSummaryAndDetailJson() {
        val entry = HourlyWindowTelemetry.logEntry(
            sample(hour = 2, battery = 84, tempTenths = 380, charging = true, rounds = 4L),
            windowStartMs = START,
            nowMs = START + 2L * HOUR_MS,
            itemId = "item-7",
            round = 2
        )
        assertEquals(HourlyWindowTelemetry.STAGE, entry.stage)
        assertEquals(START + 2L * HOUR_MS, entry.timestampMs)
        assertEquals("item-7", entry.itemId)
        assertEquals(2, entry.round)
        assertTrue(entry.summary.contains("hour 2"))
        assertTrue(entry.summary.contains("84%"))
        assertTrue(entry.summary.contains("38.0°C"))
        assertTrue(entry.summary.contains("charging"))
        assertTrue(entry.summary.contains("rounds 4"))
        assertEquals(
            "{\"hourIndex\":2,\"batteryPercent\":84,\"temperatureCelsiusTenths\":380," +
                "\"isCharging\":true,\"roundsCompleted\":4,\"notificationVisible\":true}",
            entry.detailJson
        )
    }

    @Test
    fun logEntry_unmeasuredTemperatureIsRecordedAsMissing() {
        val entry = HourlyWindowTelemetry.logEntry(
            sample(hour = 0, battery = 90, tempTenths = null, rounds = 0L),
            windowStartMs = START,
            nowMs = START
        )
        assertTrue(entry.summary.contains("unmeasured"))
        assertTrue(entry.detailJson!!.contains("\"temperatureCelsiusTenths\":null"))
    }

    @Test
    fun screenOffCheck_passesWhenNotificationSurvivesAndCounterDoesNotGoBackwards() {
        val advanced = HourlyWindowTelemetry.ScreenOffCheck(
            screenOffMinutes = HourlyWindowTelemetry.SCREEN_OFF_TEST_MINUTES,
            notificationVisibleAfter = true,
            roundsBefore = 3L,
            roundsAfter = 4L
        )
        assertTrue(advanced.roundsAdvanced)
        assertTrue(advanced.passed)
        // Counter did not advance (a long round can span 10 min): still
        // a pass — the observation is recorded, not treated as failure.
        val stalled = HourlyWindowTelemetry.ScreenOffCheck(
            screenOffMinutes = 10,
            notificationVisibleAfter = true,
            roundsBefore = 3L,
            roundsAfter = 3L
        )
        assertFalse(stalled.roundsAdvanced)
        assertTrue(stalled.passed)
        // Notification gone: fail even if the counter moved.
        val lost = HourlyWindowTelemetry.ScreenOffCheck(
            screenOffMinutes = 10,
            notificationVisibleAfter = false,
            roundsBefore = 3L,
            roundsAfter = 4L
        )
        assertFalse(lost.passed)
    }

    @Test
    fun screenOffLogEntry_recordsPassAndFailInSummaryAndDetailJson() {
        val passed = HourlyWindowTelemetry.screenOffLogEntry(
            HourlyWindowTelemetry.ScreenOffCheck(
                screenOffMinutes = 10,
                notificationVisibleAfter = true,
                roundsBefore = 3L,
                roundsAfter = 4L
            ),
            itemId = "item-7",
            round = 2,
            nowMs = START
        )
        assertEquals(HourlyWindowTelemetry.SCREEN_OFF_STAGE, passed.stage)
        assertEquals("item-7", passed.itemId)
        assertEquals(2, passed.round)
        assertTrue(passed.summary.contains("PASSED"))
        assertTrue(passed.summary.contains("3 → 4"))
        assertTrue(passed.detailJson!!.contains("\"passed\":true"))
        val failed = HourlyWindowTelemetry.screenOffLogEntry(
            HourlyWindowTelemetry.ScreenOffCheck(
                screenOffMinutes = 10,
                notificationVisibleAfter = false,
                roundsBefore = 3L,
                roundsAfter = 3L
            ),
            itemId = "item-7",
            round = 2,
            nowMs = START
        )
        assertTrue(failed.summary.contains("FAILED"))
        assertTrue(failed.summary.contains("MISSING"))
        assertTrue(failed.detailJson!!.contains("\"passed\":false"))
    }
}
