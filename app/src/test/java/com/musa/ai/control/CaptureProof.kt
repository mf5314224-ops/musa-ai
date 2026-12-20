package com.musa.ai.control

/*
 * C-046 — CaptureProof: machine-checkable record for the capture
 * device proof (consent + frames + refusal + close + 60 s expiry
 * DURING a long step + second-VirtualDisplay experiment)
 * ============================================================================
 * Item:        C-046 (Round 6 — FIX + UPLOAD + FIRST GREEN CI)
 * Title:       Device proofs for FGS + capture + verification log
 * Path:        app/src/main/java/com/musa/ai/control/CaptureProof.kt
 * Problem:     The C-041 capture device protocol lists what to prove
 *              (one consent, frames, refusal, close, 60 s cap) in a
 *              document only, and the Round 5 critiques found three
 *              gaps in it: (1) the 60 s cap was only ever checked at
 *              step boundaries — a session could sit open past 60 s
 *              while a step was retrying or suspended, so "the cap
 *              holds" was never tested DURING a long step; (2) a
 *              consent refusal had no machine-readable shape — the
 *              run could read as "everything succeeded" when vision
 *              steps were skipped; (3) the second-createVirtualDisplay
 *              experiment result was recorded in a test file, but
 *              nothing in the proof record carried it, so it could
 *              be lost between the experiment run and the report.
 * Fix:         This file is the pure, unit-tested core of the
 *              capture proof. The device run hands it the OBSERVED
 *              record — consent granted or denied, frames grabbed,
 *              skipped vision steps, how the session closed, the
 *              expiry proof from a long step, the experiment result —
 *              and [evaluate] returns one pass/fail per criterion:
 *                - CONSENT_AND_FRAMES (grant run): one consent and
 *                  at least [FRAMES_REQUIRED] (3) frames grabbed.
 *                - REFUSAL_CLARITY (refusal run): consent denied AND
 *                  every skipped vision step is listed with its id,
 *                  description and reason (skippedVisionSummary is
 *                  non-empty) — the run summary can never read as a
 *                  full success when steps were skipped.
 *                - SESSION_CLOSE: the session closed cleanly with a
 *                  recorded reason (PLAN_END / TIMEOUT / ...).
 *                - EXPIRY_DURING_LONG_STEP: the session was closed
 *                  by the independent watchdog (C-044,
 *                  SessionExpiryWatchdog) with TIMEOUT, at the cap
 *                  (± [EXPIRY_TOLERANCE_MS]), WHILE a step was still
 *                  running — and no frame was returned after expiry.
 *                  A lazy boundary close after the step returns
 *                  FAILS this criterion: that is exactly the hole
 *                  the watchdog was built to close.
 *                - SECOND_VD_RECORDED: the experiment result is
 *                  present. The OUTCOME never fails this criterion:
 *                  SUCCESS and SecurityException are both legitimate
 *                  measurements — this is a manual gate that records,
 *                  never a success condition (the design is correct
 *                  under either outcome: one display per session
 *                  never calls createVirtualDisplay() twice).
 *              A grant run and a refusal run are different runs with
 *              different criteria ([evaluate] takes [expectGrant]);
 *              a refusal run is not a failed grant run — it is a
 *              second, separate proof that refusal is reported
 *              honestly. A refusal run opens no session, so it has
 *              no session-close or expiry criteria at all (the
 *              expiry proof belongs to the grant run). The report
 *              text ([SmokeVerdict-style reportText]) carries the
 *              experiment result verbatim
 *              (formatSecondVirtualDisplayResult) and the skipped
 *              steps with their count and reason.
 * Dependencies: NONE added. Pure Kotlin, no Android classes, no
 *   clock access — every value is injected, so it runs on the JVM.
 *   Uses only CaptureSession.kt types (CaptureSessionCloseReason,
 *   SkippedVisionStep, SecondVirtualDisplayResult) and the C-044
 *   watchdog's observable outcome (RunResult
 *   .sessionForceClosedAtCap → [ExpiryDuringLongStepProof]
 *   .closedByWatchdog). CaptureSession.kt itself is NOT edited.
 * Integration: the device tester fills [CaptureProofRecord] from
 *   the §6 run sheet (council/round6/C-046_DEVICE_PROOFS_FGS_
 *   CAPTURE.md) and records [CaptureProofVerdict.reportText] in the
 *   test report. The expiry proof's inputs come from the engine's
 *   RunResult (sessionForceClosedAtCap) + the session's close
 *   reason + the step's own start/end times.
 * Test:       CaptureProofTest (JVM): a clean grant run (1 consent,
 *   3 frames, clean close, watchdog expiry during a long step,
 *   experiment recorded) passes; a 2-frame run fails
 *   CONSENT_AND_FRAMES; a refusal run with unlisted skips fails
 *   REFUSAL_CLARITY; a lazy close at 75 s fails
 *   EXPIRY_DURING_LONG_STEP; a frame returned after expiry fails
 *   it too; a missing experiment result fails SECOND_VD_RECORDED —
 *   while a SecurityException outcome PASSES it (recorded, not
 *   judged).
 * Security / performance: no I/O, no permissions, no data leaves
 *   the device; the verdict is computed from values the tester
 *   already observed.
 */

object CaptureProof {

    /** Frames a grant run must grab to prove capture works (C-041 §6). */
    const val FRAMES_REQUIRED: Int = 3

    /**
     * Tolerance on the watchdog's firing time: the cap is 60 s and
     * the watchdog fires at the cap plus coroutine scheduling
     * (single milliseconds). 5 s of tolerance absorbs scheduling
     * jitter without absorbing a lazy boundary close (which lands
     * when the step returns — seconds to minutes late).
     */
    const val EXPIRY_TOLERANCE_MS: Long = 5_000L

    /**
     * Proof that the 60 s cap fired DURING a long step — the hole
     * the C-044 independent watchdog closes. All times are epoch
     * milliseconds from the device run; [stepEndedAtMs] is null when
     * the step was still running when the session closed (the
     * expected shape: the watchdog fires mid-step).
     */
    data class ExpiryDuringLongStepProof(
        /** When the session started (its 60 s cap counts from here). */
        val sessionStartedAtMs: Long,
        /** When the long step started (before the cap, by construction). */
        val stepStartedAtMs: Long,
        /** When the session actually closed. */
        val sessionClosedAtMs: Long,
        /** When the step ended, or null when it was still running at the close. */
        val stepEndedAtMs: Long?,
        /** True when RunResult.sessionForceClosedAtCap is true — the watchdog closed it. */
        val closedByWatchdog: Boolean,
        /** The session's recorded close reason (expected TIMEOUT). */
        val closeReason: CaptureSessionCloseReason?,
        /** True when a frame was attempted after the session closed (expected: attempted, refused). */
        val frameAttemptedAfterExpiry: Boolean,
        /** True when a frame was actually returned after expiry (expected: false — a dead session returns null). */
        val frameReturnedAfterExpiry: Boolean
    ) {
        /** True when the session closed while the step was still running. */
        val closedDuringStep: Boolean
            get() = stepEndedAtMs == null || sessionClosedAtMs < stepEndedAtMs

        /** True when the close landed at the 60 s cap (± tolerance). */
        val closedAtCap: Boolean
            get() = sessionClosedAtMs - sessionStartedAtMs in
                CAPTURE_SESSION_MAX_MS..(CAPTURE_SESSION_MAX_MS + EXPIRY_TOLERANCE_MS)

        /**
         * True only when the watchdog closed the session with TIMEOUT
         * at the cap, mid-step, and no frame came back after expiry.
         * A lazy boundary close (engine finally, after the step
         * returned) fails closedByWatchdog / closedDuringStep; a
         * close 15 s late fails closedAtCap; a frame from a dead
         * session fails frameReturnedAfterExpiry.
         */
        val passed: Boolean
            get() = closedByWatchdog &&
                closeReason == CaptureSessionCloseReason.TIMEOUT &&
                closedDuringStep && closedAtCap && !frameReturnedAfterExpiry
    }

    /**
     * Observed record of one capture device run. A grant run fills
     * consent + frames; a refusal run fills consent=false +
     * skippedVision. Both runs fill the experiment result. A grant
     * run also fills the session close and — when it deliberately
     * holds a long step past the cap — the expiry proof. A refusal
     * run leaves the close reason and the expiry proof null: no
     * session was opened, so there is nothing to close and no cap
     * to test.
     */
    data class CaptureProofRecord(
        /** True when the owner tapped Allow on the plan's ONE consent dialog. */
        val consentGranted: Boolean,
        /** Frames actually grabbed in this run (CaptureSession.framesGrabbed). */
        val framesGrabbed: Int,
        /** Vision steps NOT executed because capture was unavailable (id + description + reason each). */
        val skippedVision: List<SkippedVisionStep>,
        /** How the session closed, or null when no session was ever opened. */
        val sessionCloseReason: CaptureSessionCloseReason?,
        /** True when close() ran exactly once with no exception escaping it. */
        val sessionClosedCleanly: Boolean,
        /** The expiry-during-long-step proof, or null when the run did not test it. */
        val expiryProof: ExpiryDuringLongStepProof?,
        /** The second-createVirtualDisplay experiment result, or null when it was never recorded. */
        val secondVirtualDisplay: SecondVirtualDisplayResult?
    )

    /** One capture-proof criterion, with the plain-language rule it checks. */
    enum class CaptureCriterion(val description: String) {
        /** Grant run: one consent and at least 3 frames grabbed. */
        CONSENT_AND_FRAMES("one consent + at least 3 frames grabbed"),
        /** Refusal run: every skipped vision step listed with count + reason. */
        REFUSAL_CLARITY("refusal reported: skipped steps listed with count + reason"),
        /** The session closed cleanly with a recorded reason. */
        SESSION_CLOSE("session closed cleanly with a recorded reason"),
        /** The watchdog closed the session with TIMEOUT at the cap, mid-step, no frame after expiry. */
        EXPIRY_DURING_LONG_STEP("60 s cap fired DURING a long step (watchdog, TIMEOUT, no frame after)"),
        /** The second-createVirtualDisplay experiment result is recorded (any outcome). */
        SECOND_VD_RECORDED("second-createVirtualDisplay experiment result recorded")
    }

    /** Result of one criterion: pass/fail plus the observed value behind it. */
    data class CriterionResult(
        val criterion: CaptureCriterion,
        val passed: Boolean,
        val detail: String
    )

    /** The verdict for one capture run. */
    data class CaptureProofVerdict(
        val results: List<CriterionResult>,
        /** True when this was a grant run (false = refusal run). */
        val grantRun: Boolean
    ) {
        /** True only when every criterion in this run passed. */
        val passed: Boolean get() = results.all { it.passed }

        /** One-line verdict plus per-criterion details and the experiment record. */
        fun reportText(record: CaptureProofRecord): String {
            val kind = if (grantRun) "grant run" else "refusal run"
            val failed = results.filter { !it.passed }
            val head = if (passed) {
                "CAPTURE PROOF PASSED ($kind) — all ${results.size} criteria met."
            } else {
                "CAPTURE PROOF FAILED ($kind) — ${failed.size} of ${results.size} criteria failed: " +
                    failed.joinToString(", ") { it.criterion.name }
            }
            val details = results.joinToString("\n") { result ->
                "- ${result.criterion.name}: " +
                    (if (result.passed) "PASS" else "FAIL") +
                    " — ${result.detail}"
            }
            val skipped = skippedVisionSummary(record.skippedVision)
            val skippedLine = if (skipped.isEmpty()) {
                "- skipped vision steps: none."
            } else {
                "- skipped vision steps: $skipped"
            }
            val vdLine = record.secondVirtualDisplay?.let {
                "- experiment: ${formatSecondVirtualDisplayResult(it)}"
            } ?: "- experiment: NOT RECORDED."
            return "$head\n$details\n$skippedLine\n$vdLine"
        }
    }

    /**
     * Evaluates one capture run. [expectGrant] selects the run kind:
     * a grant run must show one consent + [FRAMES_REQUIRED] frames
     * and no skipped vision steps, a clean session close, a passing
     * expiry-during-long-step proof, and a recorded experiment
     * result. A refusal run is a DIFFERENT, shorter run: it must
     * show consent denied AND every skipped step listed (a refusal
     * with an empty skip list fails REFUSAL_CLARITY — the steps went
     * somewhere and the record must say where), plus a recorded
     * experiment result. It has NO session-close or expiry criteria:
     * a denied consent opens no session, so there is nothing to
     * close and no cap to test — the expiry proof belongs to the
     * grant run. A refusal run is not a failed grant run. The
     * experiment outcome itself never fails anything: SUCCESS and
     * SecurityException both pass SECOND_VD_RECORDED — the gate
     * records, it does not judge.
     */
    fun evaluate(record: CaptureProofRecord, expectGrant: Boolean): CaptureProofVerdict {
        val results = mutableListOf<CriterionResult>()
        if (expectGrant) {
            results += CriterionResult(
                criterion = CaptureCriterion.CONSENT_AND_FRAMES,
                passed = record.consentGranted &&
                    record.framesGrabbed >= FRAMES_REQUIRED &&
                    record.skippedVision.isEmpty(),
                detail = "consent=${record.consentGranted}, " +
                    "frames=${record.framesGrabbed} (required $FRAMES_REQUIRED), " +
                    "skipped=${record.skippedVision.size}"
            )
            results += CriterionResult(
                criterion = CaptureCriterion.SESSION_CLOSE,
                passed = record.sessionClosedCleanly && record.sessionCloseReason != null,
                detail = "closed cleanly=${record.sessionClosedCleanly}, " +
                    "reason=${record.sessionCloseReason?.name ?: "none recorded"}"
            )
            val proof = record.expiryProof
            results += CriterionResult(
                criterion = CaptureCriterion.EXPIRY_DURING_LONG_STEP,
                passed = proof?.passed == true,
                detail = when (proof) {
                    null -> "expiry-during-long-step was never tested in this run"
                    else -> "closed by watchdog=${proof.closedByWatchdog}, " +
                        "reason=${proof.closeReason?.name ?: "none"}, " +
                        "closed during step=${proof.closedDuringStep}, " +
                        "closed at cap=${proof.closedAtCap} " +
                        "(${proof.sessionClosedAtMs - proof.sessionStartedAtMs} ms after session start), " +
                        "frame after expiry=${proof.frameReturnedAfterExpiry}"
                }
            )
        } else {
            results += CriterionResult(
                criterion = CaptureCriterion.REFUSAL_CLARITY,
                passed = !record.consentGranted &&
                    record.skippedVision.isNotEmpty() &&
                    skippedVisionSummary(record.skippedVision).isNotEmpty(),
                detail = "consent=${record.consentGranted}, " +
                    "skipped=${record.skippedVision.size} step(s): " +
                    skippedVisionSummary(record.skippedVision)
            )
            // No session was opened (consent denied), so there is
            // nothing to close and no cap to test: the close/expiry
            // criteria do not apply to a refusal run at all. A
            // record that claims a session existed after a denial
            // is a recording error, not a pass.
            results += CriterionResult(
                criterion = CaptureCriterion.SESSION_CLOSE,
                passed = record.sessionCloseReason == null,
                detail = if (record.sessionCloseReason == null) {
                    "no session was opened (consent denied) — nothing to close"
                } else {
                    "recording error: a session close (${record.sessionCloseReason}) " +
                        "is recorded although consent was denied"
                }
            )
        }
        results += CriterionResult(
            criterion = CaptureCriterion.SECOND_VD_RECORDED,
            passed = record.secondVirtualDisplay != null,
            detail = when (val vd = record.secondVirtualDisplay) {
                null -> "experiment result was never recorded"
                else -> "recorded: ${vd.outcome.name} on ${vd.deviceModel} " +
                    "(SDK ${vd.androidSdk}) — outcome is a measurement, never a failure"
            }
        )
        return CaptureProofVerdict(results = results, grantRun = expectGrant)
    }
}
