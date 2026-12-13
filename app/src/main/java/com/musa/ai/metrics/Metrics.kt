package com.musa.ai.metrics

import com.musa.ai.data.AgentRunEntity
import com.musa.ai.data.AgentStepEntity
import kotlin.math.ceil

/**
 * Phase 3.0 — in-app performance measurement.
 *
 * Everything in this file is pure Kotlin with no Android dependency, so
 * it is unit-testable on the JVM. The [MetricsStore] only feeds it data
 * from the ledger (plus small in-memory latency lists); all math lives
 * here.
 *
 * HONESTY RULE: every number produced here comes from this device's own
 * ledger / timings. Published numbers from other papers live only in
 * the dashboard UI, labeled "منشور" — never mixed into a snapshot.
 */

/** Percentile by the nearest-rank method. Returns null for an empty list. */
fun percentile(values: List<Long>, p: Double): Long? {
    if (values.isEmpty()) return null
    require(p in 0.0..100.0) { "percentile must be 0..100, was $p" }
    val sorted = values.sorted()
    val rank = ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1]
}

/** Arithmetic mean, or null for an empty list. */
fun mean(values: List<Long>): Double? =
    if (values.isEmpty()) null else values.average()

/** Success rate in 0..1. Zero when there is nothing to count. */
fun successRate(done: Int, total: Int): Double =
    if (total <= 0) 0.0 else done.toDouble() / total

/** Per-step latencies (finishedAtMs - startedAtMs), finished steps only. */
fun stepLatencies(steps: List<AgentStepEntity>): List<Long> =
    steps.mapNotNull { step ->
        step.finishedAtMs?.let { finished -> (finished - step.startedAtMs).takeIf { it >= 0 } }
    }

/** Everything the proof dashboard shows as "مقاس على هذا الجهاز". */
data class MetricsSnapshot(
    val runsTotal: Int,
    val runsCompleted: Int,
    val stepsTotal: Int,
    val stepsDone: Int,
    /** DONE steps / total steps, 0..1. */
    val successRate: Double,
    val stepLatencyP50Ms: Long?,
    val stepLatencyP90Ms: Long?,
    val stepLatencyMeanMs: Double?,
    /** Mean of recorded per-run durations (agent loop wall time). */
    val runDurationMeanMs: Double?,
    /** Last recorded time from send() to first token / first reply. */
    val firstResponseLatencyMs: Long?,
    val firstResponseLatencyMeanMs: Double?,
    /** First-token (send -> first visible token) distribution, measured only. */
    val firstTokenP50Ms: Long? = null,
    val firstTokenP90Ms: Long? = null,
    val firstTokenMinMs: Long? = null,
    val firstTokenSampleCount: Int = 0,
    /** Model warm-up (background preload) last/mean duration, measured only. */
    val warmUpLastMs: Long? = null,
    val warmUpMeanMs: Double? = null,
    val warmUpCount: Int = 0,
    /** Last recorded time from first audio chunk sent to first audio received (Gemini Live). */
    val voiceFirstAudioLatencyMs: Long?,
    val voiceFirstAudioLatencyMeanMs: Double?
) {
    /** True when the ledger has never recorded a run — the dashboard says so instead of showing zeros as measurements. */
    val isEmpty: Boolean get() = runsTotal == 0 && stepsTotal == 0
}

/**
 * Aggregate a snapshot from raw inputs. Pure: the store passes the
 * ledger rows and its in-memory latency lists, this function does the math.
 */
fun aggregateSnapshot(
    runs: List<AgentRunEntity>,
    steps: List<AgentStepEntity>,
    firstResponseLatencies: List<Long>,
    runDurations: List<Long>,
    voiceLatencies: List<Long>,
    warmUpDurations: List<Long> = emptyList()
): MetricsSnapshot {
    val latencies = stepLatencies(steps)
    return MetricsSnapshot(
        runsTotal = runs.size,
        runsCompleted = runs.count { it.status == "DONE" },
        stepsTotal = steps.size,
        stepsDone = steps.count { it.status == "DONE" },
        successRate = successRate(
            steps.count { it.status == "DONE" },
            steps.size
        ),
        stepLatencyP50Ms = percentile(latencies, 50.0),
        stepLatencyP90Ms = percentile(latencies, 90.0),
        stepLatencyMeanMs = mean(latencies),
        runDurationMeanMs = mean(runDurations),
        firstResponseLatencyMs = firstResponseLatencies.lastOrNull(),
        firstResponseLatencyMeanMs = mean(firstResponseLatencies),
        firstTokenP50Ms = percentile(firstResponseLatencies, 50.0),
        firstTokenP90Ms = percentile(firstResponseLatencies, 90.0),
        firstTokenMinMs = firstResponseLatencies.minOrNull(),
        firstTokenSampleCount = firstResponseLatencies.size,
        warmUpLastMs = warmUpDurations.lastOrNull(),
        warmUpMeanMs = mean(warmUpDurations),
        warmUpCount = warmUpDurations.size,
        voiceFirstAudioLatencyMs = voiceLatencies.lastOrNull(),
        voiceFirstAudioLatencyMeanMs = mean(voiceLatencies)
    )
}

/**
 * Cloud cost estimate, pure math only. The app does NOT hardcode a list
 * price — the dashboard shows "pay-per-token" without inventing one.
 * Callers that know a real published price may pass it in.
 */
fun cloudCostEstimate(tokens: Long, pricePerMillionTokensUsd: Double): Double {
    require(tokens >= 0) { "tokens must be >= 0" }
    require(pricePerMillionTokensUsd >= 0.0) { "price must be >= 0" }
    return tokens * pricePerMillionTokensUsd / 1_000_000.0
}

/** On-device marginal cost per task is always $0 — no API call is made. */
fun onDeviceCostPerTaskUsd(): Double = 0.0
