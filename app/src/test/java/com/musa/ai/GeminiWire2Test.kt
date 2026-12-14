package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class GeminiWire2Test {
    @Test fun downloadEvents() {
        assertEquals(1f, DownloadEvent.Progress(20, 10).fraction, 0.001f)
        assertEquals("0.0 MB", DownloadFlow.label(0, 0))
    }
    @Test fun voicePickNull() { assertNull(VoiceAudioRouter.pickType(listOf(999))) }
}
