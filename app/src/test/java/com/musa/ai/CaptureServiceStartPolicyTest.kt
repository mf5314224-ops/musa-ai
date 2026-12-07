package com.musa.ai

import com.musa.ai.control.CaptureServiceStartMode
import com.musa.ai.control.MusaCaptureService
import com.musa.ai.control.resolveCaptureServiceStartMode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-041 — CaptureServiceStartPolicyTest: pure JVM unit tests for the P0
 * grant-theft fix (Gemini final Round 4 code verdict, parent-verified).
 *
 * The bug: the permission result was consumed TWICE — on grant, the
 * launcher's onResult called MusaCaptureService.start(), whose legacy
 * path armed the on-demand seam (service.startCapture stores the same
 * resultData; its first captureFrame() mints a MediaProjection from
 * it), and then mintSession() called getMediaProjection() a second time
 * on the same Intent, throwing SecurityException on Android 14, so
 * openSession() failed 100%.
 *
 * The fix under test: a session-owner flag + a start-mode decision.
 * When a CaptureSessionProvider owns the session, start() runs
 * beginCaptureForeground() ONLY (the Android 14 prerequisite for
 * getMediaProjection()) and NEVER arms the legacy seam, so the grant
 * reaches mintSession() unconsumed. These tests prove the decision
 * layer: provider-owned ALWAYS resolves to FOREGROUND_ONLY, and the
 * foreground-only action is a DIFFERENT action from the legacy arm, so
 * its onStartCommand branch can never reach startCaptureSession().
 * The on-device half of the proof (the legacy seam really stays
 * disarmed after a foreground-only start) is in
 * SecondVirtualDisplayExperimentTest, which asserts isCapturing() ==
 * false after startForegroundOnly() on the device.
 */
class CaptureServiceStartPolicyTest {

    @After
    fun clearOwnership() {
        // Never leak provider ownership into another test.
        MusaCaptureService.clearSessionProviderOwnership()
        // C-043: leave the arming signal fail-closed — a completed
        // true signal from an earlier test must never leak into a
        // later test that awaits without starting.
        MusaCaptureService.prepareArmingSignal()
        MusaCaptureService.completeArming(false)
    }

    @Test
    fun defaultMode_isLegacyArm() {
        assertFalse(MusaCaptureService.sessionProviderOwnsCapture)
        assertEquals(
            CaptureServiceStartMode.LEGACY_ARM,
            resolveCaptureServiceStartMode(MusaCaptureService.sessionProviderOwnsCapture)
        )
    }

    @Test
    fun providerOwned_resolvesToForegroundOnly() {
        MusaCaptureService.markSessionProviderOwned()
        assertTrue(MusaCaptureService.sessionProviderOwnsCapture)
        assertEquals(
            CaptureServiceStartMode.FOREGROUND_ONLY,
            resolveCaptureServiceStartMode(MusaCaptureService.sessionProviderOwnsCapture)
        )
    }

    @Test
    fun clearingOwnership_returnsToLegacyArm() {
        MusaCaptureService.markSessionProviderOwned()
        assertEquals(
            CaptureServiceStartMode.FOREGROUND_ONLY,
            resolveCaptureServiceStartMode(MusaCaptureService.sessionProviderOwnsCapture)
        )
        MusaCaptureService.clearSessionProviderOwnership()
        assertFalse(MusaCaptureService.sessionProviderOwnsCapture)
        assertEquals(
            CaptureServiceStartMode.LEGACY_ARM,
            resolveCaptureServiceStartMode(MusaCaptureService.sessionProviderOwnsCapture)
        )
    }

    @Test
    fun resolve_isPureFunction_ofOwnershipFlag() {
        assertEquals(CaptureServiceStartMode.FOREGROUND_ONLY, resolveCaptureServiceStartMode(true))
        assertEquals(CaptureServiceStartMode.LEGACY_ARM, resolveCaptureServiceStartMode(false))
    }

    @Test
    fun foregroundOnlyAction_isDistinctFromLegacyStartAction() {
        // The two start paths must be different intents: the
        // foreground-only branch in onStartCommand must never fall
        // through to startCaptureSession(). If these were ever equal,
        // the P0 would be back.
        assertNotEquals(
            MusaCaptureService.ACTION_START,
            MusaCaptureService.ACTION_START_FOREGROUND_ONLY
        )
        assertNotEquals(
            MusaCaptureService.ACTION_CAPTURE_ONCE,
            MusaCaptureService.ACTION_START_FOREGROUND_ONLY
        )
    }

    @Test
    fun grantIsConsumedOnce_decisionHoldsForBothModes() {
        // The invariant, stated as the decision table the production
        // code implements: exactly one consumer per grant.
        // - Provider-owned: ONLY mintSession() calls getMediaProjection()
        //   (the service runs foreground-only and never calls
        //   service.startCapture()).
        // - Legacy (no provider): ONLY the on-demand seam's first
        //   captureFrame() calls getMediaProjection() (no session is
        //   ever minted).
        // The table has no row where both consumers run for one grant.
        val providerMode = resolveCaptureServiceStartMode(true)
        val legacyMode = resolveCaptureServiceStartMode(false)
        assertNotEquals(providerMode, legacyMode)
        assertEquals(CaptureServiceStartMode.FOREGROUND_ONLY, providerMode)
        assertEquals(CaptureServiceStartMode.LEGACY_ARM, legacyMode)
    }

    // --- C-043: arming lost-wakeup regression (JVM, no device) ---

    @Test
    fun armingSignal_completedBeforeAwait_isNotLost() = runBlocking {
        // The C-043 race: completeArming() used to zero the field the
        // instant it completed, so a waiter that read the field after
        // a fast onStartCommand saw null and returned false even
        // though the service had armed fine. The completed signal is
        // now kept, so awaiting AFTER completion still returns true.
        MusaCaptureService.prepareArmingSignal()
        MusaCaptureService.completeArming(true)
        assertTrue(MusaCaptureService.awaitArmed())
    }

    @Test
    fun armingSignal_completedFalseBeforeAwait_isKept() = runBlocking {
        // Same retention, failure side: a service that armed with
        // false (startCapture failed) must still report false to a
        // late waiter, not time out and not read a stale true.
        MusaCaptureService.prepareArmingSignal()
        MusaCaptureService.completeArming(false)
        assertFalse(MusaCaptureService.awaitArmed())
    }

    @Test
    fun armingSignal_nextStart_replacesCompletedSignal() = runBlocking {
        // A fresh start replaces the stale completed signal: a waiter
        // on the NEW signal must time out (false) instead of reading
        // the previous start's true. The 100 ms bound keeps this test
        // fast; the production timeout is ARMING_TIMEOUT_MS (5 s).
        MusaCaptureService.prepareArmingSignal()
        MusaCaptureService.completeArming(true)
        MusaCaptureService.prepareArmingSignal()
        assertFalse(MusaCaptureService.awaitArmed(timeoutMs = 100L))
        // Leave no uncompleted signal behind for the next test.
        MusaCaptureService.completeArming(false)
    }

    // --- F-2: double-start race (Gemini Round 6 Q2) ---

    @Test
    fun armingSignal_secondStartWhilePending_sharesSameSignal() = runBlocking {
        // Failure (a): a second start() while the first was still
        // pending used to overwrite armingDeferred, orphaning D1 —
        // its waiter died after 5 s with a false negative. The second
        // prepare now returns the SAME deferred, so one
        // completeArming(true) satisfies both waiters.
        val first = MusaCaptureService.prepareArmingSignal(CaptureServiceStartMode.FOREGROUND_ONLY)
        val second = MusaCaptureService.prepareArmingSignal(CaptureServiceStartMode.FOREGROUND_ONLY)
        assertSame(first, second)
        MusaCaptureService.completeArming(true)
        assertTrue(first.await())
        assertTrue(second.await())
        assertTrue(MusaCaptureService.awaitArmed(timeoutMs = 100L))
    }

    @Test
    fun armingSignal_firstIntentCompletion_doesNotLeaveOrphanedSecondSignal() = runBlocking {
        // Failure (b): Intent 1's onStartCommand used to complete a
        // DIFFERENT deferred (D2) early, while D1's waiter hung and
        // D2 sat pending behind it. With coalescing there is no D2:
        // the single completeArming from the first intent satisfies
        // the shared signal, and awaitArmed() sees it completed
        // instead of timing out on an orphaned second signal.
        val first = MusaCaptureService.prepareArmingSignal(CaptureServiceStartMode.LEGACY_ARM)
        MusaCaptureService.prepareArmingSignal(CaptureServiceStartMode.LEGACY_ARM)
        MusaCaptureService.completeArming(true)
        assertTrue(first.await())
        assertTrue(MusaCaptureService.awaitArmed(timeoutMs = 100L))
    }

    @Test
    fun armingSignal_modeChange_replacesPendingSignalAndFailsItClosed() = runBlocking {
        // Same-mode starts coalesce; a start in the OTHER mode while
        // one is pending supersedes it: the old signal is completed
        // with false at once (fails closed, never orphaned for 5 s)
        // and the new start gets a fresh pending signal.
        val first = MusaCaptureService.prepareArmingSignal(CaptureServiceStartMode.FOREGROUND_ONLY)
        val second = MusaCaptureService.prepareArmingSignal(CaptureServiceStartMode.LEGACY_ARM)
        assertNotSame(first, second)
        assertTrue(first.isCompleted)
        assertFalse(first.await())
        assertFalse(MusaCaptureService.awaitArmed(timeoutMs = 100L))
        // Leave no uncompleted signal behind for the next test.
        MusaCaptureService.completeArming(false)
    }
}
