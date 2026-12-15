package com.musa.ai.core.telemetry

// Gemini Batch4b block 1. Adapted: SecurityGuard does not exist in repo
// -> GeminiSecurity.redact (com.musa.ai, GeminiFull.kt), as in Batch1/2.

import com.musa.ai.GeminiSecurity
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.round

fun interface BenchmarkLogSink {
    fun emit(tag: String, jsonLine: String)
}

fun interface NanoClock {
    fun nanoTime(): Long
}

data class PercentileStats(
    val count: Int,
    val minMs: Double,
    val p50Ms: Double,
    val p90Ms: Double,
    val p95Ms: Double,
    val maxMs: Double,
    val meanMs: Double
) {
    fun toJson(): JSONObject = JSONObject()
        .put("count", count)
        .put("min_ms", round2(minMs))
        .put("p50_ms", round2(p50Ms))
        .put("p90_ms", round2(p90Ms))
        .put("p95_ms", round2(p95Ms))
        .put("max_ms", round2(maxMs))
        .put("mean_ms", round2(meanMs))
}

data class ToolTimingRecord(
    val taskId: String,
    val toolName: String,
    val durationMs: Double,
    val verified: Boolean
)

data class AppBenchmarkMetrics(
    val packageName: String,
    val displayName: String,
    val apkSizeMb: Double?,
    val coldStartSamplesMs: List<Double>,
    val ttfrSamplesMs: List<Double>,
    val toolExecutionSamplesMs: List<Double>,
    val perToolSamplesMs: Map<String, List<Double>> = emptyMap(),
    val idlePssMb: Double? = null,
    val nativeHeapMb: Double? = null,
    val jankyFramePercent: Double? = null,
    val ttfrMeasurementMode: String = "instrumented_marker",
    val toolMeasurementMode: String = "instrumented_marker"
)

/**
 * مسجّل ومجمّع قياسات السرعة العادل:
 * - يعتمد على System.nanoTime() أحادي الاتجاه لقياس TTFR وزمن كل أداة بدقة دون الملي ثانية.
 * - ينقّح أي أسرار تلقائيًا عبر GeminiSecurity.redact قبل الكتابة إلى Logcat.
 * - آمن للتشغيل على JVM الخالص (اختبارات الوحدة) وAndroid بدون تعارض mock لـ android.util.Log.
 */
class FairBenchmarkLogger(
    private val enabled: Boolean = true,
    private val clock: NanoClock = NanoClock { System.nanoTime() },
    private val sink: BenchmarkLogSink = BenchmarkLogSink { tag, line ->
        runCatching { android.util.Log.i(tag, line) }
    }
) {
    private val coldStartSamples = mutableListOf<Double>()
    private val ttfrSamples = mutableListOf<Double>()
    private val toolRecords = mutableListOf<ToolTimingRecord>()
    private val activeRequestStarts = mutableMapOf<String, Long>()
    private val activeToolStarts = mutableMapOf<String, Long>()

    @Synchronized
    fun recordColdStartReady(durationMs: Double) {
        if (!enabled || durationMs < 0.0) return
        coldStartSamples.add(durationMs)
        emitEvent(
            event = "cold_start_ready",
            fields = mapOf("duration_ms" to round2(durationMs))
        )
    }

    /** يُستدعى فور إرسال المستخدم للأمر/الرسالة لبدء عدّاد زمن أول رد (TTFR) */
    @Synchronized
    fun markPromptDispatched(taskId: String) {
        if (!enabled || taskId.isBlank()) return
        activeRequestStarts[taskId] = clock.nanoTime()
    }

    /** يُستدعى عند ظهور أول رمز بث (first token) أو أول إطار رد مرئي للمستخدم */
    @Synchronized
    fun markFirstResponseRendered(taskId: String, source: String = "local"): Double? {
        if (!enabled) return null
        val startNs = activeRequestStarts.remove(taskId) ?: return null
        val elapsedMs = ((clock.nanoTime() - startNs).coerceAtLeast(0L)) / 1_000_000.0
        ttfrSamples.add(elapsedMs)
        emitEvent(
            event = "ttfr",
            fields = mapOf(
                "task_id" to taskId,
                "source" to source,
                "duration_ms" to round2(elapsedMs)
            )
        )
        return elapsedMs
    }

    /** يُستدعى قبل تنفيذ أداة الوكيل */
    @Synchronized
    fun markToolStart(taskId: String, toolName: String) {
        if (!enabled) return
        activeToolStarts["$taskId::$toolName"] = clock.nanoTime()
    }

    /** يُستدعى فور انتهاء أداة الوكيل (أو يُمرّر durationMs مباشرةً من ToolResult) */
    @Synchronized
    fun markToolEnd(
        taskId: String,
        toolName: String,
        verified: Boolean,
        overrideDurationMs: Double? = null
    ): Double? {
        if (!enabled) return null
        val startNs = activeToolStarts.remove("$taskId::$toolName")
        val elapsedMs = overrideDurationMs
            ?: startNs?.let { ((clock.nanoTime() - it).coerceAtLeast(0L)) / 1_000_000.0 }
            ?: return null
        if (elapsedMs < 0.0) return null

        toolRecords.add(
            ToolTimingRecord(
                taskId = taskId,
                toolName = toolName,
                durationMs = elapsedMs,
                verified = verified
            )
        )
        emitEvent(
            event = "tool_exec",
            fields = mapOf(
                "task_id" to taskId,
                "tool" to toolName,
                "verified" to verified,
                "duration_ms" to round2(elapsedMs)
            )
        )
        return elapsedMs
    }

    @Synchronized
    fun snapshotAsAppMetrics(
        packageName: String = "com.musa.ai",
        displayName: String = "Musa AI",
        apkSizeMb: Double? = null
    ): AppBenchmarkMetrics {
        val byTool = toolRecords.groupBy { it.toolName }.mapValues { (_, list) -> list.map { it.durationMs } }
        return AppBenchmarkMetrics(
            packageName = packageName,
            displayName = displayName,
            apkSizeMb = apkSizeMb,
            coldStartSamplesMs = coldStartSamples.toList(),
            ttfrSamplesMs = ttfrSamples.toList(),
            toolExecutionSamplesMs = toolRecords.map { it.durationMs },
            perToolSamplesMs = byTool
        )
    }

    @Synchronized
    fun clear() {
        coldStartSamples.clear()
        ttfrSamples.clear()
        toolRecords.clear()
        activeRequestStarts.clear()
        activeToolStarts.clear()
    }

    private fun emitEvent(event: String, fields: Map<String, Any>) {
        val obj = JSONObject()
            .put("schema", "musa.bench.event.v1")
            .put("event", event)
            .put("ts_ms", System.currentTimeMillis())
        fields.forEach { (k, v) ->
            val safeVal = if (v is String) GeminiSecurity.redact(v)
                .replace(Regex("(?i)Bearer\\s+\\S+"), "Bearer •••")
                .replace(Regex("(?i)(secret|token)[_-][A-Za-z0-9_-]+"), "$1_•••") else v
            obj.put(k, safeVal)
        }
        sink.emit(LOG_TAG, obj.toString())
    }

    companion object {
        const val LOG_TAG = "MUSA_BENCH"

        /**
         * حساب المئينات بأسلوب Nearest-Rank القياسي (متطابق 100% مع سكربت Python).
         */
        fun computePercentiles(samples: List<Double>): PercentileStats? {
            val clean = samples.filter { it.isFinite() && it >= 0.0 }.sorted()
            if (clean.isEmpty()) return null
            val mean = clean.sum() / clean.size.toDouble()
            return PercentileStats(
                count = clean.size,
                minMs = clean.first(),
                p50Ms = percentileNearestRank(clean, 50.0),
                p90Ms = percentileNearestRank(clean, 90.0),
                p95Ms = percentileNearestRank(clean, 95.0),
                maxMs = clean.last(),
                meanMs = mean
            )
        }

        private fun percentileNearestRank(sorted: List<Double>, p: Double): Double {
            if (sorted.size == 1) return sorted.first()
            val rank = ceil((p / 100.0) * sorted.size.toDouble()).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }
    }
}

/**
 * مولّد تقرير المقارنة العادلة بصيغة JSON وMarkdown لثلاثة تطبيقات على نفس الجهاز ونفس المهام.
 * لا يختلق أي قيمة: إذا لم يعرض تطبيق خارجي TTFR أو زمن الأداة يضع null ويستبعده من مقارنة ذلك المقياس فقط.
 */
object FairBenchmarkReportBuilder {

    const val REPORT_SCHEMA = "musa.fair_benchmark.v2"

    fun buildJsonReport(
        deviceLabel: String,
        androidVersion: String,
        runsPerTask: Int,
        taskIds: List<String>,
        apps: List<AppBenchmarkMetrics>,
        generatedAtIso: String
    ): JSONObject {
        val appsArray = JSONArray()
        val computedStats = mutableMapOf<String, Triple<PercentileStats?, PercentileStats?, PercentileStats?>>()

        apps.forEach { app ->
            val coldStats = FairBenchmarkLogger.computePercentiles(app.coldStartSamplesMs)
            val ttfrStats = FairBenchmarkLogger.computePercentiles(app.ttfrSamplesMs)
            val toolStats = FairBenchmarkLogger.computePercentiles(app.toolExecutionSamplesMs)
            computedStats[app.packageName] = Triple(coldStats, ttfrStats, toolStats)

            val perToolJson = JSONObject()
            app.perToolSamplesMs.toSortedMap().forEach { (toolName, vals) ->
                FairBenchmarkLogger.computePercentiles(vals)?.let { st ->
                    perToolJson.put(toolName, st.toJson())
                }
            }

            appsArray.put(
                JSONObject()
                    .put("package", app.packageName)
                    .put("display_name", app.displayName)
                    .put("apk_size_mb", app.apkSizeMb?.let { round2(it) } ?: JSONObject.NULL)
                    .put("cold_start", coldStats?.toJson() ?: JSONObject.NULL)
                    .put("ttfr", ttfrStats?.toJson() ?: JSONObject.NULL)
                    .put("ttfr_measurement_mode", if (ttfrStats != null) app.ttfrMeasurementMode else "not_exposed")
                    .put("tool_execution", toolStats?.toJson() ?: JSONObject.NULL)
                    .put("tool_measurement_mode", if (toolStats != null) app.toolMeasurementMode else "not_exposed")
                    .put("per_tool", perToolJson)
                    .put("idle_pss_mb", app.idlePssMb?.let { round2(it) } ?: JSONObject.NULL)
                    .put("native_heap_mb", app.nativeHeapMb?.let { round2(it) } ?: JSONObject.NULL)
                    .put("janky_frame_percent", app.jankyFramePercent?.let { round2(it) } ?: JSONObject.NULL)
            )
        }

        val winners = JSONObject()
            .put("cold_start_p50_winner", pickLowestP50(apps) { computedStats[it.packageName]?.first })
            .put("ttfr_p50_winner", pickLowestP50(apps) { computedStats[it.packageName]?.second })
            .put("tool_exec_p50_winner", pickLowestP50(apps) { computedStats[it.packageName]?.third })

        return JSONObject()
            .put("schema", REPORT_SCHEMA)
            .put("generated_at", generatedAtIso)
            .put("execution_order", "interleaved_round_robin")
            .put("device", JSONObject().put("label", deviceLabel).put("android_version", androidVersion))
            .put("runs_per_task", runsPerTask)
            .put("tasks", JSONArray(taskIds))
            .put("apps", appsArray)
            .put("fair_comparison", winners)
    }

    fun buildMarkdownSummary(report: JSONObject): String = buildString {
        val dev = report.getJSONObject("device")
        appendLine("# Fair On-Device Benchmark Report (${report.getString("generated_at")})")
        appendLine("- Device: ${dev.getString("label")} (Android ${dev.getString("android_version")})")
        appendLine("- Schedule: `${report.getString("execution_order")}` | Runs/Task: ${report.getInt("runs_per_task")}")
        appendLine()
        appendLine("| App | Cold Start p50 / p95 (ms) | TTFR p50 / p95 (ms) | Tool Exec p50 / p95 (ms) | Idle PSS (MB) | APK (MB) | Janky % |")
        appendLine("| :--- | ---: | ---: | ---: | ---: | ---: | ---: |")

        val apps = report.getJSONArray("apps")
        for (i in 0 until apps.length()) {
            val a = apps.getJSONObject(i)
            val name = "${a.getString("display_name")} (`${a.getString("package")}`)"
            val cold = formatP50P95(a.optJSONObject("cold_start"))
            val ttfr = formatP50P95(a.optJSONObject("ttfr"))
            val tool = formatP50P95(a.optJSONObject("tool_execution"))
            val pss = if (a.isNull("idle_pss_mb")) "N/A" else a.getDouble("idle_pss_mb").toString()
            val apk = if (a.isNull("apk_size_mb")) "N/A" else a.getDouble("apk_size_mb").toString()
            val jank = if (a.isNull("janky_frame_percent")) "N/A" else "${a.getDouble("janky_frame_percent")}%"
            appendLine("| $name | $cold | $ttfr | $tool | $pss | $apk | $jank |")
        }
    }

    private fun pickLowestP50(
        apps: List<AppBenchmarkMetrics>,
        extractor: (AppBenchmarkMetrics) -> PercentileStats?
    ): Any {
        val candidates = apps.mapNotNull { app -> extractor(app)?.let { app.packageName to it.p50Ms } }
        if (candidates.size < 2) return JSONObject.NULL
        val best = candidates.minByOrNull { it.second } ?: return JSONObject.NULL
        return JSONObject()
            .put("package", best.first)
            .put("p50_ms", round2(best.second))
            .put("compared_apps_count", candidates.size)
    }

    private fun formatP50P95(stats: JSONObject?): String {
        if (stats == null) return "N/A"
        return "${stats.getDouble("p50_ms")} / ${stats.getDouble("p95_ms")}"
    }
}

private fun round2(v: Double): Double = round(v * 100.0) / 100.0