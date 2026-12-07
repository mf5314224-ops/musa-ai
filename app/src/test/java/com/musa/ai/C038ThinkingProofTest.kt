package com.musa.ai

import com.musa.ai.cloud.GeminiCloudModelClient
import com.musa.ai.debate.ThinkingChannelBudget
import com.musa.ai.metrics.CloudLatencyLog
import com.musa.ai.probe.aggregateProbeVerdicts
import com.musa.ai.probe.thinkingProbeVerdict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * C-038 — Thinking-proof unit tests (JUnit, no Android, no network,
 * no device).
 *
 * Covers only pure, JVM-testable logic: the true-silence / total-cap
 * arithmetic, the 35s Gemini read timeout constant, the explicit
 * PLACEHOLDER exclusion, the cloud latency log, the probe verdict
 * table (+ repeat aggregate), and cloud-client cancellation
 * propagation. Everything that needs the engine, the phone, or a
 * network is NOT here — it is in the device plan in
 * council/round5/C-038_THINKING_PROOF.md, which the parent runs
 * when the phone channel returns.
 */
class C038ThinkingProofTest {

    // ---- True-silence + total cap (ThinkingChannelBudget) ----

    @Test
    fun totalCapIsTenMinutes() {
        assertEquals(600_000L, ThinkingChannelBudget.TOTAL_GENERATION_CAP_MS)
    }

    @Test
    fun silenceExceededBoundary() {
        // Exactly 25s since the last chunk: NOT silence yet (strict "more than").
        assertFalse(ThinkingChannelBudget.silenceExceeded(0L, 25_000L))
        // One ms past 25s with no chunk: silence.
        assertTrue(ThinkingChannelBudget.silenceExceeded(0L, 25_001L))
        // A chunk 5s ago resets the clock: not silence.
        assertFalse(ThinkingChannelBudget.silenceExceeded(20_000L, 25_000L))
        // A thought chunk 1s ago is activity too — the reset does
        // not care which channel the chunk came from.
        assertFalse(ThinkingChannelBudget.silenceExceeded(24_999L, 25_000L))
    }

    @Test
    fun totalCapExceededBoundary() {
        assertFalse(ThinkingChannelBudget.totalCapExceeded(0L, 600_000L))
        assertTrue(ThinkingChannelBudget.totalCapExceeded(0L, 600_001L))
        // A 426s generation (the longest anomalous turn observed on
        // device) is still under the cap.
        assertFalse(ThinkingChannelBudget.totalCapExceeded(0L, 426_000L))
    }

    // ---- Gemini read timeout: 35s (Gemini Round 4 verdict) ----

    @Test
    fun geminiReadTimeoutIs35Seconds() {
        assertEquals(35_000, GeminiCloudClient.READ_TIMEOUT_MS)
    }

    // ---- PLACEHOLDER exclusion (ModelCatalog) ----

    @Test
    fun placeholderIdsAreExactlySeven() {
        assertEquals(
            setOf(
                "chatgpt-openai",
                "qwen-api-alibaba",
                "kimi-moonshot",
                "claude-anthropic",
                "glm-zhipu",
                "copilot-microsoft",
                "deepseek"
            ),
            ModelCatalog.PLACEHOLDER_IDS
        )
    }

    @Test
    fun placeholderIdsNeverOfferableInPicker() {
        for (id in ModelCatalog.PLACEHOLDER_IDS) {
            assertFalse("PLACEHOLDER $id must never be offerable", ModelCatalog.isOfferableInPicker(id))
        }
    }

    @Test
    fun realModelsStillOfferableInPicker() {
        assertTrue(ModelCatalog.isOfferableInPicker("qwen3-1.7b"))
        assertTrue(ModelCatalog.isOfferableInPicker("qwen3-0.6b-nothink"))
        assertTrue(ModelCatalog.isOfferableInPicker("gemma4-e2b"))
        // Cloud ids are not placeholders either (the cloud registry
        // is the separate allow-list; this only proves the deny-list
        // does not swallow them).
        assertTrue(ModelCatalog.isOfferableInPicker("gemini-3.5-flash-lite"))
    }

    // ---- Cloud latency log (multi-request wait measurement) ----

    @Test
    fun cloudLatencyMedianOverThreeCalls() {
        CloudLatencyLog.clear()
        try {
            assertNull(CloudLatencyLog.medianMs())
            CloudLatencyLog.record("gemini-3.5-flash-lite", 1717L, 1)
            CloudLatencyLog.record("gemini-3.5-flash-lite", 2500L, 1)
            CloudLatencyLog.record("gemini-2.5-flash", 900L, 2)
            assertEquals(3, CloudLatencyLog.snapshot().size)
            // Sorted waits: 900, 1717, 2500 → median 1717.
            assertEquals(1717L, CloudLatencyLog.medianMs())
        } finally {
            CloudLatencyLog.clear()
        }
    }

    @Test
    fun cloudLatencyLogCapsAtTwentyEntries() {
        CloudLatencyLog.clear()
        try {
            for (i in 1..25) CloudLatencyLog.record("gemini-3.5-flash-lite", i.toLong(), 1)
            val snapshot = CloudLatencyLog.snapshot()
            assertEquals(20, snapshot.size)
            // The oldest 5 are dropped; the first kept entry is #6.
            assertEquals(6L, snapshot.first().elapsedMs)
            assertEquals(25L, snapshot.last().elapsedMs)
        } finally {
            CloudLatencyLog.clear()
        }
    }

    // ---- Probe verdict table (pure) ----

    @Test
    fun probeVerdictPassNeedsThoughtChannelAndChars() {
        assertEquals(
            "PASS",
            thinkingProbeVerdict(setOf("thought"), 120, 45, null)
        )
        // Channel present but zero thought: not a pass.
        assertEquals(
            "THOUGHT_ZERO",
            thinkingProbeVerdict(setOf("thought"), 0, 45, null)
        )
        // Thought chars without the channel key: not a pass either.
        assertEquals(
            "THOUGHT_ZERO",
            thinkingProbeVerdict(emptySet(), 0, 45, null)
        )
    }

    @Test
    fun probeVerdictThoughtZeroIsDocumentedNotHidden() {
        assertEquals(
            "THOUGHT_ZERO",
            thinkingProbeVerdict(emptySet(), 0, 0, null)
        )
    }

    @Test
    fun probeVerdictNoContentOnlyWhenThoughtArrivedWithoutContent() {
        // Reachable only through the pure function (the real probe
        // counts thought from the same channel it checks): thought
        // arrived, no visible content.
        assertEquals(
            "NO_CONTENT",
            thinkingProbeVerdict(setOf("other"), 10, 0, null)
        )
    }

    @Test
    fun probeVerdictErrorWinsOverAnyChannelReading() {
        assertEquals(
            "ERROR",
            thinkingProbeVerdict(setOf("thought"), 120, 45, "IllegalStateException: model file missing")
        )
    }

    @Test
    fun aggregateProbeVerdicts() {
        // One PASS in three proves the channel emits.
        assertEquals("PASS", aggregateProbeVerdicts(listOf("THOUGHT_ZERO", "PASS", "THOUGHT_ZERO")))
        // All three zero: the persistent, documented case.
        assertEquals("THOUGHT_ZERO", aggregateProbeVerdicts(listOf("THOUGHT_ZERO", "THOUGHT_ZERO", "THOUGHT_ZERO")))
        // An error with no pass is an error, not a zero.
        assertEquals("ERROR", aggregateProbeVerdicts(listOf("ERROR", "THOUGHT_ZERO")))
        // Anything else is reported as MIXED, never rounded up.
        assertEquals("MIXED", aggregateProbeVerdicts(listOf("NO_CONTENT", "THOUGHT_ZERO")))
        assertEquals("ERROR", aggregateProbeVerdicts(emptyList()))
    }

    // ---- Cloud cancellation (C-033 follow-up: leaving the chat) ----

    @Test
    fun cloudClientRethrowsCancellationWithoutRetry() {
        val client = GeminiCloudModelClient(generateFn = { _, _, _, _ ->
            throw CancellationException("cancelled by test")
        })
        runBlocking {
            try {
                client.generate("key", "gemini-3.5-flash-lite", "hi", emptyList())
                fail("CancellationException must propagate, not become a Failure outcome")
            } catch (e: CancellationException) {
                // Expected: cancellation is never swallowed or classified.
            }
        }
    }

    @Test
    fun cloudClientCallCancelledMidFlightPropagates() {
        val client = GeminiCloudModelClient(generateFn = { _, _, _, _ ->
            delay(60_000)
            Result.success("too late")
        })
        runBlocking {
            val job = launch {
                client.generate("key", "gemini-3.5-flash-lite", "hi", emptyList())
            }
            delay(100)
            job.cancel()
            job.join()
            assertTrue("a cancelled cloud call must end cancelled, not completed", job.isCancelled)
        }
    }
}
