package com.musa.ai

import com.musa.ai.debate.ForegroundWindowPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [ForegroundWindowPolicy] — no Android, no
 * WorkManager, no Room, no new test dependencies (plain JUnit 4).
 *
 * Council Round 3, item C-031. The clock is injected as an explicit
 * `nowMs` in every call, so each test fixes "now" exactly.
 *
 * Boundary convention: a window is [start, start + 5h) — the start instant
 * is inside, the exact end instant is already outside (the loop must pause
 * at 5h sharp, not one millisecond later).
 */
class ForegroundWindowPolicyTest {

    companion object {
        private const val HOUR_MS: Long = 3_600_000L
        private const val MINUTE_MS: Long = 60_000L
        private const val SECOND_MS: Long = 1_000L

        /** Arbitrary fixed window start (epoch ms) shared by all tests. */
        private const val START: Long = 1_700_000_000_000L
    }

    @Test
    fun windowPlusCooldownIsExactly24Hours() {
        assertEquals(24L * HOUR_MS, ForegroundWindowPolicy.CYCLE_MS)
        assertEquals(
            ForegroundWindowPolicy.WINDOW_MS + ForegroundWindowPolicy.COOLDOWN_MS,
            ForegroundWindowPolicy.CYCLE_MS
        )
        assertEquals(5L * HOUR_MS, ForegroundWindowPolicy.WINDOW_MS)
        assertEquals(19L * HOUR_MS, ForegroundWindowPolicy.COOLDOWN_MS)
    }

    @Test
    fun windowEndIsExactlyFiveHoursAfterStart() {
        assertEquals(START + 5L * HOUR_MS, ForegroundWindowPolicy.windowEndMs(START))
    }

    @Test
    fun atWindowStart_loopRuns_noPause_noCooldownRemaining() {
        val now = START
        assertTrue(ForegroundWindowPolicy.isWithinWindow(now, START))
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(0L, ForegroundWindowPolicy.cooldownRemainingMs(now, START))
    }

    @Test
    fun oneSecondBeforeWindowEnd_stillRunning() {
        val now = START + 5L * HOUR_MS - SECOND_MS
        assertTrue(ForegroundWindowPolicy.isWithinWindow(now, START))
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(0L, ForegroundWindowPolicy.cooldownRemainingMs(now, START))
    }

    @Test
    fun atWindowEndExactly_loopMustPause() {
        val now = START + 5L * HOUR_MS
        assertFalse(ForegroundWindowPolicy.isWithinWindow(now, START))
        assertTrue(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(19L * HOUR_MS, ForegroundWindowPolicy.cooldownRemainingMs(now, START))
        assertEquals(START + 24L * HOUR_MS, ForegroundWindowPolicy.nextWindowStartMs(now, START))
    }

    @Test
    fun oneSecondAfterWindowEnd_pausedWithFullCooldownMinusOneSecond() {
        val now = START + 5L * HOUR_MS + SECOND_MS
        assertFalse(ForegroundWindowPolicy.isWithinWindow(now, START))
        assertTrue(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(
            19L * HOUR_MS - SECOND_MS,
            ForegroundWindowPolicy.cooldownRemainingMs(now, START)
        )
    }

    @Test
    fun midCooldown_remainingIsCorrect() {
        // 9.5h into the 19h cooldown (14.5h after the window started):
        // 9.5h of cooldown remain.
        val now = START + 5L * HOUR_MS + 9L * HOUR_MS + 30L * MINUTE_MS
        assertFalse(ForegroundWindowPolicy.isWithinWindow(now, START))
        assertTrue(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(
            9L * HOUR_MS + 30L * MINUTE_MS,
            ForegroundWindowPolicy.cooldownRemainingMs(now, START)
        )
        assertEquals(START + 24L * HOUR_MS, ForegroundWindowPolicy.nextWindowStartMs(now, START))
    }

    @Test
    fun oneSecondBeforeCooldownEnd_stillPaused() {
        val now = START + 24L * HOUR_MS - SECOND_MS
        assertTrue(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(SECOND_MS, ForegroundWindowPolicy.cooldownRemainingMs(now, START))
    }

    @Test
    fun atCooldownEndExactly_24hAfterStart_newWindowBegins() {
        val now = START + 24L * HOUR_MS
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(0L, ForegroundWindowPolicy.cooldownRemainingMs(now, START))
        // The new window starts here; measured from its own start it runs.
        assertTrue(ForegroundWindowPolicy.isWithinWindow(now, now))
        assertEquals(now + 5L * HOUR_MS, ForegroundWindowPolicy.windowEndMs(now))
        assertEquals(now + 24L * HOUR_MS, ForegroundWindowPolicy.nextWindowStartMs(now, now))
    }

    @Test
    fun secondConsecutiveWindow_endsAt29h_newWindowAt48h() {
        val secondStart = START + 24L * HOUR_MS

        // Mid second window: running, no pause.
        val midSecond = secondStart + 2L * HOUR_MS
        assertTrue(ForegroundWindowPolicy.isWithinWindow(midSecond, secondStart))
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(midSecond, secondStart))

        // Exact end of the second window (29h after the first start): pause.
        val endSecond = secondStart + 5L * HOUR_MS
        assertEquals(START + 29L * HOUR_MS, endSecond)
        assertFalse(ForegroundWindowPolicy.isWithinWindow(endSecond, secondStart))
        assertTrue(ForegroundWindowPolicy.shouldPauseForWindow(endSecond, secondStart))
        assertEquals(19L * HOUR_MS, ForegroundWindowPolicy.cooldownRemainingMs(endSecond, secondStart))

        // 48h after the first start: third window begins, no pause.
        val thirdStart = START + 48L * HOUR_MS
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(thirdStart, secondStart))
        assertEquals(0L, ForegroundWindowPolicy.cooldownRemainingMs(thirdStart, secondStart))
        assertTrue(ForegroundWindowPolicy.isWithinWindow(thirdStart, thirdStart))
    }

    @Test
    fun nextWindowStartSkipsWholeCyclesWhenDeviceWasAway() {
        // Device off / loop not re-armed for days: at start + 73h the
        // window that began at start + 72h is running, so the NEXT window
        // start strictly after now is start + 96h — and there is no
        // cooldown left because a window is running right now.
        val now = START + 73L * HOUR_MS
        assertEquals(START + 96L * HOUR_MS, ForegroundWindowPolicy.nextWindowStartMs(now, START))
        assertTrue(ForegroundWindowPolicy.isWithinWindow(now, START))
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(0L, ForegroundWindowPolicy.cooldownRemainingMs(now, START))
    }

    @Test
    fun beforeWindowStart_noPause_noCooldownRemaining_nextStartIsTheWindowItself() {
        // Clock moved backwards, or a stale start timestamp: never pause
        // for a window that has not started.
        val now = START - MINUTE_MS
        assertFalse(ForegroundWindowPolicy.isWithinWindow(now, START))
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(now, START))
        assertEquals(0L, ForegroundWindowPolicy.cooldownRemainingMs(now, START))
        assertEquals(START, ForegroundWindowPolicy.nextWindowStartMs(now, START))
    }

    // C-035 — DebateWindowConfig: the cycle stays 24h for every window
    // length; a shorter window means a longer cooldown, never more
    // than 6h/day of foreground run.

    @Test
    fun test1hConfig_isOneHourWindowAnd23hCooldown() {
        val config = ForegroundWindowPolicy.DebateWindowConfig.TEST_1H
        assertEquals(1L, config.windowHours)
        assertEquals(1L * HOUR_MS, config.windowMs)
        assertEquals(23L * HOUR_MS, config.cooldownMs)
        assertEquals(23L, config.cooldownHours)
        assertEquals(24L * HOUR_MS, config.windowMs + config.cooldownMs)
    }

    @Test
    fun short2hConfig_isTwoHourWindowAnd22hCooldown() {
        val config = ForegroundWindowPolicy.DebateWindowConfig.SHORT_2H
        assertEquals(2L, config.windowHours)
        assertEquals(2L * HOUR_MS, config.windowMs)
        assertEquals(22L * HOUR_MS, config.cooldownMs)
        assertEquals(24L * HOUR_MS, config.windowMs + config.cooldownMs)
    }

    @Test
    fun default5hConfig_matchesTheExistingConstants() {
        val config = ForegroundWindowPolicy.DebateWindowConfig.DEFAULT_5H
        assertEquals(5L, config.windowHours)
        assertEquals(ForegroundWindowPolicy.WINDOW_MS, config.windowMs)
        assertEquals(ForegroundWindowPolicy.COOLDOWN_MS, config.cooldownMs)
        assertEquals(ForegroundWindowPolicy.CYCLE_MS, config.windowMs + config.cooldownMs)
        assertEquals(ForegroundWindowPolicy.WINDOW_MS, ForegroundWindowPolicy.windowMsFor(config))
    }

    @Test
    fun oneHourWindowOverload_pausesAtOneHourSharp() {
        val windowMs = ForegroundWindowPolicy.DebateWindowConfig.TEST_1H.windowMs
        assertEquals(START + 1L * HOUR_MS, ForegroundWindowPolicy.windowEndMs(START, windowMs))
        // 59 minutes in: still running, no pause, no cooldown left to count.
        val mid = START + 59L * MINUTE_MS
        assertTrue(ForegroundWindowPolicy.isWithinWindow(mid, START, windowMs))
        assertFalse(ForegroundWindowPolicy.shouldPauseForWindow(mid, START, windowMs))
        assertEquals(0L, ForegroundWindowPolicy.cooldownRemainingMs(mid, START, windowMs))
        // Exactly 1h: paused, 23h of cooldown remain, next window in 24h.
        val end = START + 1L * HOUR_MS
        assertFalse(ForegroundWindowPolicy.isWithinWindow(end, START, windowMs))
        assertTrue(ForegroundWindowPolicy.shouldPauseForWindow(end, START, windowMs))
        assertEquals(23L * HOUR_MS, ForegroundWindowPolicy.cooldownRemainingMs(end, START, windowMs))
        assertEquals(START + 24L * HOUR_MS, ForegroundWindowPolicy.nextWindowStartMs(end, START))
    }

    @Test
    fun twoHourWindowOverload_midCooldownRemainingIsCorrect() {
        val windowMs = ForegroundWindowPolicy.DebateWindowConfig.SHORT_2H.windowMs
        // 2h window + 10h of the 22h cooldown = 12h after start: 12h remain.
        val now = START + 12L * HOUR_MS
        assertFalse(ForegroundWindowPolicy.isWithinWindow(now, START, windowMs))
        assertTrue(ForegroundWindowPolicy.shouldPauseForWindow(now, START, windowMs))
        assertEquals(12L * HOUR_MS, ForegroundWindowPolicy.cooldownRemainingMs(now, START, windowMs))
    }

    @Test
    fun cooldownMsFor_rejectsWindowsOutside1hTo5h() {
        // 0 and 6h are both outside the supported range.
        try {
            ForegroundWindowPolicy.cooldownMsFor(0L)
            throw AssertionError("expected IllegalArgumentException for 0ms window")
        } catch (expected: IllegalArgumentException) {
            // Expected.
        }
        try {
            ForegroundWindowPolicy.cooldownMsFor(6L * HOUR_MS)
            throw AssertionError("expected IllegalArgumentException for 6h window")
        } catch (expected: IllegalArgumentException) {
            // Expected: no margin left under the 6h cap.
        }
        assertEquals(23L * HOUR_MS, ForegroundWindowPolicy.cooldownMsFor(1L * HOUR_MS))
        assertEquals(19L * HOUR_MS, ForegroundWindowPolicy.cooldownMsFor(5L * HOUR_MS))
    }

    // C-040 — the default is the 1h smoke window, NOT 5h (agreed in
    // MERGE_R4_CRITIQUES.md); the three phases are distinct, and a 1h
    // pass proves nothing about a 5h window or a 24h cycle.

    @Test
    fun defaultConfig_isTheOneHourSmokeWindow() {
        val default = ForegroundWindowPolicy.DebateWindowConfig.DEFAULT
        assertEquals(ForegroundWindowPolicy.DebateWindowConfig.TEST_1H, default)
        assertEquals(1L, default.windowHours)
        assertEquals(1L * HOUR_MS, default.windowMs)
        assertEquals(23L * HOUR_MS, default.cooldownMs)
        assertEquals(24L * HOUR_MS, default.windowMs + default.cooldownMs)
    }

    @Test
    fun phaseFor_mapsEachConfigToItsOwnPhase() {
        val policy = ForegroundWindowPolicy
        assertEquals(
            ForegroundWindowPolicy.FgsTestPhase.SMOKE_1H,
            policy.phaseFor(ForegroundWindowPolicy.DebateWindowConfig.TEST_1H)
        )
        assertEquals(
            ForegroundWindowPolicy.FgsTestPhase.ENDURANCE_2_5H,
            policy.phaseFor(ForegroundWindowPolicy.DebateWindowConfig.SHORT_2H)
        )
        assertEquals(
            ForegroundWindowPolicy.FgsTestPhase.ENDURANCE_2_5H,
            policy.phaseFor(ForegroundWindowPolicy.DebateWindowConfig.DEFAULT_5H)
        )
    }

    @Test
    fun provesProductionWindow_onlyTheFiveHourWindowProvesIt() {
        val policy = ForegroundWindowPolicy
        assertFalse(policy.provesProductionWindow(ForegroundWindowPolicy.DebateWindowConfig.TEST_1H))
        assertFalse(policy.provesProductionWindow(ForegroundWindowPolicy.DebateWindowConfig.SHORT_2H))
        assertTrue(policy.provesProductionWindow(ForegroundWindowPolicy.DebateWindowConfig.DEFAULT_5H))
        // The default itself does not prove a production window.
        assertFalse(policy.provesProductionWindow(ForegroundWindowPolicy.DebateWindowConfig.DEFAULT))
    }

    @Test
    fun provesFullCycle_noSingleWindowEverProvesACycle() {
        val policy = ForegroundWindowPolicy
        for (config in ForegroundWindowPolicy.DebateWindowConfig.entries) {
            assertFalse(policy.provesFullCycle(config))
        }
    }

    @Test
    fun windowOptions_haveDistinctArabicLabelsAndDescriptions() {
        val configs = ForegroundWindowPolicy.DebateWindowConfig.entries
        assertEquals(3, configs.size)
        val labels = configs.map { it.uiLabelAr }
        assertEquals(3, labels.toSet().size)
        val descriptions = configs.map { it.uiDescriptionAr }
        assertEquals(3, descriptions.toSet().size)
        for (config in configs) {
            assertTrue(config.uiLabelAr.isNotBlank())
            assertTrue(config.uiDescriptionAr.isNotBlank())
        }
        // The smoke option says plainly what it does NOT prove.
        assertTrue(
            ForegroundWindowPolicy.DebateWindowConfig.TEST_1H.uiDescriptionAr
                .contains("لا تثبت")
        )
        // The production option warns against picking it before the smoke passes.
        assertTrue(
            ForegroundWindowPolicy.DebateWindowConfig.DEFAULT_5H.uiDescriptionAr
                .contains("قبل نجاح الدخان")
        )
    }

    @Test
    fun phases_haveDistinctCriteriaAndOrderedHourRanges() {
        val smoke = ForegroundWindowPolicy.FgsTestPhase.SMOKE_1H
        val endurance = ForegroundWindowPolicy.FgsTestPhase.ENDURANCE_2_5H
        val cycle = ForegroundWindowPolicy.FgsTestPhase.CYCLE_24H
        assertEquals(1L, smoke.minWindowHours)
        assertEquals(1L, smoke.maxWindowHours)
        assertEquals(2L, endurance.minWindowHours)
        assertEquals(5L, endurance.maxWindowHours)
        assertTrue(smoke.successCriteria.isNotBlank())
        assertTrue(endurance.successCriteria.isNotBlank())
        assertTrue(cycle.successCriteria.isNotBlank())
        assertTrue(smoke.successCriteria != endurance.successCriteria)
        assertTrue(endurance.successCriteria != cycle.successCriteria)
        // The smoke criteria state the limitation explicitly.
        assertTrue(smoke.successCriteria.contains("Proves NOTHING"))
    }
}
