package com.musa.ai

import com.musa.ai.control.CaptureConsentGate
import com.musa.ai.control.CaptureConsentRequester
import com.musa.ai.control.CaptureTokenState
import com.musa.ai.control.ConsentDecision
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-028 — CaptureConsentGateTest: pure JVM unit tests, no Android.
 * The gate has no Android import, so every path is testable here with a
 * fake requester (the Activity-side dialog is replaced by a lambda).
 * The engine path itself (captureAndLocate -> gate -> retry frame) is
 * NOT covered here: MusaAccessibilityService is an Android service and
 * cannot be faked on the JVM; it needs the on-device test in C-018 (d).
 */
class CaptureConsentGateTest {

    /** Fake requester: answers from a script, counts how often it was asked. */
    private class FakeRequester(private val answers: List<Boolean>) : CaptureConsentRequester {
        var calls: Int = 0
            private set
        val script: MutableList<Boolean> = answers.toMutableList()

        override suspend fun requestFreshConsent(): Boolean {
            calls++
            return if (script.isNotEmpty()) script.removeAt(0) else false
        }
    }

    @Test
    fun grant_stepResumes_andNextUsableTokenNeedsNoDialog() = runBlocking {
        val requester = FakeRequester(listOf(true))
        val gate = CaptureConsentGate(requester)
        // Token spent after the first frame: a dialog is needed.
        assertEquals(ConsentDecision.CONSENT_GRANTED, gate.ensureFreshGrant { false })
        assertEquals(1, requester.calls)
        assertEquals(1, gate.requestsUsedInPlan)
        assertEquals(CaptureTokenState.ARMED, gate.tokenState)
        // The fresh grant is armed: the next capture needs no dialog.
        assertEquals(ConsentDecision.READY, gate.ensureFreshGrant { true })
        assertEquals(1, requester.calls)
        assertEquals(1, gate.requestsUsedInPlan)
    }

    @Test
    fun denial_returnsCaptureUnavailableCleanly() = runBlocking {
        val requester = FakeRequester(listOf(false))
        val gate = CaptureConsentGate(requester)
        assertEquals(ConsentDecision.CONSENT_DENIED, gate.ensureFreshGrant { false })
        assertEquals(1, requester.calls)
        assertEquals(1, gate.requestsUsedInPlan)
        assertEquals(CaptureTokenState.NOT_GRANTED, gate.tokenState)
        assertFalse(gate.isCaptureDisabledForPlan)
    }

    @Test
    fun noRequester_neverAsks_andDeniesWithoutSpendingBudget() = runBlocking {
        val gate = CaptureConsentGate(requester = null)
        assertEquals(ConsentDecision.CONSENT_DENIED, gate.ensureFreshGrant { false })
        assertEquals(0, gate.requestsUsedInPlan)
        assertFalse(gate.isCaptureDisabledForPlan)
    }

    @Test
    fun capExceeded_disablesCaptureLayerForRestOfPlan() = runBlocking {
        val requester = FakeRequester(listOf(true, true, true))
        val gate = CaptureConsentGate(requester, maxConsentRequestsPerPlan = 3)
        // Three capture steps, each spending the token again: 3 grants.
        repeat(3) {
            assertEquals(ConsentDecision.CONSENT_GRANTED, gate.ensureFreshGrant { false })
        }
        assertEquals(3, requester.calls)
        // Fourth capture step: cap hit — no dialog, layer disabled.
        assertEquals(ConsentDecision.CAPTURE_DISABLED, gate.ensureFreshGrant { false })
        assertEquals(3, requester.calls)
        assertTrue(gate.isCaptureDisabledForPlan)
        // Still disabled for the rest of the plan, without asking again.
        assertEquals(ConsentDecision.CAPTURE_DISABLED, gate.ensureFreshGrant { false })
        assertEquals(3, requester.calls)
    }

    @Test
    fun capExceeded_resetForPlan_reEnablesLayerWithFreshBudget() = runBlocking {
        val requester = FakeRequester(listOf(true, true, true, true))
        val gate = CaptureConsentGate(requester, maxConsentRequestsPerPlan = 3)
        repeat(3) { gate.ensureFreshGrant { false } }
        assertEquals(ConsentDecision.CAPTURE_DISABLED, gate.ensureFreshGrant { false })
        gate.resetForPlan()
        assertFalse(gate.isCaptureDisabledForPlan)
        assertEquals(0, gate.requestsUsedInPlan)
        assertEquals(ConsentDecision.CONSENT_GRANTED, gate.ensureFreshGrant { false })
        assertEquals(4, requester.calls)
    }

    @Test
    fun usableToken_noConsentRequestAtAll() = runBlocking {
        val requester = FakeRequester(listOf(true))
        val gate = CaptureConsentGate(requester)
        assertEquals(ConsentDecision.READY, gate.ensureFreshGrant { true })
        assertEquals(0, requester.calls)
        assertEquals(0, gate.requestsUsedInPlan)
        assertEquals(CaptureTokenState.ARMED, gate.tokenState)
        assertFalse(gate.isCaptureDisabledForPlan)
    }

    @Test
    fun throwingRequester_countsAsDenial_notACrash() = runBlocking {
        val throwing = CaptureConsentRequester { throw IllegalStateException("dialog failed") }
        val gate = CaptureConsentGate(throwing)
        assertEquals(ConsentDecision.CONSENT_DENIED, gate.ensureFreshGrant { false })
        assertEquals(1, gate.requestsUsedInPlan)
        assertFalse(gate.isCaptureDisabledForPlan)
    }

    @Test
    fun noteTokenSpent_andNoteGranted_trackState() {
        val gate = CaptureConsentGate(requester = null)
        assertEquals(CaptureTokenState.NOT_GRANTED, gate.tokenState)
        gate.noteGranted()
        assertEquals(CaptureTokenState.ARMED, gate.tokenState)
        gate.noteTokenSpent()
        assertEquals(CaptureTokenState.SPENT, gate.tokenState)
        gate.noteNotGranted()
        assertEquals(CaptureTokenState.NOT_GRANTED, gate.tokenState)
    }
}
