package com.musa.ai

import com.musa.ai.control.CAPTURE_SESSION_MAX_MS
import com.musa.ai.control.CaptureProof
import com.musa.ai.control.CaptureSessionCloseReason
import com.musa.ai.control.SecondVirtualDisplayOutcome
import com.musa.ai.control.SecondVirtualDisplayResult
import com.musa.ai.control.SkippedVisionStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests for [CaptureProof] — no Android, no clock,
 * plain JUnit 4.
 *
 * Council Round 6, item C-046. Covers the two capture runs and the
 * expiry hole the C-044 watchdog closes:
 *  - a clean grant run (1 consent, 3 frames, clean close, watchdog
 *    expiry DURING a long step, experiment recorded) passes;
 *  - a 2-frame run fails CONSENT_AND_FRAMES;
 *  - a refusal run with listed skips passes REFUSAL_CLARITY, while
 *    a refusal with an empty skip list fails it;
 *  - a lazy boundary close (75 s, engine finally, step already
 *    returned) fails EXPIRY_DURING_LONG_STEP — that is exactly the
 *    hole the watchdog was built to close;
 *  - a frame returned after expiry fails it too;
 *  - a missing experiment result fails SECOND_VD_RECORDED, while a
 *    SecurityException outcome PASSES it (recorded, never judged).
 *
 * No device and no real MediaProjection is involved here; the device
 * plans are council/round6/C-046_DEVICE_PROOFS_FGS_CAPTURE.md §6.
 */
class CaptureProofTest {

    companion object {
        private const val START: Long = 1_700_000_000_000L

        private fun vdResult(
            outcome: SecondVirtualDisplayOutcome = SecondVirtualDisplayOutcome.SECURITY_EXCEPTION,
            message: String? = "createVirtualDisplay: second display not allowed"
        ) = SecondVirtualDisplayResult(
            outcome = outcome,
            exceptionClass = if (outcome == SecondVirtualDisplayOutcome.SECURITY_EXCEPTION) {
                "java.lang.SecurityException"
            } else {
                null
            },
            exceptionMessage = message,
            deviceModel = "Honor 600 Pro",
            androidSdk = 34
        )

        private fun expiryProof(
            closedAtMs: Long = START + CAPTURE_SESSION_MAX_MS + 200L,
            stepEndedAtMs: Long? = null,
            closedByWatchdog: Boolean = true,
            closeReason: CaptureSessionCloseReason? = CaptureSessionCloseReason.TIMEOUT,
            frameReturnedAfterExpiry: Boolean = false
        ) = CaptureProof.ExpiryDuringLongStepProof(
            sessionStartedAtMs = START,
            stepStartedAtMs = START + 1_000L,
            sessionClosedAtMs = closedAtMs,
            stepEndedAtMs = stepEndedAtMs,
            closedByWatchdog = closedByWatchdog,
            closeReason = closeReason,
            frameAttemptedAfterExpiry = true,
            frameReturnedAfterExpiry = frameReturnedAfterExpiry
        )

        private fun grantRecord() = CaptureProof.CaptureProofRecord(
            consentGranted = true,
            framesGrabbed = 3,
            skippedVision = emptyList(),
            sessionCloseReason = CaptureSessionCloseReason.TIMEOUT,
            sessionClosedCleanly = true,
            expiryProof = expiryProof(),
            secondVirtualDisplay = vdResult()
        )

        private fun refusalRecord() = CaptureProof.CaptureProofRecord(
            consentGranted = false,
            framesGrabbed = 0,
            skippedVision = listOf(
                SkippedVisionStep("step-2", "افتح الإعدادات", "denied"),
                SkippedVisionStep("step-3", "التقط الشاشة وحللها", "denied")
            ),
            sessionCloseReason = null,
            sessionClosedCleanly = false,
            expiryProof = null,
            secondVirtualDisplay = vdResult()
        )
    }

    @Test
    fun cleanGrantRun_passesEveryCriterion() {
        val verdict = CaptureProof.evaluate(grantRecord(), expectGrant = true)
        assertTrue(verdict.passed)
        assertTrue(verdict.grantRun)
        assertEquals(4, verdict.results.size)
        assertTrue(verdict.results.all { it.passed })
        assertTrue(verdict.reportText(grantRecord()).contains("CAPTURE PROOF PASSED"))
    }

    @Test
    fun twoFrames_failsConsentAndFramesOnly() {
        val verdict = CaptureProof.evaluate(
            grantRecord().copy(framesGrabbed = 2), expectGrant = true
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == CaptureProof.CaptureCriterion.CONSENT_AND_FRAMES
            }.passed
        )
        assertEquals(1, verdict.results.count { !it.passed })
    }

    @Test
    fun refusalRun_withListedSkips_passes() {
        val record = refusalRecord()
        val verdict = CaptureProof.evaluate(record, expectGrant = false)
        assertTrue(verdict.passed)
        assertFalse(verdict.grantRun)
        assertEquals(3, verdict.results.size)
        val report = verdict.reportText(record)
        assertTrue(report.contains("لم تُنفَّذ 2 خطوة تحتاج رؤية"))
    }

    @Test
    fun refusalRun_withEmptySkipList_failsRefusalClarity() {
        val verdict = CaptureProof.evaluate(
            refusalRecord().copy(skippedVision = emptyList()), expectGrant = false
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == CaptureProof.CaptureCriterion.REFUSAL_CLARITY
            }.passed
        )
    }

    @Test
    fun lazyBoundaryCloseAt75s_failsExpiryDuringLongStep() {
        // The step returned at 70 s and the engine's finally closed
        // the session at 75 s: the cap was NOT enforced during the
        // step. This is the exact hole the C-044 watchdog closes.
        val verdict = CaptureProof.evaluate(
            grantRecord().copy(
                expiryProof = expiryProof(
                    closedAtMs = START + 75_000L,
                    stepEndedAtMs = START + 70_000L,
                    closedByWatchdog = false,
                    closeReason = CaptureSessionCloseReason.PLAN_END
                ),
                sessionCloseReason = CaptureSessionCloseReason.PLAN_END
            ),
            expectGrant = true
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == CaptureProof.CaptureCriterion.EXPIRY_DURING_LONG_STEP
            }.passed
        )
    }

    @Test
    fun frameReturnedAfterExpiry_failsExpiryDuringLongStep() {
        val verdict = CaptureProof.evaluate(
            grantRecord().copy(
                expiryProof = expiryProof(frameReturnedAfterExpiry = true)
            ),
            expectGrant = true
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == CaptureProof.CaptureCriterion.EXPIRY_DURING_LONG_STEP
            }.passed
        )
    }

    @Test
    fun expiryNeverTested_failsExpiryDuringLongStep() {
        val verdict = CaptureProof.evaluate(
            grantRecord().copy(expiryProof = null), expectGrant = true
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == CaptureProof.CaptureCriterion.EXPIRY_DURING_LONG_STEP
            }.passed
        )
    }

    @Test
    fun missingExperimentResult_failsSecondVdRecorded() {
        val verdict = CaptureProof.evaluate(
            grantRecord().copy(secondVirtualDisplay = null), expectGrant = true
        )
        assertFalse(verdict.passed)
        assertFalse(
            verdict.results.single {
                it.criterion == CaptureProof.CaptureCriterion.SECOND_VD_RECORDED
            }.passed
        )
    }

    @Test
    fun securityExceptionOutcome_passesSecondVdRecorded_recordedNotJudged() {
        val verdict = CaptureProof.evaluate(grantRecord(), expectGrant = true)
        assertTrue(
            verdict.results.single {
                it.criterion == CaptureProof.CaptureCriterion.SECOND_VD_RECORDED
            }.passed
        )
        assertTrue(
            verdict.reportText(grantRecord()).contains("SecurityException")
        )
    }

    @Test
    fun successOutcome_alsoPassesSecondVdRecorded() {
        val record = grantRecord().copy(
            secondVirtualDisplay = vdResult(
                outcome = SecondVirtualDisplayOutcome.SUCCESS, message = null
            )
        )
        val verdict = CaptureProof.evaluate(record, expectGrant = true)
        assertTrue(verdict.passed)
    }
}
