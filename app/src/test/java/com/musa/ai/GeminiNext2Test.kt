package com.musa.ai
import android.media.AudioDeviceInfo
import org.junit.Assert.*
import org.junit.Test
class GeminiNext2Test {
    @Test fun secretKeysCoverProviders() {
        assertTrue(SecureKeyStore.SECRET_KEYS.containsAll(
            listOf("gemini_key", "hf_token", "openrouter_key", "groq_key")))
        assertEquals(listOf("openrouter_key" to "openrouter_key_enc", "groq_key" to "groq_key_enc"),
            SecureKeyStore.migrationPlan(setOf("openrouter_key", "groq_key", "other")))
    }
    @Test fun mcpArgs() {
        assertEquals("/sdcard", McpArgs.parse("""{"path":"/sdcard"}""").getOrThrow().getString("path"))
        assertEquals(0, McpArgs.parse("  ").getOrThrow().length())
        assertTrue(McpArgs.parse("[1,2]").isFailure)
        assertTrue(McpArgs.parse("{bad").isFailure)
    }
    @Test fun mcpApproval() {
        assertFalse(McpArgs.needsApproval("list_directory"))
        assertTrue(McpArgs.needsApproval("write_file"))
    }
    @Test fun voicePick() {
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            VoiceAudioRouter.pickType(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_SCO)))
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            VoiceAudioRouter.pickType(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertNull(VoiceAudioRouter.pickType(emptyList()))
    }
    @Test fun downloadLabelAndFraction() {
        assertEquals("5.0 / 10.0 MB", DownloadFlow.label(5_000_000, 10_000_000))
        assertEquals(0.5f, DownloadEvent.Progress(5, 10).fraction, 0.001f)
        assertEquals(0f, DownloadEvent.Progress(5, 0).fraction, 0.001f)
    }
}
