package com.musa.ai

// Gemini Batch4b block 3. Adapted: no SecurityGuard/ArabicTextUtils in
// repo -> GeminiSecurity.redact + ArabicNormalizer (Batch3 RAG engine).
// Hot-path p95<5ms assert kept as Gemini wrote it; CI is the gate.

import com.musa.ai.core.telemetry.AppBenchmarkMetrics
import com.musa.ai.core.telemetry.FairBenchmarkLogger
import com.musa.ai.core.telemetry.FairBenchmarkReportBuilder
import com.musa.ai.core.telemetry.NanoClock
import com.musa.ai.data.files.ArabicNormalizer
import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.runtime.WebBridgeMessageType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusaSpeedBenchmarkTest {

    @Test
    fun benchmark_hotPathsStaySub5msAtP95() {
        val codec = SignedWebMessageCodec()
        val payload = JSONObject().put("host", "pc").put("seq", 42)

        // تسخين JIT قبل القياس
        repeat(50) {
            ArabicNormalizer.normalizeForMatch("إعدادات الشاشة الرئيسية لموسى AI")
            com.musa.ai.GeminiSecurity.redact("افتح تطبيق الإعدادات واضغط الشبكة")
            val signed = codec.signOutbound(WebBridgeMessageType.STATE_SYNC, payload)
            codec.verifyInbound(signed)
        }

        val samplesMs = ArrayList<Double>(500)
        for (i in 0 until 500) {
            val t0 = System.nanoTime()
            ArabicNormalizer.normalizeForMatch("إعدادات الشاشة الرئيسية رقم $i")
            com.musa.ai.GeminiSecurity.redact("افتح الإعدادات")
            val signed = codec.signOutbound(WebBridgeMessageType.PING, JSONObject().put("i", i))
            assertTrue(codec.verifyInbound(signed).isSuccess)
            samplesMs.add((System.nanoTime() - t0) / 1_000_000.0)
        }

        val stats = FairBenchmarkLogger.computePercentiles(samplesMs)!!
        println("[BENCHMARK] Musa hot-path: p50=${stats.p50Ms}ms, p90=${stats.p90Ms}ms, p95=${stats.p95Ms}ms")
        assertTrue("يجب أن يبقى p95 أقل من 5.0ms، الفعلي: ${stats.p95Ms}ms", stats.p95Ms < 5.0)
    }

    @Test
    fun percentiles_computeExactNearestRankAndIgnoreInvalidValues() {
        assertNull(FairBenchmarkLogger.computePercentiles(emptyList()))
        assertNull(FairBenchmarkLogger.computePercentiles(listOf(-5.0, Double.NaN, Double.POSITIVE_INFINITY)))

        val stats = FairBenchmarkLogger.computePercentiles(
            listOf(100.0, 200.0, 150.0, 120.0, 180.0, 110.0, 190.0, 130.0, 170.0, 140.0)
        )!!
        assertEquals(10, stats.count)
        assertEquals(100.0, stats.minMs, 0.001)
        assertEquals(140.0, stats.p50Ms, 0.001)
        assertEquals(190.0, stats.p90Ms, 0.001)
        assertEquals(200.0, stats.p95Ms, 0.001)
        assertEquals(200.0, stats.maxMs, 0.001)
        assertEquals(149.0, stats.meanMs, 0.001)
    }

    @Test
    fun telemetryLogger_measuresColdStartTtfrAndFiveToolsAndRedactsSecrets() {
        var fakeNowNs = 1_000_000_000L
        val emitted = mutableListOf<Pair<String, String>>()
        val logger = FairBenchmarkLogger(
            enabled = true,
            clock = NanoClock { fakeNowNs },
            sink = { tag, line -> emitted.add(tag to line) }
        )

        logger.recordColdStartReady(312.4)

        // قياس زمن أول رد (TTFR) بدقة 42.5ms
        logger.markPromptDispatched("task-1")
        fakeNowNs += 42_500_000L
        val ttfr = logger.markFirstResponseRendered("task-1", source = "Bearer secret_token_1234567890")
        assertNotNull(ttfr)
        assertEquals(42.5, ttfr!!, 0.01)

        // قياس 5 أدوات متتالية
        val toolDurations = listOf(
            "read_screen" to 3_000_000L,
            "open_app" to 31_000_000L,
            "tap_element" to 14_000_000L,
            "input_text" to 18_000_000L,
            "navigate_system" to 9_000_000L
        )
        for ((tool, deltaNs) in toolDurations) {
            logger.markToolStart("task-1", tool)
            fakeNowNs += deltaNs
            val measured = logger.markToolEnd("task-1", tool, verified = true)
            assertEquals(deltaNs / 1_000_000.0, measured!!, 0.01)
        }

        // التحقق من تنقيح أي سر في مخرجات Logcat
        assertTrue(emitted.all { it.first == FairBenchmarkLogger.LOG_TAG })
        assertFalse(emitted.any { it.second.contains("secret_token_1234567890") })

        val metrics = logger.snapshotAsAppMetrics(apkSizeMb = 24.8)
        assertEquals(1, metrics.coldStartSamplesMs.size)
        assertEquals(1, metrics.ttfrSamplesMs.size)
        assertEquals(5, metrics.toolExecutionSamplesMs.size)
        assertEquals(5, metrics.perToolSamplesMs.size)
    }

    @Test
    fun reportBuilder_generatesFairThreeAppJsonAndMarkdownWithoutFabricatedMetrics() {
        val app1 = AppBenchmarkMetrics(
            packageName = "com.musa.ai",
            displayName = "Musa AI",
            apkSizeMb = 24.5,
            coldStartSamplesMs = listOf(280.0, 295.0, 310.0, 290.0, 305.0),
            ttfrSamplesMs = listOf(38.0, 42.0, 45.0, 40.0, 41.0),
            toolExecutionSamplesMs = listOf(4.0, 12.0, 18.0, 25.0, 9.0),
            perToolSamplesMs = mapOf("read_screen" to listOf(3.0, 4.0), "tap_element" to listOf(12.0, 18.0)),
            idlePssMb = 118.4,
            nativeHeapMb = 41.2,
            jankyFramePercent = 1.4
        )
        val app2 = AppBenchmarkMetrics(
            packageName = "com.competitor.app2",
            displayName = "App Two",
            apkSizeMb = 58.2,
            coldStartSamplesMs = listOf(520.0, 540.0, 560.0, 535.0, 550.0),
            ttfrSamplesMs = listOf(95.0, 110.0, 102.0, 108.0, 115.0),
            toolExecutionSamplesMs = listOf(42.0, 55.0, 61.0, 49.0, 58.0),
            idlePssMb = 245.0,
            nativeHeapMb = 92.0,
            jankyFramePercent = 6.8
        )
        // تطبيق ثالث لا يكشف قياس الأدوات الداخلي -> يجب تسجيله null بصدق لا اختلاقه
        val app3 = AppBenchmarkMetrics(
            packageName = "com.competitor.app3",
            displayName = "App Three",
            apkSizeMb = 112.0,
            coldStartSamplesMs = listOf(690.0, 710.0, 740.0, 705.0, 725.0),
            ttfrSamplesMs = emptyList(),
            toolExecutionSamplesMs = emptyList(),
            idlePssMb = 310.5,
            nativeHeapMb = 140.0,
            jankyFramePercent = 9.2
        )

        val report = FairBenchmarkReportBuilder.buildJsonReport(
            deviceLabel = "Honor 600 Pro",
            androidVersion = "15",
            runsPerTask = 5,
            taskIds = listOf("cold_start", "first_response_ping", "tool_read_screen"),
            apps = listOf(app1, app2, app3),
            generatedAtIso = "2026-12-15T06:00:00Z"
        )

        assertEquals(FairBenchmarkReportBuilder.REPORT_SCHEMA, report.getString("schema"))
        assertEquals("interleaved_round_robin", report.getString("execution_order"))
        assertEquals(3, report.getJSONArray("apps").length())

        val app3Json = report.getJSONArray("apps").getJSONObject(2)
        assertTrue("يجب إبقاء ttfr = null عند عدم توفر القياس", app3Json.isNull("ttfr"))
        assertEquals("not_exposed", app3Json.getString("ttfr_measurement_mode"))
        assertTrue("يجب إبقاء tool_execution = null عند عدم توفر القياس", app3Json.isNull("tool_execution"))

        val comparison = report.getJSONObject("fair_comparison")
        assertEquals("com.musa.ai", comparison.getJSONObject("cold_start_p50_winner").getString("package"))
        assertEquals(3, comparison.getJSONObject("cold_start_p50_winner").getInt("compared_apps_count"))
        assertEquals("com.musa.ai", comparison.getJSONObject("ttfr_p50_winner").getString("package"))
        assertEquals(2, comparison.getJSONObject("ttfr_p50_winner").getInt("compared_apps_count"))
        assertEquals("com.musa.ai", comparison.getJSONObject("tool_exec_p50_winner").getString("package"))

        val md = FairBenchmarkReportBuilder.buildMarkdownSummary(report)
        assertTrue(md.contains("Musa AI (`com.musa.ai`)"))
        assertTrue(md.contains("| N/A | N/A |"))
    }
}