package com.musa.ai.debate

/**
 * Pure foreground-window policy for the Musa AI self-improvement debate loop.
 *
 * Council Round 3, item C-031. This is the testable extraction of the window
 * design agreed in Round 2 (Gemini Round 1 flaw 6a, MERGE_TABLE_R2.md §6):
 * Android 14 caps a dataSync foreground service at 6 hours in any 24-hour
 * period, so the loop runs in bounded foreground windows instead of one
 * uninterrupted run.
 *
 * Design (must stay in sync with [DebateForegroundService] in
 * DebatePersistence.kt — same values, duplicated here on purpose so this
 * policy stays pure and unit-testable):
 * - a window lasts [WINDOW_MS] (5 hours — 1 hour of margin under the 6h cap);
 * - when a window ends, the loop pauses with PauseReason.FOREGROUND_WINDOW,
 *   saves a PAUSED resume point marked WINDOW_EXHAUSTED_MARKER, and stops
 *   the service; DebateWorker only re-arms it after [COOLDOWN_MS] (19h);
 * - 5h run + 19h rest = one 24h cycle, so the next window starts with a
 *   full budget. "Infinite" describes the task queue — it never empties —
 *   not a single uninterrupted foreground run.
 *
 * Cycle semantics: [windowStartMs] is the start of any one window; the
 * policy treats time as repeating 24h cycles from it, so a call with
 * `nowMs` days later is answered against the cycle that contains `nowMs`
 * (a device that was off for days is never re-armed into a window that
 * already ended).
 *
 * Purity rules: no Android classes, no WorkManager, no Room, no clock
 * access. Every function takes an explicit `nowMs` (epoch milliseconds),
 * so tests inject the clock. No clock is read anywhere in this file.
 *
 * C-035 (Round 4): the window length is now configurable instead of a
 * hard-coded 5h. [DebateWindowConfig] offers the three supported lengths
 * (1h smoke — the default since C-040 — 2h short, 5h production
 * maximum); the cycle stays exactly 24h, so
 * a shorter window means a longer cooldown (1h run + 23h rest, 2h + 22h).
 * Every window function below has an overload that takes an explicit
 * `windowMs`; the original two-argument signatures are kept unchanged
 * and delegate to the overloads with [WINDOW_MS], so the 12 existing
 * unit tests keep passing untouched.
 *
 * C-040 (Round 5 — MERGE_R4_CRITIQUES.md, agreed decision): the DEFAULT
 * is now the 1h smoke window, NOT 5h. A 5h window must never be the
 * default before it is measured: the owner starts short and picks a
 * longer window explicitly in Settings, with a plain description of
 * what each length proves. The three test phases are distinct types
 * ([FgsTestPhase]) with different success criteria — a 1h smoke pass
 * proves NOTHING about a 5h window or a 24h cycle, and the code says
 * so ([provesProductionWindow], [provesFullCycle]). [WINDOW_MS] /
 * [COOLDOWN_MS] still describe the 5h production window (the maximum),
 * not the default.
 */
object ForegroundWindowPolicy {

    /** One hour in milliseconds. */
    const val HOUR_MS: Long = 3_600_000L

    /**
     * Maximum foreground run per window: 5 hours, leaving 1 hour of margin
     * under Android 14's 6h/24h dataSync cap. Mirrors
     * DebateForegroundService.FOREGROUND_WINDOW_BUDGET_MS.
     */
    const val WINDOW_MS: Long = 5L * HOUR_MS

    /**
     * Rest after a window ends: 19 hours. Mirrors
     * DebateForegroundService.WINDOW_COOLDOWN_MS.
     */
    const val COOLDOWN_MS: Long = 19L * HOUR_MS

    /** One full cycle: window + cooldown = exactly 24 hours. */
    const val CYCLE_MS: Long = WINDOW_MS + COOLDOWN_MS

    /**
     * C-035 — supported foreground-window lengths. The cycle is always
     * exactly 24h (the system's rolling 24h budget window), so the
     * cooldown is derived: cooldown = 24h − window. A shorter window is
     * a test/smoke instrument, never a way to run more than 6h/day: the
     * system cap is per 24h regardless of how the window is sliced.
     *
     * C-040 — the DEFAULT is [TEST_1H] (see [DEFAULT]). The owner starts
     * short and picks a longer window explicitly in Settings; each
     * option carries its plain Arabic description ([uiLabelAr],
     * [uiDescriptionAr]) so the choice is informed, and each option
     * maps to the test phase it exercises ([phaseFor]).
     */
    enum class DebateWindowConfig(
        val windowHours: Long,
        /** Short Arabic label shown in Settings, e.g. "ساعة واحدة — دخان". */
        val uiLabelAr: String,
        /** Plain Arabic description shown under the label in Settings. */
        val uiDescriptionAr: String
    ) {
        /** Smoke-test mode (Phase 0 of C-035, default since C-040): 1h run + 23h rest. */
        TEST_1H(
            1L,
            "ساعة واحدة — دخان",
            "البوابة الأولى: تثبت أن الحلقة تبدأ وتعمل وتتوقف نظيفاً. " +
                "لا تثبت استقرار 5 ساعات ولا دورة 24 ساعة. ابدأ بها دائماً."
        ),

        /** Short mode: 2h run + 22h rest. */
        SHORT_2H(
            2L,
            "ساعتان — تحمّل قصير",
            "تحمّل واستهلاك طاقة فوق الدخان. ما زالت لا تثبت نافذة 5 ساعات."
        ),

        /** Production window (maximum, NOT the default since C-040): 5h run + 19h rest. */
        DEFAULT_5H(
            5L,
            "5 ساعات — إنتاج",
            "نافذة الإنتاج الكاملة (5 ساعات تشغيل + 19 ساعة تهدئة). " +
                "لا تخترها قبل نجاح الدخان."
        );

        /** Window length in milliseconds. */
        val windowMs: Long get() = windowHours * ForegroundWindowPolicy.HOUR_MS

        /** Cooldown in milliseconds: 24h minus the window. */
        val cooldownMs: Long get() = ForegroundWindowPolicy.CYCLE_MS - windowMs

        /** Cooldown in whole hours (23, 22, 19). */
        val cooldownHours: Long get() = cooldownMs / ForegroundWindowPolicy.HOUR_MS

        companion object {
            /**
             * C-040 — the default window configuration: the 1h smoke
             * window. Agreed in MERGE_R4_CRITIQUES.md: "الافتراضي في
             * DebateWindowConfig → 1h لا 5h". A 5h window becomes the
             * active choice only when the owner picks it explicitly in
             * Settings after the smoke test passes.
             */
            val DEFAULT: DebateWindowConfig = TEST_1H
        }
    }

    /**
     * C-040 — the three distinct foreground-window test phases. They
     * are different kinds of evidence with different success criteria;
     * a pass in an earlier phase is never treated as a pass in a later
     * one. The full device protocol (steps, hourly tables, screen-off
     * test, recording forms) is council/round5/C-040_FGS_SMOKE_1H.md.
     */
    enum class FgsTestPhase(
        /** Shortest window, in whole hours, that exercises this phase. */
        val minWindowHours: Long,
        /** Longest window, in whole hours, that exercises this phase. */
        val maxWindowHours: Long,
        /** What counts as a pass — different per phase, by design. */
        val successCriteria: String
    ) {
        /**
         * First gate: one 1h window. Proves the loop starts, runs,
         * stops cleanly after a completed round, and saves a correct
         * resume point — nothing more.
         */
        SMOKE_1H(
            1L, 1L,
            "Window 1h ± 5min with a clean stop after a completed round; " +
                "notification visible all hour; rounds counter advances every " +
                "30 min; resume point PAUSED + FOREGROUND_WINDOW_EXHAUSTED + " +
                "real item/round; 10-min screen-off survives with the " +
                "notification still shown. Proves NOTHING about a 5h window " +
                "or a 24h cycle."
        ),

        /**
         * Second gate: 2–5h windows. Proves the loop survives longer
         * runs and measures what they cost (hourly battery, temperature,
         * charger state, rounds — see HourlyWindowTelemetry).
         */
        ENDURANCE_2_5H(
            2L, 5L,
            "Window 2–5h ± 5min, clean stop, hourly battery/temperature/" +
                "charger/rounds recorded every hour; no battery below 15% " +
                "and no temperature at or above 45°C; notification and " +
                "rounds counter live all window."
        ),

        /**
         * Third gate: two consecutive windows on the 24h cycle. Proves
         * the cooldown is respected, the WorkManager re-arm is
         * automatic, and the loop resumes from the same item/round.
         * No single window proves this phase — it is a property of a
         * sequence of windows, which is why [provesFullCycle] is false
         * for every config.
         */
        CYCLE_24H(
            1L, 5L,
            "Two consecutive windows on the 24h cycle: cooldown respected " +
                "(no early re-arm), automatic WorkManager re-arm within " +
                "±15 min of schedule (delay recorded as a measurement, " +
                "never a failure — see RearmDelayRecorder), resume from " +
                "the same item and round."
        );
    }

    /**
     * C-040 — the phase a single window of [config] exercises. A 1h
     * window exercises only SMOKE_1H; a 2h or 5h window exercises
     * ENDURANCE_2_5H. CYCLE_24H is exercised by running two windows in
     * sequence, never by one window of any length.
     */
    fun phaseFor(config: DebateWindowConfig): FgsTestPhase = when (config) {
        DebateWindowConfig.TEST_1H -> FgsTestPhase.SMOKE_1H
        DebateWindowConfig.SHORT_2H,
        DebateWindowConfig.DEFAULT_5H -> FgsTestPhase.ENDURANCE_2_5H
    }

    /**
     * C-040 — true only for the 5h production window. A 1h smoke pass
     * (or a 2h pass) is explicitly NOT evidence that a 5h window is
     * stable on MagicOS 11; only a 5h window run proves a 5h window.
     */
    fun provesProductionWindow(config: DebateWindowConfig): Boolean =
        config == DebateWindowConfig.DEFAULT_5H

    /**
     * C-040 — always false: no single window, of any length, proves a
     * full 24h cycle. A cycle is proven only by two consecutive windows
     * with a respected cooldown and an automatic re-arm in between
     * (FgsTestPhase.CYCLE_24H). This function exists so the claim can
     * never be made by accident in code or UI.
     */
    fun provesFullCycle(@Suppress("UNUSED_PARAMETER") config: DebateWindowConfig): Boolean = false

    /**
     * Cooldown for an explicit window length: 24h minus the window.
     * Valid windows are 1h..5h: below 1h the smoke test measures
     * nothing, above 5h there is no margin left under the 6h cap.
     */
    fun cooldownMsFor(windowMs: Long): Long {
        require(windowMs in HOUR_MS..WINDOW_MS) {
            "windowMs must be 1h..5h, was ${windowMs}ms"
        }
        return CYCLE_MS - windowMs
    }

    /** Window length in milliseconds for a [DebateWindowConfig]. */
    fun windowMsFor(config: DebateWindowConfig): Long = config.windowMs

    /**
     * Start of the window in the cycle that contains [nowMs], or
     * [windowStartMs] itself when [nowMs] is before the first window.
     */
    private fun currentWindowStartMs(nowMs: Long, windowStartMs: Long): Long {
        if (nowMs < windowStartMs) return windowStartMs
        val cycles = (nowMs - windowStartMs) / CYCLE_MS
        return windowStartMs + cycles * CYCLE_MS
    }

    /**
     * End of the window that starts at [windowStartMs] (exclusive bound:
     * at exactly this instant the window is over).
     */
    fun windowEndMs(windowStartMs: Long): Long = windowEndMs(windowStartMs, WINDOW_MS)

    /** [windowEndMs] for an explicit window length (C-035). */
    fun windowEndMs(windowStartMs: Long, windowMs: Long): Long =
        windowStartMs + windowMs

    /**
     * True while the loop is allowed to run in the foreground: from a
     * window start (inclusive) up to, but not including, its end. False
     * before the first window starts (clock moved backwards) and during
     * any cooldown.
     */
    fun isWithinWindow(nowMs: Long, windowStartMs: Long): Boolean =
        isWithinWindow(nowMs, windowStartMs, WINDOW_MS)

    /** [isWithinWindow] for an explicit window length (C-035). */
    fun isWithinWindow(nowMs: Long, windowStartMs: Long, windowMs: Long): Boolean {
        if (nowMs < windowStartMs) return false
        val start = currentWindowStartMs(nowMs, windowStartMs)
        return nowMs < start + windowMs
    }

    /**
     * Start of the next window after the cooldown: the first window start
     * strictly after [nowMs]. If [nowMs] is before the first window, that
     * window itself is next. If the device was away for whole cycles, whole
     * 24h cycles are skipped so the answer is never a window that already
     * ended.
     */
    fun nextWindowStartMs(nowMs: Long, windowStartMs: Long): Long {
        if (nowMs < windowStartMs) return windowStartMs
        return currentWindowStartMs(nowMs, windowStartMs) + CYCLE_MS
    }

    /**
     * Milliseconds left in the cooldown, i.e. until the next window may
     * start. Returns 0 while a window is running, before the first window
     * starts, and once the cooldown has fully elapsed (the next window is
     * due now).
     */
    fun cooldownRemainingMs(nowMs: Long, windowStartMs: Long): Long =
        cooldownRemainingMs(nowMs, windowStartMs, WINDOW_MS)

    /** [cooldownRemainingMs] for an explicit window length (C-035). */
    fun cooldownRemainingMs(nowMs: Long, windowStartMs: Long, windowMs: Long): Long {
        if (nowMs < windowStartMs) return 0L
        val start = currentWindowStartMs(nowMs, windowStartMs)
        if (nowMs < start + windowMs) return 0L
        return start + CYCLE_MS - nowMs
    }

    /**
     * True when the loop must pause for the foreground window: the current
     * window has ended and the cooldown has not finished yet. This is the
     * condition under which the service pauses with
     * PauseReason.FOREGROUND_WINDOW, saves the WINDOW_EXHAUSTED_MARKER
     * resume point, and stops itself. False while a window runs, and
     * false again once the cooldown elapsed (time to re-arm).
     */
    fun shouldPauseForWindow(nowMs: Long, windowStartMs: Long): Boolean =
        shouldPauseForWindow(nowMs, windowStartMs, WINDOW_MS)

    /** [shouldPauseForWindow] for an explicit window length (C-035). */
    fun shouldPauseForWindow(nowMs: Long, windowStartMs: Long, windowMs: Long): Boolean {
        if (nowMs < windowStartMs) return false
        val start = currentWindowStartMs(nowMs, windowStartMs)
        return nowMs >= start + windowMs && nowMs < start + CYCLE_MS
    }
}
