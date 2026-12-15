package com.musa.ai.benchmark

import kotlin.math.ceil
import kotlin.math.round

// Gemini Batch4 (reconstructed from PDF; RTL clipping noted in PLAN.md).
// Pure JVM, no new library. Honesty: a metric with no samples, or a
// competitor that is not installed, is INCONCLUSIVE — never a win.

enum class ComparisonVerdict { WIN, LOSE, INCONCLUSIVE }

data class MetricStats(
    val count: Int,
    val medianMs: Double,
    val p90Ms: Double,
    val minMs: Double,
    val maxMs: Double,
    val meanMs: Double,
)

data class AppBenchmarkSample(
    val packageName: String,
    val displayName: String,
    val installed: Boolean,
    val coldStartMs: List<Double> = emptyList(),
    val rssMb: Double? = null,
    val cpuPercent: Double? = null,
    val batteryDrainPercent: Double? = null,
)

data class MetricComparison(
    val metric: String,
    val musa: MetricStats?,
    val competitor: MetricStats?,
    val verdict: ComparisonVerdict,
    val reasonAr: String,
)

data class BenchmarkComparisonReport(
    val musaPackage: String,
    val comparisons: List<MetricComparison>,
    val overall: ComparisonVerdict,
) {
    fun toJson(): String = buildString {
        append("{\"schema\":\"musa.benchmark_comparison.v1\"")
        append(",\"musa_package\":\"").append(musaPackage).append('"')
        append(",\"overall\":\"").append(overall.name).append('"')
        append(",\"comparisons\":[")
        comparisons.forEachIndexed { i, c ->
            if (i > 0) append(',')
            append("{\"metric\":\"").append(c.metric).append('"')
            append(",\"verdict\":\"").append(c.verdict.name).append('"')
            append(",\"musa_median\":").append(c.musa?.medianMs?.toString() ?: "null")
            append(",\"musa_p90\":").append(c.musa?.p90Ms?.toString() ?: "null")
            append(",\"competitor_median\":")
                .append(c.competitor?.medianMs?.toString() ?: "null")
            append(",\"competitor_p90\":")
                .append(c.competitor?.p90Ms?.toString() ?: "null")
            append('}')
        }
        append("]}")
    }
}

object BenchmarkComparisonEngine {

    fun stats(samples: List<Double>): MetricStats? {
        val clean = samples.filter { it.isFinite() && it >= 0.0 }.sorted()
        if (clean.isEmpty()) return null
        fun pct(p: Double): Double {
            val rank = ceil(p / 100.0 * clean.size).toInt().coerceIn(1, clean.size)
            return round2(clean[rank - 1])
        }
        return MetricStats(
            count = clean.size,
            medianMs = pct(50.0),
            p90Ms = pct(90.0),
            minMs = round2(clean.first()),
            maxMs = round2(clean.last()),
            meanMs = round2(clean.sum() / clean.size),
        )
    }

    /** Lower is better for every metric here (time, RSS, CPU, battery). */
    fun compareMetric(
        metric: String,
        musaSamples: List<Double>,
        competitor: AppBenchmarkSample,
        competitorSamples: List<Double>,
        minSamples: Int = 3,
    ): MetricComparison {
        val musa = stats(musaSamples)
        val comp = stats(competitorSamples)
        if (!competitor.installed) {
            return MetricComparison(
                metric, musa, null, ComparisonVerdict.INCONCLUSIVE,
                "المنافس غير مثبت على الجهاز — لا مقارنة ولا ادعاء فوز",
            )
        }
        if (musa == null || comp == null ||
            musa.count < minSamples || comp.count < minSamples
        ) {
            return MetricComparison(
                metric, musa, comp, ComparisonVerdict.INCONCLUSIVE,
                "عينات غير كافية للحكم العادل",
            )
        }
        // Win only if median AND p90 are both strictly better; any
        // worse tail is a loss, a tie is inconclusive.
        val verdict = when {
            musa.medianMs < comp.medianMs && musa.p90Ms < comp.p90Ms ->
                ComparisonVerdict.WIN
            musa.medianMs > comp.medianMs || musa.p90Ms > comp.p90Ms ->
                ComparisonVerdict.LOSE
            else -> ComparisonVerdict.INCONCLUSIVE
        }
        val reason = when (verdict) {
            ComparisonVerdict.WIN -> "موسى أسرع في الوسيط وp90 معًا"
            ComparisonVerdict.LOSE -> "موسى أبطأ في الوسيط أو p90 — خسارة صريحة"
            ComparisonVerdict.INCONCLUSIVE -> "تعادل — لا فوز مدعى"
        }
        return MetricComparison(metric, musa, comp, verdict, reason)
    }

    fun compare(
        musa: AppBenchmarkSample,
        competitors: List<AppBenchmarkSample>,
    ): BenchmarkComparisonReport {
        val comparisons = competitors.flatMap { comp ->
            listOf(
                compareMetric(
                    "cold_start:${comp.packageName}",
                    musa.coldStartMs, comp, comp.coldStartMs,
                ),
                compareMetric(
                    "rss_mb:${comp.packageName}",
                    listOfNotNull(musa.rssMb), comp, listOfNotNull(comp.rssMb),
                    minSamples = 1,
                ),
                compareMetric(
                    "cpu_percent:${comp.packageName}",
                    listOfNotNull(musa.cpuPercent), comp,
                    listOfNotNull(comp.cpuPercent), minSamples = 1,
                ),
                compareMetric(
                    "battery_drain:${comp.packageName}",
                    listOfNotNull(musa.batteryDrainPercent), comp,
                    listOfNotNull(comp.batteryDrainPercent), minSamples = 1,
                ),
            )
        }
        // No-Go principle: one lost comparison loses overall; overall
        // WIN requires at least one WIN and zero LOSE/INCONCLUSIVE on
        // cold start (the headline metric).
        val cold = comparisons.filter { it.metric.startsWith("cold_start") }
        val overall = when {
            comparisons.any { it.verdict == ComparisonVerdict.LOSE } ->
                ComparisonVerdict.LOSE
            cold.isNotEmpty() &&
                cold.all { it.verdict == ComparisonVerdict.WIN } ->
                ComparisonVerdict.WIN
            else -> ComparisonVerdict.INCONCLUSIVE
        }
        return BenchmarkComparisonReport(musa.packageName, comparisons, overall)
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
}
