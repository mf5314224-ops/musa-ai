package com.musa.ai.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-039 — OcrBench unit tests (JUnit, no Android).
 *
 * Tests the pure scoring only: CER (Levenshtein / ground-truth
 * length), word accuracy, median, the per-script report summary, and
 * the synthetic frame specs (fixed data: ids / scripts / expected
 * words / ground truth). Bitmap rendering needs android.graphics and
 * is exercised on device, not here; the CER math it feeds is fully
 * covered by these tests.
 */
class OcrBenchTest {

    // ---- charErrorRate ----

    @Test
    fun cerIdenticalTextIsZero() {
        assertEquals(0.0, OcrTextScoring.charErrorRate("Settings Battery", "Settings Battery"), 0.0)
    }

    @Test
    fun cerEmptyRecognisedIsOne() {
        assertEquals(1.0, OcrTextScoring.charErrorRate("", "Settings Battery"), 0.0)
    }

    @Test
    fun cerBothEmptyIsZero() {
        assertEquals(0.0, OcrTextScoring.charErrorRate("", ""), 0.0)
    }

    @Test
    fun cerSingleSubstitution() {
        // "Settings" (8 chars) with one wrong char: distance 1 / 8.
        assertEquals(1.0 / 8.0, OcrTextScoring.charErrorRate("Xettings", "Settings"), 1e-9)
    }

    @Test
    fun cerInsertionAndDeletion() {
        // One insertion: distance 1 / 8.
        assertEquals(1.0 / 8.0, OcrTextScoring.charErrorRate("Settingss", "Settings"), 1e-9)
        // One deletion: distance 1 / 8.
        assertEquals(1.0 / 8.0, OcrTextScoring.charErrorRate("Setting", "Settings"), 1e-9)
    }

    @Test
    fun cerIgnoresWhitespaceDifferences() {
        // Line breaks / extra spaces between the rendered text and the
        // recognised text must not count as errors.
        assertEquals(
            0.0,
            OcrTextScoring.charErrorRate("Settings\n  Battery", "Settings Battery"),
            0.0
        )
    }

    @Test
    fun cerArabicText() {
        assertEquals(0.0, OcrTextScoring.charErrorRate("الإعدادات البطارية", "الإعدادات البطارية"), 0.0)
        // One wrong char in an 18-char ground truth: 1 / 18.
        assertEquals(
            1.0 / 18.0,
            OcrTextScoring.charErrorRate("الإعدادات البطاريx", "الإعدادات البطارية"),
            1e-9
        )
    }

    @Test
    fun levenshteinKnownValues() {
        assertEquals(0, OcrTextScoring.levenshtein("abc", "abc"))
        assertEquals(3, OcrTextScoring.levenshtein("", "abc"))
        assertEquals(3, OcrTextScoring.levenshtein("abc", ""))
        assertEquals(3, OcrTextScoring.levenshtein("kitten", "sitting"))
    }

    // ---- wordAccuracy ----

    @Test
    fun wordAccuracyAllFound() {
        assertEquals(
            1.0,
            OcrTextScoring.wordAccuracy("Settings Battery Wi-Fi", listOf("Settings", "Battery")),
            0.0
        )
    }

    @Test
    fun wordAccuracyHalfFound() {
        assertEquals(
            0.5,
            OcrTextScoring.wordAccuracy("Settings only", listOf("Settings", "Battery")),
            0.0
        )
    }

    @Test
    fun wordAccuracyEmptyExpectsIsOne() {
        assertEquals(1.0, OcrTextScoring.wordAccuracy("", emptyList()), 0.0)
    }

    // ---- median ----

    @Test
    fun medianLongOddAndEven() {
        assertEquals(200L, OcrTextScoring.medianLong(listOf(100L, 300L, 200L)))
        assertEquals(250L, OcrTextScoring.medianLong(listOf(100L, 400L, 200L, 300L)))
        assertEquals(0L, OcrTextScoring.medianLong(emptyList()))
    }

    // ---- synthetic frame specs (fixed data) ----

    @Test
    fun syntheticSpecsCoverThreeScriptsWithGroundTruth() {
        val specs = OcrSyntheticFrames.specs()
        assertEquals(3, specs.size)
        assertEquals(
            listOf("synth-ar", "synth-en", "synth-mixed"),
            specs.map { it.id }
        )
        assertEquals(
            listOf(OcrScript.ARABIC, OcrScript.ENGLISH, OcrScript.MIXED),
            specs.map { it.script }
        )
        for (spec in specs) {
            assertTrue(spec.synthetic)
            val truth = spec.groundTruth
            assertNotNull(truth)
            assertTrue(truth!!.isNotBlank())
            // Every expected word must occur in its own ground truth,
            // or the frame could never score 1.0 even when perfect.
            for (word in spec.expects) {
                assertTrue("'$word' missing from ground truth of ${spec.id}", truth.contains(word))
            }
        }
    }

    @Test
    fun realFramesHaveNoGroundTruth() {
        // Real screenshots have no transcript: CER must stay null
        // for them, never invented.
        for (frame in OcrBenchFrames.FRAMES) {
            assertNull(frame.groundTruth)
            assertTrue(!frame.synthetic)
        }
        assertEquals(3, OcrBenchFrames.FRAMES.size)
        assertEquals(OcrBenchFrames.REPEAT_COUNT, 3)
    }

    // ---- report summary ----

    private fun frameResult(
        id: String,
        script: OcrScript,
        elapsedMs: Long,
        cer: Double?,
        wordAccuracy: Double
    ) = OcrFrameResult(
        frameId = id,
        script = script,
        elapsedMs = elapsedMs,
        chars = 10,
        available = true,
        error = null,
        expectedFound = emptyMap(),
        peakTotalPssKb = 1000,
        peakNativePssKb = 500,
        charErrorRate = cer,
        wordAccuracy = wordAccuracy
    )

    @Test
    fun summaryLinesReportMedianAndMeanCer() {
        val report = OcrBenchReport(
            engineUsed = "tesseract-ara+eng",
            apkBytes = 123L,
            trainedDataBytes = 456L,
            results = listOf(
                frameResult("synth-ar", OcrScript.ARABIC, 100L, 0.0, 1.0),
                frameResult("synth-ar", OcrScript.ARABIC, 300L, 0.2, 0.5),
                frameResult("synth-en", OcrScript.ENGLISH, 200L, null, 1.0)
            )
        )
        val lines = report.summaryLines()
        // Arabic: median of (100, 300) = 200; mean CER = 0.100.
        val arabic = lines.first { it.contains("script=ARABIC") }
        assertTrue(arabic.contains("n=2"))
        assertTrue(arabic.contains("medianElapsedMs=200"))
        assertTrue(arabic.contains("meanCer=0.100"))
        assertTrue(arabic.contains("meanWordAccuracy=0.750"))
        // English has no CER: meanCer must be "-", never invented.
        val english = lines.first { it.contains("script=ENGLISH") }
        assertTrue(english.contains("meanCer=-"))
        assertTrue(report.toText().contains("SUMMARY overall n=3"))
    }

    @Test
    fun frameResultLineIncludesCerAndWordAccuracy() {
        val line = frameResult("synth-ar", OcrScript.ARABIC, 100L, 0.05, 1.0).toLine()
        assertTrue(line.contains("cer=0.050"))
        assertTrue(line.contains("wordAccuracy=1.000"))
    }
}
