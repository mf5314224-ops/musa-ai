package com.musa.ai

import com.musa.ai.debate.FgsSmokeVerdict
import com.musa.ai.debate.ForegroundWindowPolicy
import com.musa.ai.debate.HourlyWindowTelemetry
import com.musa.ai.debate.RearmDelayRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for the C-046 measurement core — no Android, no
 * clock, plain JUnit 4.
 *
 * Council Round 6, item C-046. Covers three things:
 *  - [FgsSmokeVerdict]: a clean 1h run passes every criterion, and
 *    each failure mode fails exactly its own criterion — including
 *    the hard limits (a smoke pass NEVER proves a 5h window or a
 *    24h cycle).
 *  - [HourlyWindowTelemetry.drainRates] / [HourlyWindowTelemetry
 *    .batteryReport]: charging hours never enter the drain mean, and
 *    an all-charging window reports "unmeasurable", never 0.
 *  - [RearmDelayRecorder.summarize]: min / max / median across
 *    several measured re-arm delays; empty means no summary.
 *
 * No device, no battery and no temperature is measured here; the
 * device plans are council/round6/C-046_DEVICE_PROOFS_FGS_CAPTURE.md.
 */
class FgsSmokeVerdictTest {

    companion object {
        private const val HOUR_MS: Long = 3_600_000L
        private const val START: Long = 1_700_000_000_000L

        private fun cleanEvidence() = FgsSmokeVerdict.SmokeWindowEvidence(
            config = ForegroundWindowPolicy.DebateWindowConfig.TEST_1H,
            windowStartMs = START,
            windowEndMs = START + HOUR_MS,
            notificationVisibleAllHour = true,
            roundsAdvancedBy30Min = true,
            screenOff = HourlyWindowTelemetry.ScreenOffCheck(
                screenOffMinutes = 10,
                notificationVisibleAfter = true,
                roundsBefore = 2L,
                roundsAfter = 3L
            ),
            resumePaused = true,
            resumeMarkerPresent = true,
            resumeItemId = "item-7",
            resumeRound = 2
        )

        private fun sample(
            hour: Int,
            battery: Int,
            charging: Boolean = false,
            rounds: Long = hour.toLong() * 2L
        ) = HourlyWindowTelemetry.HourlySample(
            hourIndex = hour,
            batteryPercent = battery,
            temperatureCelsiusTenths = 350,
            isCharging = charging,
            roundsCompleted = rounds,
            notificationVisible = true
        )
    }

    @Test
    fun cleanOneHourRun_passesEveryCriterion() {
        val verdict = FgsSmokeVerdict.evaluate(cleanEvidence())
        assertTrue(verdict.passed)
        assertEquals(6, verdict.results.size)
        assertTrue(verdict.results.all { it.passed })
        assertEquals(
            ForegroundWindowPolicy.FgsTestPhase.SMOKE_1H, verdict.phase
        )
    }

    @Test
    fun smokePass_neverProvesProductionWindowOrFullCycle() {
        val verdict = FgsSmokeVerdict.evaluate(cleanEvidence())
        assertTrue(verdict.passed)
        assertFalse(verdict.provesProductionWindow)
        assertFalse(verdict.provesFullCycle)
        assertTrue(verdict.reportText().contains("provesProductionWindow=false"))
        assertTrue(verdict.reportText().contains("provesFullCycle=false"))
    }

    @Test
    fun fortyEightMinuteWindow_failsDurationOnly() {
        val verdict = FgsSmokeVerdict.evaluate(
            cleanEvidence().copy(windowEndMs = START + 48L * 60_000L)
        )
        assertFalse(verdict.passed)
        val duration = verdict.results.single {
            it.criterion == FgsSmokeVerdict.SmokeCriterion.DURATION
        }
        assertFalse(duration.passed)
        assertTrue(duration.detail.contains("48 min"))
        assertEquals(
            1, verdict.results.count { !it.passed }
        )
    }

    @Test
    fun missingNotification_failsNotificationOnly() {
        val verdict = FgsSmokeVerdict.evaluate(
            cleanEvidence().copy(notificationVisibleAllHour = false)
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == FgsSmokeVerdict.SmokeCriterion.NOTIFICATION
            }.passed
        )
        assertEquals(1, verdict.results.count { !it.passed })
    }

    @Test
    fun screenOffNeverRun_failsScreenOff() {
        val verdict = FgsSmokeVerdict.evaluate(
            cleanEvidence().copy(screenOff = null)
        )
        assertFalse(verdict.passed)
        val screenOff = verdict.results.single {
            it.criterion == FgsSmokeVerdict.SmokeCriterion.SCREEN_OFF
        }
        assertFalse(screenOff.passed)
        assertTrue(screenOff.detail.contains("never run"))
    }

    @Test
    fun screenOffNotificationMissing_failsScreenOff() {
        val verdict = FgsSmokeVerdict.evaluate(
            cleanEvidence().copy(
                screenOff = HourlyWindowTelemetry.ScreenOffCheck(
                    screenOffMinutes = 10,
                    notificationVisibleAfter = false,
                    roundsBefore = 2L,
                    roundsAfter = 2L
                )
            )
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == FgsSmokeVerdict.SmokeCriterion.SCREEN_OFF
            }.passed
        )
    }

    @Test
    fun resumePointWithNoneItemOrZeroRound_failsResumePoint() {
        val noneItem = FgsSmokeVerdict.evaluate(
            cleanEvidence().copy(resumeItemId = "none")
        )
        assertFalse(noneItem.passed)
        assertFalse(
            noneItem.results.single {
                it.criterion == FgsSmokeVerdict.SmokeCriterion.RESUME_POINT
            }.passed
        )
        val zeroRound = FgsSmokeVerdict.evaluate(
            cleanEvidence().copy(resumeRound = 0)
        )
        assertFalse(zeroRound.passed)
        assertFalse(
            zeroRound.results.single {
                it.criterion == FgsSmokeVerdict.SmokeCriterion.RESUME_POINT
            }.passed
        )
    }

    @Test
    fun fiveHourConfig_failsConfig_thisVerdictCertifiesSmokeOnly() {
        val verdict = FgsSmokeVerdict.evaluate(
            cleanEvidence().copy(
                config = ForegroundWindowPolicy.DebateWindowConfig.DEFAULT_5H,
                windowEndMs = START + 5L * HOUR_MS
            )
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == FgsSmokeVerdict.SmokeCriterion.CONFIG
            }.passed
        )
    }

    @Test
    fun drainRates_chargingIntervalExcludedFromMean() {
        // Hour 0→1: 90→88, not charging (drain 2). Hour 1→2: 88→85,
        // not charging (drain 3). Hour 2→3: 85→88, charging at hour 3
        // (rise 3, excluded — an interval touching a charging hour
        // never enters the mean). Mean over measured intervals only:
        // (2+3)/2 = 2.5.
        val samples = listOf(
            sample(0, 90, charging = false, rounds = 0),
            sample(1, 88, charging = false, rounds = 2),
            sample(2, 85, charging = false, rounds = 4),
            sample(3, 88, charging = true, rounds = 6)
        )
        val rates = HourlyWindowTelemetry.drainRates(samples)
        assertEquals(3, rates.size)
        assertEquals(2, rates[0].drainPercentPerHour)
        assertFalse(rates[0].charging)
        assertEquals(3, rates[1].drainPercentPerHour)
        assertFalse(rates[1].charging)
        assertEquals(-3, rates[2].drainPercentPerHour)
        assertTrue(rates[2].charging)
        val report = HourlyWindowTelemetry.batteryReport(samples)
        assertEquals(2.5, report.meanDrainPercentPerHour!!, 0.001)
        assertEquals(2, report.measuredIntervals)
        assertEquals(1, report.chargingIntervals)
        assertEquals(2, report.totalDropPercent)
    }

    @Test
    fun batteryReport_allCharging_meanIsNullNeverZero() {
        val samples = listOf(
            sample(0, 80, charging = true, rounds = 0),
            sample(1, 85, charging = true, rounds = 2),
            sample(2, 92, charging = true, rounds = 4)
        )
        val report = HourlyWindowTelemetry.batteryReport(samples)
        assertNull(report.meanDrainPercentPerHour)
        assertEquals(0, report.measuredIntervals)
        assertEquals(2, report.chargingIntervals)
        assertEquals(-12, report.totalDropPercent)
    }

    @Test
    fun rearmSummary_minMaxMedianAcrossDelays() {
        val delays = listOf(5L, 40L, 12L).map { minutes ->
            RearmDelayRecorder.record(START, START + minutes * 60_000L)
        }
        val summary = RearmDelayRecorder.summarize(delays)!!
        assertEquals(3, summary.count)
        assertEquals(5L, summary.minDelayMinutes)
        assertEquals(40L, summary.maxDelayMinutes)
        assertEquals(12L, summary.medianDelayMinutes)
    }

    @Test
    fun rearmSummary_evenCount_medianIsMeanOfTwoMiddles() {
        val delays = listOf(10L, 20L, 30L, 40L).map { minutes ->
            RearmDelayRecorder.record(START, START + minutes * 60_000L)
        }
        val summary = RearmDelayRecorder.summarize(delays)!!
        assertEquals(25L, summary.medianDelayMinutes)
    }

    @Test
    fun rearmSummary_emptyList_returnsNull() {
        assertNull(RearmDelayRecorder.summarize(emptyList()))
    }
}
