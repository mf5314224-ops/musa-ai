package com.musa.ai

import com.musa.ai.runtime.PipActionCommand
import com.musa.ai.runtime.PipDecision
import com.musa.ai.runtime.PipPolicyEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PipModeControllerUnitTest {

    @Test
    fun aspectRatio_clampsExtremeAndInvalidDimensionsInsideAndroidBounds() {
        assertEquals(16 to 9, PipPolicyEngine.clampAspectRatio(16, 9))
        assertEquals(16 to 9, PipPolicyEngine.clampAspectRatio(0, 9))
        assertEquals(16 to 9, PipPolicyEngine.clampAspectRatio(16, -4))

        val tooWide = PipPolicyEngine.clampAspectRatio(500, 100)
        assertTrue(tooWide.first.toDouble() / tooWide.second.toDouble() <= PipPolicyEngine.MAX_ASPECT_RATIO)

        val tooTall = PipPolicyEngine.clampAspectRatio(100, 500)
        assertTrue(tooTall.first.toDouble() / tooTall.second.toDouble() >= PipPolicyEngine.MIN_ASPECT_RATIO)
    }

    @Test
    fun eligibility_returnsCorrectDecisionOrCapsuleFallback() {
        assertEquals(
            PipDecision.NotNeeded,
            PipPolicyEngine.evaluateEligibility(
                hasSystemFeature = true,
                isAppOpsAllowed = true,
                isPipEnabledByUser = true,
                hasActiveSession = false
            )
        )

        assertEquals(
            PipDecision.NotNeeded,
            PipPolicyEngine.evaluateEligibility(
                hasSystemFeature = true,
                isAppOpsAllowed = true,
                isPipEnabledByUser = false,
                hasActiveSession = true
            )
        )

        val noFeature = PipPolicyEngine.evaluateEligibility(
            hasSystemFeature = false,
            isAppOpsAllowed = true,
            isPipEnabledByUser = true,
            hasActiveSession = true
        )
        assertTrue(noFeature is PipDecision.FallbackToCapsule)

        val appOpsDenied = PipPolicyEngine.evaluateEligibility(
            hasSystemFeature = true,
            isAppOpsAllowed = false,
            isPipEnabledByUser = true,
            hasActiveSession = true
        )
        assertTrue(appOpsDenied is PipDecision.FallbackToCapsule)

        assertEquals(
            PipDecision.Eligible,
            PipPolicyEngine.evaluateEligibility(
                hasSystemFeature = true,
                isAppOpsAllowed = true,
                isPipEnabledByUser = true,
                hasActiveSession = true
            )
        )
    }

    @Test
    fun commandWireParsing_acceptsKnownActionsAndRejectsUnknown() {
        assertEquals(PipActionCommand.TOGGLE_PAUSE, PipActionCommand.fromWire("TOGGLE_PAUSE"))
        assertEquals(PipActionCommand.STOP_AGENT, PipActionCommand.fromWire("STOP_AGENT"))
        assertNull(PipActionCommand.fromWire("INJECT_SHELL"))
        assertNull(PipActionCommand.fromWire(null))
    }
}