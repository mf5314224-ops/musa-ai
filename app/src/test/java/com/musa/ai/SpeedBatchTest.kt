package com.musa.ai

import com.musa.ai.metrics.aggregateSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Speed batch: first-token distribution + warm-up aggregation (pure). */
class SpeedBatchTest {

    @Test
    fun firstTokenDistribution_p50P90MinCount() {
        val s = aggregateSnapshot(
            runs = emptyList(), steps = emptyList(),
            firstResponseLatencies = listOf(100L, 200L, 300L, 400L, 1000L),
            runDurations = emptyList(), voiceLatencies = emptyList(),
            warmUpDurations = listOf(2000L, 4000L)
        )
        assertEquals(300L, s.firstTokenP50Ms)
        assertEquals(1000L, s.firstTokenP90Ms)
        assertEquals(100L, s.firstTokenMinMs)
        assertEquals(5, s.firstTokenSampleCount)
        assertEquals(4000L, s.warmUpLastMs)
        assertEquals(3000.0, s.warmUpMeanMs!!, 0.001)
        assertEquals(2, s.warmUpCount)
    }

    @Test
    fun emptySamples_nullsAndZeroCounts() {
        val s = aggregateSnapshot(
            runs = emptyList(), steps = emptyList(),
            firstResponseLatencies = emptyList(),
            runDurations = emptyList(), voiceLatencies = emptyList()
        )
        assertNull(s.firstTokenP50Ms)
        assertNull(s.firstTokenP90Ms)
        assertNull(s.warmUpLastMs)
        assertEquals(0, s.firstTokenSampleCount)
        assertEquals(0, s.warmUpCount)
    }
}
