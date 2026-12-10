package com.musa.ai

import com.musa.ai.debate.ThinkingChannelBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-030 — Thinking-channel activation unit tests (JUnit, no Android).
 *
 * Covers only the pure policy in [ThinkingChannelBudget]: which channel
 * list a generation gets for its thinking flag, and the context-fit
 * arithmetic. Nothing here touches LiteRT-LM, Message, or SystemClock,
 * so it runs on the JVM.
 *
 * On-device proof (NOT run here — the parent runs it on the device):
 * the physics 1000+ word prompt with Thinking ON must complete WITH
 * an answer, thinking time <= 25s wall-clock, the 2048-char emergency
 * brake (THINKING_CHAR_CAP, ThinkParser.kt) must never trip, and no
 * <think> text may appear in the UI. That proof is the gate for ever
 * removing the emergency brake; it is not part of this unit test.
 */
class ThinkingChannelActivationTest {

    @Test
    fun channelsForThinkingEnabledReturnsThoughtChannel() {
        // channelsForThinking returns List<Channel> (litertlm-android
        // 0.19.1 ConversationConfig.channels), NOT List<String>: the old
        // assertion compared listOf("thought") against a list holding one
        // Channel object, which can never be equal.
        val channels = ThinkingChannelBudget.channelsForThinking(true)
        assertEquals(1, channels.size)
        assertEquals("thought", channels[0].channelName)
        assertEquals("<think>", channels[0].start)
        assertEquals("</think>", channels[0].end)
    }

    @Test
    fun channelsForThinkingDisabledReturnsEmptyList() {
        assertTrue(ThinkingChannelBudget.channelsForThinking(false).isEmpty())
    }

    @Test
    fun silenceTimeoutIs25Seconds() {
        // C-034: the independent silence timer (watchdog in
        // LlmEngine.generateStreaming) is 25s — the same value as the
        // per-chunk wall-clock cap, but a different mechanism.
        assertEquals(25_000L, ThinkingChannelBudget.SILENCE_TIMEOUT_MS)
        assertEquals(
            ThinkingChannelBudget.DEFAULT_WALL_CLOCK_CAP_MS,
            ThinkingChannelBudget.SILENCE_TIMEOUT_MS
        )
    }

    @Test
    fun formatThinkingLineMeasuredOnlyNoRetry() {
        val line = ThinkingChannelBudget.formatThinkingLine(
            thinkingMs = 3200L, thoughtChars = 120, retried = false
        )
        assertTrue(line.contains("3.2 ث"))
        assertTrue(line.contains("thought = 120 حرفاً"))
        assertTrue(line.contains("بلا إعادة محاولة"))
        // No raw thought text can appear: the formatter only ever sees counts.
        assertFalse(line.contains("<think>"))
    }

    @Test
    fun formatThinkingLineRetriedAndZeroThought() {
        val line = ThinkingChannelBudget.formatThinkingLine(
            thinkingMs = 25_000L, thoughtChars = 0, retried = true
        )
        assertTrue(line.contains("thought = 0 حرف"))
        assertTrue(line.contains("لم يبثّ النموذج تفكيراً في قناة thought"))
        assertTrue(line.contains("أُعيدت المحاولة مرة واحدة بلا تفكير"))
    }

    @Test
    fun formatThinkingLineNullThinkingMs() {
        val line = ThinkingChannelBudget.formatThinkingLine(
            thinkingMs = null, thoughtChars = 45, retried = false
        )
        assertTrue(line.contains("زمن التفكير غير مسجّل"))
        assertTrue(line.contains("thought = 45 حرفاً"))
    }

    @Test
    fun fitsInContextBoundary() {
        // 1000 + 500 + 2048 = 3548 <= 4096: fits.
        assertTrue(ThinkingChannelBudget.fitsInContext(1000, 500, 2048))
        // Exactly at the 4096 context cap: still fits.
        assertTrue(ThinkingChannelBudget.fitsInContext(1548, 500, 2048))
        // One token over the 4096 cap: does not fit.
        assertFalse(ThinkingChannelBudget.fitsInContext(1549, 500, 2048))
        // 3000 + 500 + 2048 = 5548 > 4096: does not fit.
        assertFalse(ThinkingChannelBudget.fitsInContext(3000, 500, 2048))
    }
}
