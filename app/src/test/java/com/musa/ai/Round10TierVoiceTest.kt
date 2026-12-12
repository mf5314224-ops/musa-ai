package com.musa.ai

import com.musa.ai.control.ApprovalTierGate
import com.musa.ai.control.Capability
import com.musa.ai.control.ControlTier
import com.musa.ai.voice.VoiceOrderRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round10TierVoiceTest {

    @Test fun unknownCommandFailsClosedToExtended() {
        val d = ApprovalTierGate.decide(ControlTier.BASIC, "", "", "rm -rf something")
        assertEquals(Capability.PRIVILEGED_SHELL, d.capability)
        assertFalse(d.allowed)
    }

    @Test fun basicAllowsTapButNotCapture() {
        assertTrue(ApprovalTierGate.decide(ControlTier.BASIC, "TAP_AND_TYPE", "", "tap").allowed)
        assertFalse(ApprovalTierGate.decide(ControlTier.BASIC, "CAPTURE_SCREEN", "", "shot").allowed)
    }

    @Test fun declaredTierCanOnlyRaiseRequirement() {
        val d = ApprovalTierGate.decide(ControlTier.BASIC, "TAP_AND_TYPE", "EXTENDED", "tap")
        assertEquals(ControlTier.EXTENDED, d.requiredTier)
        assertFalse(d.allowed)
    }

    @Test fun normalRefusesControl() {
        assertFalse(ApprovalTierGate.decide(ControlTier.NORMAL, "OPEN_APP", "", "open").allowed)
    }

    @Test fun voiceRoutesOnlyExplicitPhrases() {
        assertNull(VoiceOrderRouter.route("إزيك يا موسى عامل إيه"))
        val o = VoiceOrderRouter.route("قول لمشرف افحص القناة")
        assertEquals("instinct", o?.target)
        assertTrue(o!!.text.contains("افحص"))
    }

    @Test fun voiceCouncilAndSensitiveFlag() {
        val o = VoiceOrderRouter.route("ابعت للمجلس احذف الملف القديم")
        assertTrue(o!!.council)
        assertTrue(o.sensitive)
    }
}
