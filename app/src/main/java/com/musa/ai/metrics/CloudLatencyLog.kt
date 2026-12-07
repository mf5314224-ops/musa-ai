package com.musa.ai.metrics

/**
 * C-038 (C-033 follow-up) — cloud wait-time measurement across
 * requests. Pure Kotlin, no Android calls, unit-testable on the JVM.
 *
 * Every Gemini cloud call records ONE entry (model id + elapsed ms
 * over all attempts + attempt count) — the per-request record also
 * lives in GenerationTrace (cloudElapsedMs / cloudAttempts); this
 * log is the multi-request summary: the last 20 calls and their
 * median wait. Counts and timings only — no prompts, no replies,
 * no keys, nothing that could identify the user.
 *
 * Honesty note: a median over a handful of calls is a summary of
 * THOSE calls, not a claim about Gemini in general. The single
 * measured answer before this log existed was 1717ms (one call,
 * gemini-3.5-flash-lite, 2026-12-06); the log starts empty and
 * only reports what it has actually recorded.
 */
data class CloudLatencyEntry(
    val modelId: String,
    val elapsedMs: Long,
    val attempts: Int
)

object CloudLatencyLog {

    const val MAX_ENTRIES = 20

    private val entries = ArrayDeque<CloudLatencyEntry>()

    @Synchronized
    fun record(modelId: String, elapsedMs: Long, attempts: Int) {
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast(CloudLatencyEntry(modelId, elapsedMs, attempts))
    }

    @Synchronized
    fun snapshot(): List<CloudLatencyEntry> = entries.toList()

    /**
     * Median wait over the recorded calls, in ms; null when
     * nothing is recorded yet. For an even count the median is
     * the lower of the two middle values (documented choice —
     * the log is small and the difference is one sample, not a
     * statistical claim).
     */
    @Synchronized
    fun medianMs(): Long? {
        if (entries.isEmpty()) return null
        val sorted = entries.map { it.elapsedMs }.sorted()
        return sorted[(sorted.size - 1) / 2]
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}
