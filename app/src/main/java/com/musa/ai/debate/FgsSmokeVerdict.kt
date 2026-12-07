package com.musa.ai.debate

/*
 * C-046 — FgsSmokeVerdict: machine-checkable verdict for the 1-hour
 * FGS smoke window (phase SMOKE_1H)
 * ============================================================================
 * Item:        C-046 (Round 6 — FIX + UPLOAD + FIRST GREEN CI)
 * Title:       Device proofs for FGS + capture + verification log
 * Path:        app/src/main/java/com/musa/ai/debate/FgsSmokeVerdict.kt
 * Problem:     The C-040 smoke plan lists its pass/fail criteria in a
 *              document only. A device run's result was therefore a
 *              human judgement call — and a judgement call is where
 *              "the 1h smoke passed" quietly becomes "5h is stable"
 *              or "the 24h cycle works". The Round 5 critiques
 *              require the phases to stay distinct IN CODE, not just
 *              in prose: a 1h success is never presented as 5h or 24h
 *              proof.
 * Fix:         This file is the pure, unit-tested core of the smoke
 *              verdict. The device run hands it the OBSERVED evidence
 *              (window start/end from the notification appearing /
 *              disappearing, notification visibility, rounds movement,
 *              the 10-minute screen-off result, the saved resume
 *              point) and [evaluate] returns one pass/fail per
 *              criterion plus an overall verdict. The verdict object
 *              itself carries the limits: [SmokeVerdict]
 *              .provesProductionWindow and .provesFullCycle are
 *              ALWAYS false — a smoke pass certifies SMOKE_1H and
 *              nothing else, and the report text says so in plain
 *              language. ENDURANCE_2_5H and CYCLE_24H keep their own
 *              evidence (hourly samples + [HourlyWindowTelemetry]
 *              .batteryReport, re-arm delays +
 *              [RearmDelayRecorder.summarize]) and are never derived
 *              from a smoke verdict.
 * Dependencies: NONE added. Pure Kotlin, no Android classes, no
 *   clock access — every value is injected, so it runs on the JVM.
 * Integration: the device tester fills [SmokeWindowEvidence] from
 *   the §5 run sheet (council/round6/C-046_DEVICE_PROOFS_FGS_
 *   CAPTURE.md) and records [SmokeVerdict.reportText] in the test
 *   report. Nothing in the app calls evaluate() at runtime — it is
 *   a test-evaluation instrument, not a runtime gate.
 * Test:       FgsSmokeVerdictTest (JVM): a clean 1h run passes every
 *   criterion; a 48-minute window fails DURATION; a missing
 *   notification fails NOTIFICATION; a screen-off probe that was
 *   never run fails SCREEN_OFF; a resume point with itemId "none"
 *   or round 0 fails RESUME_POINT; a 2h/5h config fails CONFIG
 *   (this verdict certifies the 1h smoke only); every verdict —
 *   pass or fail — reports provesProductionWindow = false and
 *   provesFullCycle = false.
 * Security / performance: no I/O, no permissions, no data leaves
 *   the device; the verdict is computed from values the tester
 *   already observed.
 */

object FgsSmokeVerdict {

    /** Allowed deviation of the observed window length from 1h (C-040 §5.2). */
    const val DURATION_TOLERANCE_MS: Long = 5L * 60_000L

    /** The smoke window is exactly one hour. */
    const val SMOKE_WINDOW_MS: Long = ForegroundWindowPolicy.HOUR_MS

    /**
     * Observed evidence of one smoke-window device run. Every field
     * is something the tester SAW on the phone — times from the
     * notification appearing/disappearing, the rounds counter, the
     * screen-off probe, the saved resume point — never an estimate.
     */
    data class SmokeWindowEvidence(
        /** The window config the run used (must be TEST_1H for a smoke verdict). */
        val config: ForegroundWindowPolicy.DebateWindowConfig,
        /** When the ongoing notification first appeared (ms since epoch). */
        val windowStartMs: Long,
        /** When the ongoing notification disappeared (ms since epoch). */
        val windowEndMs: Long,
        /** True when the ongoing notification stayed visible the whole hour. */
        val notificationVisibleAllHour: Boolean,
        /** True when the rounds counter had advanced by the 30-minute check. */
        val roundsAdvancedBy30Min: Boolean,
        /** The 10-minute screen-off probe result, or null when the probe was never run. */
        val screenOff: HourlyWindowTelemetry.ScreenOffCheck?,
        /** True when the saved resume point has status PAUSED. */
        val resumePaused: Boolean,
        /** True when lastError starts with FOREGROUND_WINDOW_EXHAUSTED. */
        val resumeMarkerPresent: Boolean,
        /** The resume point's current item id (null / "none" means no real item). */
        val resumeItemId: String?,
        /** The resume point's round inside the item. */
        val resumeRound: Int
    )

    /** One smoke criterion, with the plain-language rule it checks. */
    enum class SmokeCriterion(val description: String) {
        /** This verdict certifies the 1h smoke window only. */
        CONFIG("run used the 1h smoke config (TEST_1H)"),
        /** Observed window length is 1h ± 5 min, clean stop after a completed round. */
        DURATION("window lasted 1h ± 5 min"),
        /** The ongoing notification stayed visible the whole hour. */
        NOTIFICATION("notification visible all hour"),
        /** The rounds counter advanced by the 30-minute check. */
        ROUNDS_ADVANCE("rounds counter advanced by 30 min"),
        /** The 10-minute screen-off probe ran and passed. */
        SCREEN_OFF("10-min screen-off probe ran and passed"),
        /** Resume point PAUSED + marker + a real item and round (>= 1 after an hour of rounds). */
        RESUME_POINT("resume point PAUSED + marker + real item/round")
    }

    /** Result of one criterion: pass/fail plus the observed value behind it. */
    data class CriterionResult(
        val criterion: SmokeCriterion,
        val passed: Boolean,
        val detail: String
    )

    /** The verdict for one smoke run: per-criterion results plus the hard limits. */
    data class SmokeVerdict(
        val results: List<CriterionResult>,
        /** The phase this verdict certifies — always SMOKE_1H. */
        val phase: ForegroundWindowPolicy.FgsTestPhase =
            ForegroundWindowPolicy.FgsTestPhase.SMOKE_1H
    ) {
        /** True only when every criterion passed. */
        val passed: Boolean get() = results.all { it.passed }

        /**
         * ALWAYS false: a 1h smoke pass is explicitly NOT evidence
         * that a 5h window is stable. Only a 5h window run proves a
         * 5h window (see ForegroundWindowPolicy.provesProductionWindow).
         */
        val provesProductionWindow: Boolean get() = false

        /**
         * ALWAYS false: no single window proves a full 24h cycle —
         * a cycle is proven only by two consecutive windows with a
         * respected cooldown and an automatic re-arm in between.
         */
        val provesFullCycle: Boolean get() = false

        /** One-line verdict: which criteria failed, if any. */
        fun reportText(): String {
            val failed = results.filter { !it.passed }
            val head = if (passed) {
                "SMOKE_1H PASSED — all ${results.size} criteria met."
            } else {
                "SMOKE_1H FAILED — ${failed.size} of ${results.size} criteria failed: " +
                    failed.joinToString(", ") { it.criterion.name }
            }
            val limits = " This pass proves NOTHING about a 5h window " +
                "or a 24h cycle (provesProductionWindow=false, " +
                "provesFullCycle=false)."
            val details = results.joinToString("\n") { result ->
                "- ${result.criterion.name}: " +
                    (if (result.passed) "PASS" else "FAIL") +
                    " — ${result.detail}"
            }
            return "$head$limits\n$details"
        }
    }

    /**
     * Evaluates one smoke run. A config other than TEST_1H fails
     * CONFIG outright: a 2h or 5h run is an endurance run, and this
     * verdict must never certify it as a smoke pass. A missing
     * screen-off probe fails SCREEN_OFF — the probe is part of the
     * smoke gate (C-040 §5.2), not optional. A resume round of 0
     * fails RESUME_POINT: after an hour in which the rounds counter
     * advanced, at least one round must have completed.
     */
    fun evaluate(evidence: SmokeWindowEvidence): SmokeVerdict {
        val observedMs = evidence.windowEndMs - evidence.windowStartMs
        val durationOk = observedMs in
            (SMOKE_WINDOW_MS - DURATION_TOLERANCE_MS)..
            (SMOKE_WINDOW_MS + DURATION_TOLERANCE_MS)
        val results = listOf(
            CriterionResult(
                criterion = SmokeCriterion.CONFIG,
                passed = evidence.config == ForegroundWindowPolicy.DebateWindowConfig.TEST_1H,
                detail = "config=${evidence.config.name} (expected TEST_1H)"
            ),
            CriterionResult(
                criterion = SmokeCriterion.DURATION,
                passed = durationOk,
                detail = "observed window ${observedMs / 60_000L} min " +
                    "(expected 60 ± 5 min)"
            ),
            CriterionResult(
                criterion = SmokeCriterion.NOTIFICATION,
                passed = evidence.notificationVisibleAllHour,
                detail = if (evidence.notificationVisibleAllHour) {
                    "notification visible the whole hour"
                } else {
                    "notification was missing during the hour"
                }
            ),
            CriterionResult(
                criterion = SmokeCriterion.ROUNDS_ADVANCE,
                passed = evidence.roundsAdvancedBy30Min,
                detail = if (evidence.roundsAdvancedBy30Min) {
                    "rounds counter advanced by the 30-minute check"
                } else {
                    "rounds counter did not advance by 30 min (stall signal)"
                }
            ),
            CriterionResult(
                criterion = SmokeCriterion.SCREEN_OFF,
                passed = evidence.screenOff?.passed == true,
                detail = when (val check = evidence.screenOff) {
                    null -> "screen-off probe was never run"
                    else -> "screen-off probe ${check.screenOffMinutes} min: " +
                        "notification ${if (check.notificationVisibleAfter) "still shown" else "MISSING"}, " +
                        "rounds ${check.roundsBefore} → ${check.roundsAfter}"
                }
            ),
            CriterionResult(
                criterion = SmokeCriterion.RESUME_POINT,
                passed = evidence.resumePaused && evidence.resumeMarkerPresent &&
                    !evidence.resumeItemId.isNullOrEmpty() &&
                    evidence.resumeItemId != "none" && evidence.resumeRound >= 1,
                detail = "paused=${evidence.resumePaused}, " +
                    "marker=${evidence.resumeMarkerPresent}, " +
                    "item=${evidence.resumeItemId ?: "null"}, " +
                    "round=${evidence.resumeRound}"
            )
        )
        return SmokeVerdict(results = results)
    }
}
