package com.musa.ai

import com.musa.ai.control.OcrBenchSessionReport
import com.musa.ai.control.OcrFrameResult
import com.musa.ai.control.OcrRepeatedSummary
import com.musa.ai.control.OcrScript
import com.musa.ai.metrics.RunContext
import com.musa.ai.metrics.formatTimestampUtc
import com.musa.ai.probe.CancelEvent
import com.musa.ai.probe.CancelEventKind
import com.musa.ai.probe.CapHitEvent
import com.musa.ai.probe.TOTAL_CAP_FINISH_REASON
import com.musa.ai.probe.ThinkingProbeResult
import com.musa.ai.probe.thinkingIndicatorText
import com.musa.ai.probe.thinkingProbeRepeatSummary
import com.musa.ai.probe.verifyCancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-045 — device-proof unit tests (JUnit, no Android, no network,
 * no device).
 *
 * Covers only pure, JVM-testable logic: the thinking-indicator
 * text table (including the Thinking-OFF case), the cancel-proof
 * verifier (every failure mode), the cap-hit event format, the
 * thinking-probe repeat summary (the aggregate line never hides a
 * THOUGHT_ZERO or an ERROR), the OCR repeated-run medians (median
 * elapsed + median peak PSS, synthetic/real kept separate, CER
 * never computed for real frames), and the run-context header.
 * Everything that needs the engine, the phone, or a network is NOT
 * here — it is in the device plans in
 * council/round6/C-045_DEVICE_PROOFS_THINKING_OCR.md, which run
 * when the phone channel returns.
 */
class C045DeviceProofsTest {

    // ---- Thinking indicator (ThinkingIndicator) ----

    @Test
    fun indicatorHiddenWhenNotStreaming() {
        assertNull(thinkingIndicatorText(isStreaming = false, isThinking = true, thinkingOn = true))
        assertNull(thinkingIndicatorText(isStreaming = false, isThinking = false, thinkingOn = false))
    }

    @Test
    fun indicatorShowsThinkingDuringThinkingPhase() {
        assertEquals("بيفكّر…", thinkingIndicatorText(isStreaming = true, isThinking = true, thinkingOn = true))
    }

    @Test
    fun indicatorSwitchesToWritingWhenVisibleContentArrives() {
        // First visible chunk: the engine clears isThinking, the
        // indicator switches to the writing text.
        assertEquals("موسى بيكتب…", thinkingIndicatorText(isStreaming = true, isThinking = false, thinkingOn = true))
    }

    @Test
    fun indicatorNeverShowsThinkingWhenThinkingIsOff() {
        // The OFF case (C-043 guard): even a stale isThinking=true
        // must never produce "بيفكّر…" when thinkingOn is false.
        assertEquals("موسى بيكتب…", thinkingIndicatorText(isStreaming = true, isThinking = true, thinkingOn = false))
        assertEquals("موسى بيكتب…", thinkingIndicatorText(isStreaming = true, isThinking = false, thinkingOn = false))
    }

    // ---- Cancel proof (CancelProof) ----

    private fun cleanCancelEvents(): List<CancelEvent> = listOf(
        CancelEvent(CancelEventKind.GENERATION_STARTED, "run-1", 1000),
        CancelEvent(CancelEventKind.CHUNK_ARRIVED, "run-1", 2000),
        CancelEvent(CancelEventKind.CHUNK_ARRIVED, "run-1", 3000),
        CancelEvent(CancelEventKind.CANCEL_REQUESTED, "run-1", 4000),
        CancelEvent(CancelEventKind.NEXT_MESSAGE_STARTED, "run-2", 5000, "clean")
    )

    @Test
    fun cancelProofPassesWhenStreamStopsAndNextStartsClean() {
        val verdict = verifyCancel(cleanCancelEvents(), "run-1")
        assertTrue(verdict.toLine(), verdict.passed)
        assertTrue(verdict.failures.isEmpty())
    }

    @Test
    fun cancelProofFailsOnChunkAfterCancel() {
        val events = cleanCancelEvents() + CancelEvent(CancelEventKind.CHUNK_ARRIVED, "run-1", 4500)
        val verdict = verifyCancel(events, "run-1")
        assertFalse(verdict.passed)
        assertTrue(verdict.failures.any { it.contains("after the cancel") })
    }

    @Test
    fun cancelProofFailsOnPartialPersistedAsFinal() {
        val events = cleanCancelEvents() + CancelEvent(CancelEventKind.PERSISTED_AS_FINAL, "run-1", 6000)
        val verdict = verifyCancel(events, "run-1")
        assertFalse(verdict.passed)
        assertTrue(verdict.failures.any { it.contains("persisted as a final") })
    }

    @Test
    fun cancelProofFailsOnReplyInLeftConversation() {
        val events = cleanCancelEvents() +
            CancelEvent(CancelEventKind.REPLY_IN_LEFT_CONVERSATION, "run-1", 9000)
        val verdict = verifyCancel(events, "run-1")
        assertFalse(verdict.passed)
        assertTrue(verdict.failures.any { it.contains("left") })
    }

    @Test
    fun cancelProofFailsWhenNextMessageReusesCancelledCell() {
        val events = listOf(
            CancelEvent(CancelEventKind.GENERATION_STARTED, "run-1", 1000),
            CancelEvent(CancelEventKind.CANCEL_REQUESTED, "run-1", 4000),
            CancelEvent(CancelEventKind.NEXT_MESSAGE_STARTED, "run-2", 5000, "reused-cancelled-cell")
        )
        val verdict = verifyCancel(events, "run-1")
        assertFalse(verdict.passed)
        assertTrue(verdict.failures.any { it.contains("continued the cancelled") })
    }

    @Test
    fun cancelProofFailsWithoutEvidence() {
        val verdict = verifyCancel(emptyList(), "run-1")
        assertFalse(verdict.passed)
        assertTrue(verdict.failures.any { it.contains("no GENERATION_STARTED") })
        assertTrue(verdict.failures.any { it.contains("never cancelled") })
        assertTrue(verdict.failures.any { it.contains("no next message") })
    }

    // ---- Cap-hit event (CapHitLog) ----

    @Test
    fun capHitEventCarriesRunIdElapsedAndState() {
        val event = CapHitEvent(
            runId = "trace-123", modelId = "qwen3-1.7b",
            elapsedMs = 600_001, state = "answering",
            thinkingOn = true, timestampMs = 0L
        )
        val line = event.toLine()
        assertTrue(line.contains("runId=trace-123"))
        assertTrue(line.contains("model=qwen3-1.7b"))
        assertTrue(line.contains("elapsedMs=600001"))
        assertTrue(line.contains("capMs=600000"))
        assertTrue(line.contains("state=answering"))
        assertTrue(line.contains("thinkingOn=true"))
        assertTrue(line.contains("finishReason=$TOTAL_CAP_FINISH_REASON"))
        assertEquals("TOTAL_CAP_HIT", TOTAL_CAP_FINISH_REASON)
    }

    @Test
    fun capHitEventIsNeverANormalFinish() {
        val event = CapHitEvent(
            runId = "trace-123", modelId = "qwen3-1.7b",
            elapsedMs = 600_001, state = "thinking",
            thinkingOn = false, timestampMs = 0L
        )
        // "COMPLETED" must not appear anywhere in the line: a
        // cap-hit is a hard failure, never a normal finish.
        assertFalse(event.toLine().contains("COMPLETED"))
    }

    // ---- Thinking-probe repeat summary (ThinkingProbe) ----

    private fun probeResult(runId: String, verdict: String, thoughtChars: Int = 0): ThinkingProbeResult =
        ThinkingProbeResult(
            runId = runId, modelId = "qwen3-1.7b", backend = "GPU",
            channelKeys = if (thoughtChars > 0) setOf("thought") else emptySet(),
            thoughtChars = thoughtChars, contentChars = 42, messages = 3,
            elapsedMs = 5_000, doneFired = true, error = if (verdict == "ERROR") "EngineError" else null,
            answerMentionsShortest = true, verdict = verdict
        )

    private val testContext = RunContext(
        device = "Test Device", appVersion = "2.2.0", timestampMs = 0L
    )

    @Test
    fun repeatSummaryNeverHidesZeroOrErrorBehindPass() {
        val results = listOf(
            probeResult("s-run1", "PASS", thoughtChars = 120),
            probeResult("s-run2", "THOUGHT_ZERO"),
            probeResult("s-run3", "ERROR")
        )
        val summary = thinkingProbeRepeatSummary(results, testContext)
        // Aggregate is PASS (one run passed) — but the zero and the
        // error stay on the aggregate line, with their counts.
        assertTrue(summary.contains("aggregate=PASS"))
        assertTrue(summary.contains("verdicts=[PASS, THOUGHT_ZERO, ERROR]"))
        assertTrue(summary.contains("pass=1"))
        assertTrue(summary.contains("thought_zero=1"))
        assertTrue(summary.contains("error=1"))
        assertTrue(summary.contains("run 1: [thinking-probe] runId=s-run1"))
        assertTrue(summary.contains("run 2: [thinking-probe] runId=s-run2"))
        assertTrue(summary.contains("run 3: [thinking-probe] runId=s-run3"))
    }

    @Test
    fun repeatSummaryCarriesDeviceAndTimestamp() {
        val summary = thinkingProbeRepeatSummary(
            listOf(probeResult("s-run1", "THOUGHT_ZERO")), testContext
        )
        assertTrue(summary.contains("aggregate=THOUGHT_ZERO"))
        assertTrue(summary.contains("device=Test Device"))
        assertTrue(summary.contains("appVersion=2.2.0"))
        assertTrue(summary.contains("timestampUtc=1970-01-01T00:00:00Z"))
    }

    @Test
    fun repeatSummaryOfEmptyListIsError() {
        val summary = thinkingProbeRepeatSummary(emptyList(), testContext)
        assertTrue(summary.contains("aggregate=ERROR"))
        assertTrue(summary.contains("runs=0"))
    }

    // ---- OCR repeated-run medians (OcrRepeatedSummary) ----

    private fun ocrResult(
        frameId: String, elapsedMs: Long, peakTotal: Int, peakNative: Int,
        cer: Double?, wordAccuracy: Double
    ): OcrFrameResult = OcrFrameResult(
        frameId = frameId, script = OcrScript.ARABIC, elapsedMs = elapsedMs,
        chars = 100, available = true, error = null,
        expectedFound = mapOf("الإعدادات" to true),
        peakTotalPssKb = peakTotal, peakNativePssKb = peakNative,
        charErrorRate = cer, wordAccuracy = wordAccuracy
    )

    @Test
    fun ocrMediansOverThreeRuns() {
        val results = listOf(
            ocrResult("synth-ar", 900, 120_000, 60_000, 0.02, 1.0),
            ocrResult("synth-ar", 1_100, 130_000, 70_000, 0.04, 1.0),
            ocrResult("synth-ar", 1_000, 125_000, 65_000, 0.03, 0.66)
        )
        val medians = OcrRepeatedSummary.frameMedians(results)
        assertEquals(1, medians.size)
        val m = medians[0]
        assertEquals(1_000L, m.medianElapsedMs)
        assertEquals(125_000, m.medianPeakTotalPssKb)
        assertEquals(65_000, m.medianPeakNativePssKb)
        assertEquals(0.03, m.medianCer!!, 1e-9)
        assertEquals((1.0 + 1.0 + 0.66) / 3.0, m.meanWordAccuracy, 1e-9)
        assertEquals(3, m.n)
    }

    @Test
    fun ocrRealFramesHaveNoCer() {
        // Real screenshots: CER is null on every run — the median
        // stays null and prints as "-", never invented.
        val results = listOf(
            ocrResult("settings-ar", 1_200, 120_000, 60_000, null, 1.0),
            ocrResult("settings-ar", 1_300, 125_000, 65_000, null, 0.5),
            ocrResult("settings-ar", 1_100, 118_000, 58_000, null, 1.0)
        )
        val medians = OcrRepeatedSummary.frameMedians(results)
        assertNull(medians[0].medianCer)
        assertTrue(medians[0].toLine().contains("medianCer=-"))
        assertEquals(1_200L, medians[0].medianElapsedMs)
    }

    @Test
    fun ocrSessionReportKeepsSyntheticAndRealSeparate() {
        val synthetic = listOf(ocrResult("synth-ar", 1_000, 120_000, 60_000, 0.02, 1.0))
        val real = listOf(ocrResult("settings-ar", 1_200, 120_000, 60_000, null, 1.0))
        val report = OcrBenchSessionReport(
            runContext = testContext, engineUsed = "tesseract-ara+eng",
            apkBytes = 12_345_678, trainedDataBytes = 5_545_144,
            syntheticResults = synthetic, realResults = real
        )
        val text = report.toText()
        assertTrue(text.contains("device=Test Device"))
        assertTrue(text.contains("SYNTHETIC"))
        assertTrue(text.contains("REAL"))
        assertTrue(text.contains("medianCer=0.020"))
        assertTrue(text.contains("medianCer=-"))
        // The synthetic warning and the real no-CER rule are printed.
        assertTrue(text.contains("BEST CASE ONLY"))
        assertTrue(text.contains("never invented"))
    }

    @Test
    fun ocrSessionReportMarksUnrunSetAsNotRun() {
        val report = OcrBenchSessionReport(
            runContext = testContext, engineUsed = "tesseract-ara+eng",
            apkBytes = 12_345_678, trainedDataBytes = 5_545_144,
            syntheticResults = listOf(ocrResult("synth-ar", 1_000, 120_000, 60_000, 0.02, 1.0)),
            realResults = emptyList()
        )
        val text = report.toText()
        assertTrue(text.contains("REAL: none — not run in this session"))
        assertFalse(text.contains("settings-ar"))
    }

    // ---- Run context (RunContext) ----

    @Test
    fun timestampFormatsAsUtcIso() {
        assertEquals("1970-01-01T00:00:00Z", formatTimestampUtc(0L))
        assertEquals("2026-12-06T00:00:00Z", formatTimestampUtc(1_796_515_200_000L))
    }

    @Test
    fun runContextHeaderLine() {
        assertEquals(
            "device=Test Device appVersion=2.2.0 timestampUtc=1970-01-01T00:00:00Z timestampMs=0",
            testContext.toHeaderLine()
        )
    }
}
