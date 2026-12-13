package com.musa.ai.metrics

import com.musa.ai.data.AgentLedger

/**
 * Phase 3.0 — the metrics store.
 *
 * Reads the durable agent ledger (runs + steps) for the snapshot and
 * keeps three small in-memory rolling lists for latencies the ledger
 * does not record:
 *  - first-response latency (send() → first token / first reply),
 *  - per-run wall duration (also recorded here; the ledger has the
 *    timestamps but no single duration column),
 *  - voice first-audio latency (Gemini Live).
 *
 * In-memory only, by design: these are rolling diagnostics, not user
 * content. If the process dies they start empty again and the dashboard
 * says "لا توجد بيانات بعد" instead of inventing history. The lists are
 * capped so they cannot grow unboundedly.
 */
class MetricsStore(private val ledger: AgentLedger) {

    companion object {
        /** Rolling window per latency list. */
        const val MAX_SAMPLES = 50
    }

    private val lock = Any()
    private val firstResponseLatencies = ArrayDeque<Long>()
    private val runDurations = ArrayDeque<Long>()
    private val voiceLatencies = ArrayDeque<Long>()
    private val warmUpDurations = ArrayDeque<Long>()

    /** Time from send() to the first token (on-device) or first reply (cloud). */
    fun recordFirstResponseLatency(ms: Long) {
        if (ms < 0) return
        synchronized(lock) {
            firstResponseLatencies.addLast(ms)
            while (firstResponseLatencies.size > MAX_SAMPLES) firstResponseLatencies.removeFirst()
        }
    }

    /** Wall duration of one completed agent run (from AgentRunResult.durationMs). */
    fun recordRunDuration(ms: Long) {
        if (ms < 0) return
        synchronized(lock) {
            runDurations.addLast(ms)
            while (runDurations.size > MAX_SAMPLES) runDurations.removeFirst()
        }
    }

    /** Time from the first audio chunk sent to the first audio chunk received (Gemini Live). */
    fun recordVoiceLatency(ms: Long) {
        if (ms < 0) return
        synchronized(lock) {
            voiceLatencies.addLast(ms)
            while (voiceLatencies.size > MAX_SAMPLES) voiceLatencies.removeFirst()
        }
    }

    /** Background model preload duration (warm-up), measured on this device. */
    fun recordWarmUp(ms: Long) {
        if (ms < 0) return
        synchronized(lock) {
            warmUpDurations.addLast(ms)
            while (warmUpDurations.size > MAX_SAMPLES) warmUpDurations.removeFirst()
        }
    }

    /** Full snapshot: ledger aggregates + the in-memory rolling latencies. */
    suspend fun collectSnapshot(): MetricsSnapshot {
        val runs = try {
            ledger.getAllRuns()
        } catch (e: Exception) {
            emptyList()
        }
        val steps = try {
            ledger.getAllSteps()
        } catch (e: Exception) {
            emptyList()
        }
        val firstResponse: List<Long>
        val durations: List<Long>
        val voice: List<Long>
        val warmUps: List<Long>
        synchronized(lock) {
            firstResponse = firstResponseLatencies.toList()
            durations = runDurations.toList()
            voice = voiceLatencies.toList()
            warmUps = warmUpDurations.toList()
        }
        return aggregateSnapshot(runs, steps, firstResponse, durations, voice, warmUps)
    }
}
