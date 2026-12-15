package com.musa.ai

import com.musa.ai.benchmark.AppBenchmarkSample
import com.musa.ai.benchmark.BenchmarkComparisonEngine
import com.musa.ai.benchmark.ComparisonVerdict
import com.musa.ai.release.GoNoGoReleaseGate
import com.musa.ai.release.ReleaseEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch4BenchmarkAndGoNoGoTests {

    @Test
    fun stats_medianAndP90NearestRank() {
        val s = BenchmarkComparisonEngine.stats(
            listOf(110.0, 140.0, 120.0, 130.0, 150.0,
                160.0, 170.0, 180.0, 190.0, 200.0),
        )!!
        assertEquals(150.0, s.medianMs, 0.001)
        assertEquals(190.0, s.p90Ms, 0.001)
        assertEquals(10, s.count)
    }

    @Test
    fun uninstalledCompetitor_isInconclusiveNeverWin() {
        val report = BenchmarkComparisonEngine.compare(
            musa = AppBenchmarkSample(
                "com.musa.ai", "Musa", true,
                coldStartMs = listOf(100.0, 110.0, 120.0),
            ),
            competitors = listOf(
                AppBenchmarkSample("com.example.mika", "MIKA", false),
            ),
        )
        assertEquals(ComparisonVerdict.INCONCLUSIVE, report.overall)
        assertTrue(report.toJson().contains("INCONCLUSIVE"))
    }

    @Test
    fun lostComparison_losesOverall() {
        val report = BenchmarkComparisonEngine.compare(
            musa = AppBenchmarkSample(
                "com.musa.ai", "Musa", true,
                coldStartMs = listOf(300.0, 310.0, 320.0),
            ),
            competitors = listOf(
                AppBenchmarkSample(
                    "com.example.dshgo", "DSH-GO", true,
                    coldStartMs = listOf(100.0, 110.0, 120.0),
                ),
            ),
        )
        assertEquals(ComparisonVerdict.LOSE, report.overall)
    }

    @Test
    fun clearWin_winsOverall() {
        val report = BenchmarkComparisonEngine.compare(
            musa = AppBenchmarkSample(
                "com.musa.ai", "Musa", true,
                coldStartMs = listOf(90.0, 100.0, 110.0),
            ),
            competitors = listOf(
                AppBenchmarkSample(
                    "com.example.mika", "MIKA", true,
                    coldStartMs = listOf(200.0, 210.0, 220.0),
                ),
            ),
        )
        assertEquals(ComparisonVerdict.WIN, report.overall)
    }

    private fun evidence(
        green: Int = 3,
        verdict: ComparisonVerdict = ComparisonVerdict.WIN,
    ) = ReleaseEvidence(
        consecutiveGreenCi = green,
        unitTestsPassed = 631,
        unitTestsFailed = 0,
        emulatorSmokePassed = true,
        pipProvenOnDevice = true,
        benchmarkOverall = verdict,
        benchmarkMeasuredOnDevice = true,
        signingVerified = true,
    )

    @Test
    fun goNoGo_allEvidence_go() {
        assertTrue(GoNoGoReleaseGate.evaluate(evidence()).go)
    }

    @Test
    fun goNoGo_twoGreensOrLostBenchmark_noGo() {
        assertFalse(GoNoGoReleaseGate.evaluate(evidence(green = 2)).go)
        val lost = GoNoGoReleaseGate.evaluate(
            evidence(verdict = ComparisonVerdict.LOSE),
        )
        assertFalse(lost.go)
        assertTrue(lost.blockersAr.any { it.contains("خسر") })
    }
}
