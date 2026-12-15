package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini H009-H025 live batch cores. */
class GeminiLiveTest {
    @Test fun sseParseAndHeartbeat() {
        val e = RemoteProtocol.parseSse("id: 7\nevent: results.done\ndata: {\"ok\":true}")
        assertEquals(7L, e!!.seq); assertEquals("results", e.channel)
        assertNull(RemoteProtocol.parseSse(": heartbeat"))
        assertEquals("events", RemoteProtocol.parseSse("event: bogus.x\ndata: hi")!!.channel)
    }
    @Test fun backoffAndApproval() {
        assertTrue(RemoteProtocol.backoffMs(0) in 1000..1500)
        assertTrue(RemoteProtocol.backoffMs(10) <= 30_500)
        assertFalse(RemoteProtocol.needsApproval("status"))
        assertTrue(RemoteProtocol.needsApproval("runTask"))
    }
    @Test fun offlineQueueDedupeCap() {
        val q = OfflineQueue(cap = 2)
        assertTrue(q.enqueue(OfflineQueue.Item("a", "x", "")))
        assertFalse(q.enqueue(OfflineQueue.Item("a", "x", "")))
        q.enqueue(OfflineQueue.Item("b", "x", "")); q.enqueue(OfflineQueue.Item("c", "x", ""))
        assertEquals(listOf("b", "c"), q.drain().map { it.key })
    }
    @Test fun webBridgeAllowlist() {
        assertTrue(WebBridge.originAllowed("https://musa.example", setOf("musa.example")))
        assertFalse(WebBridge.originAllowed("https://evil.example", setOf("musa.example")))
        assertFalse(WebBridge.originAllowed("http://musa.example", setOf("musa.example")))
        assertTrue(WebBridge.originAllowed("http://127.0.0.1:8080", emptySet()))
        assertEquals("ready", WebBridge.parseMessage("{\"type\":\"ready\"}"))
        assertNull(WebBridge.parseMessage("{\"type\":\"eval\"}"))
    }
    @Test fun capsuleAndChannels() {
        assertEquals("موسى يعمل…", CapsuleCore.label(CompanionMood.WORKING))
        assertFalse(CapsuleCore.update(FloatingCapsule(true), CompanionMood.IDLE).visible)
        assertNull(ChannelSender.gate("whatsapp", "سلام", approved = true))
        assertTrue(ChannelSender.gate("whatsapp", "سلام", approved = false) != null)
        assertTrue(ChannelSender.gate("whatsapp", "otp 123", approved = true) != null)
        assertNull(ChannelSender.intent("in-app", "سلام"))
    }
    @Test fun pipAndShizuku() {
        assertEquals(16.0 / 9.0, PipCore.aspect(16, 9).ratio, 0.01)
        assertTrue(PipCore.aspect(100, 1).ratio <= 2.39)
        assertTrue(PipCore.supported(31, true)); assertFalse(PipCore.supported(25, true))
        // Allowlist aligned to the 4 read-only diag checks (gap closure).
        assertTrue(ShizukuCore.allowed("meminfo")); assertFalse(ShizukuCore.allowed("shell"))
    }
}
