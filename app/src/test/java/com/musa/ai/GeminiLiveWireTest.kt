package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GeminiLive wiring helpers in MikaDshUi (pure JVM, no Android stubs). */
class GeminiLiveWireTest {
    @Test fun hostBaseUrlNormalization() {
        assertEquals("", GeminiLiveWire.hostBaseUrl("  "))
        assertEquals("https://host.example", GeminiLiveWire.hostBaseUrl("host.example"))
        assertEquals("https://host.example:8443", GeminiLiveWire.hostBaseUrl("host.example:8443/"))
        assertEquals("http://127.0.0.1:8080", GeminiLiveWire.hostBaseUrl("http://127.0.0.1:8080"))
    }

    @Test fun hostGateRules() {
        // Read-only status: no approval, no order needed.
        assertNull(GeminiLiveWire.hostGate("host.example", "", approved = false, mutating = false))
        // Blank / cleartext non-loopback refused.
        assertTrue(GeminiLiveWire.hostGate("", "x", approved = true, mutating = true) != null)
        assertTrue(GeminiLiveWire.hostGate("http://host.example", "x", approved = true, mutating = true) != null)
        // Mutating needs order + session approval, takeover always human.
        assertTrue(GeminiLiveWire.hostGate("host.example", "", approved = true, mutating = true) != null)
        assertTrue(GeminiLiveWire.hostGate("host.example", "شغل المهمة", approved = false, mutating = true) != null)
        assertTrue(GeminiLiveWire.hostGate("host.example", "otp 123", approved = true, mutating = true) != null)
        assertNull(GeminiLiveWire.hostGate("host.example", "شغل المهمة", approved = true, mutating = true))
        // Loopback dev host allowed over http.
        assertNull(GeminiLiveWire.hostGate("http://127.0.0.1:8080", "x", approved = true, mutating = true))
    }

    @Test fun eventLabelRedactsSecrets() {
        val e = RemoteProtocol.Event(3, "results", "results.done", "token=abc123 ok")
        val label = GeminiLiveWire.eventLabel(e)
        assertTrue(label.startsWith("#3 results/results.done:"))
        assertFalse(label.contains("abc123"))
    }

    @Test fun approvalSplitMatchesProtocol() {
        assertFalse(RemoteProtocol.needsApproval(GeminiLiveWire.STATUS_COMMAND))
        assertTrue(RemoteProtocol.needsApproval(GeminiLiveWire.TASK_COMMAND))
    }

    @Test fun pipFallbackIsHonest() {
        assertTrue(GeminiLiveWire.pipFallbackLabel().contains("الكبسولة"))
    }
}
