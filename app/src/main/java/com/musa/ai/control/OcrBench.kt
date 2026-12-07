/*
 * C-034 — OcrBench: on-device measurement harness for Tesseract ara+eng
 * ============================================================================
 * Item:        C-034 (OCR measurement; the C-029 / ChatGPT condition)
 * Title:       OcrBench — per-frame time + APK impact + peak memory for
 *              Tesseract ara+eng on real screenshots
 * Path:        app/src/main/java/com/musa/ai/control/OcrBench.kt
 * Problem:     C-029 deleted ML Kit on verified grounds (no Arabic model)
 *              but Tesseract's real numbers on THIS phone were never
 *              measured: speed per frame (estimate 500–2000 ms, never
 *              measured), APK impact of the native libs + traineddata,
 *              and peak RAM (Gemini's estimate 80–150 MB, never measured).
 *              No decision about tessdata_fast vs tessdata_best can be
 *              honest without them.
 *
 * What this file IS: a harness + a FIXED frame protocol. It measures,
 *   per frame: wall time (ms), recognised chars (count only — the
 *   recognised TEXT is never logged or written to the report), whether
 *   the expected words were found (accuracy signal, per word), and
 *   peak PSS (dalvik + native, sampled every 100 ms DURING the
 *   recognize() call, so a transient native spike is caught — a
 *   before/after reading alone would miss it). Plus, per run: APK
 *   bytes (applicationInfo.sourceDir length — the real installed APK)
 *   and traineddata bytes on disk. The report is written to
 *   filesDir/ocr_bench_result.txt; logcat carries counts only.
 *
 * What this file is NOT: it does not capture screenshots itself.
 *   Screenshots are taken by the tester following the fixed frame
 *   list below (OcrBenchFrames) and handed to run() as Bitmaps —
 *   that keeps the harness independent of the capture path (C-011/
 *   C-028/C-036) and of any permission flow.
 *
 * FIXED FRAME LIST (capture exactly these; do not substitute):
 *   1. settings-en — Settings app home, system language ENGLISH.
 *      Expects: "Settings", "Battery" (stable system labels).
 *   2. settings-ar — Settings app home, system language ARABIC.
 *      Expects: "الإعدادات", "البطارية" (same screen, other locale).
 *   3. chat-mixed — Musa AI chat: the tester sends ONE fixed line
 *      ("Hello موسى، افتح Settings") then screenshots the bubble.
 *      Expects: "Hello", "موسى", "Settings" (mixed script, one pass).
 *   Frames are 1080px-max screenshots (the engine downscales to
 *   1080 anyway); keep the phone on the same build + model for all
 *   three so the numbers are comparable. Repeat each frame 3× and
 *   report the median in the device protocol (the harness records
 *   every run; the median is computed by the tester from the file).
 *
 * C-039 — accuracy measurement completed: per-frame character error
 * rate (CER, Levenshtein over the ground-truth transcript) + word
 * accuracy + a per-script summary (median elapsed ms, mean CER, mean
 * word accuracy) in the report, and a synthetic-frame generator
 * (OcrSyntheticFrames) that renders fixed Arabic / English / mixed
 * text to Bitmaps when no real screenshots exist. Synthetic frames
 * are RENDERED text (clean, system font, no noise, no rotation):
 * they measure the engine's best case, NOT real screenshots — the
 * three fixed REAL frames below remain the ground truth for the
 * device verdict, and the report marks every frame synthetic or real.
 * CER scoring itself is pure Kotlin (OcrTextScoring) and unit-tested
 * on the JVM; rendering needs android.graphics and runs on device
 * only. runSynthetic() renders, measures and recycles the bitmaps.
 *
 * HONEST LIMITS (documented, not hidden):
 *   - Peak PSS is sampled every 100 ms: a spike shorter than the
 *     sampling interval can be missed; the reported peak is a lower
 *     bound, never an over-claim.
 *   - "Expected words found" is a coarse accuracy signal (word
 *     presence, not character error rate). A CER measurement needs
 *     ground-truth transcripts per frame — a follow-up, not this file.
 *   - APK bytes are the INSTALLED apk (sourceDir); the per-ABI
 *     native-lib contribution inside it is a build-time number
 *     (C-027/C-032 owns the build) and is NOT separated here.
 *   - Timings on a hot vs cold phone differ (thermal throttling);
 *     the device protocol records battery % + charging state +
 *     whether the phone was idle 5 min before the run.
 *
 * Dependencies: none new (android.os.Debug, coroutines already used).
 * Test:       unit tests cannot run Tesseract on the JVM (native lib);
 *   the harness itself is exercised on device only. What IS unit-
 *   tested: TessDataProvisioner (the provisioning the bench depends
 *   on) + the frame list is fixed data (ids/scripts/expected words
 *   are constants, reviewed in the C-034 document).
 */

package com.musa.ai.control

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import android.util.Log
import com.musa.ai.metrics.RunContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Script of a benchmark frame (one Tesseract "ara+eng" pass covers all three). */
enum class OcrScript { ARABIC, ENGLISH, MIXED }

/**
 * One fixed benchmark frame. [capture] is the exact capture
 * instruction for the tester; [expects] are words that MUST be found
 * in the recognised text for the frame to count as accurate (word
 * presence only — not CER; see the header). [groundTruth] is the
 * frame's full transcript when one exists (synthetic frames: the
 * exact rendered text); null for real screenshots, whose full
 * transcript is not recorded — those frames are scored by [expects]
 * only, and their CER is null (never invented).
 */
data class OcrFrameSpec(
    val id: String,
    val script: OcrScript,
    val capture: String,
    val expects: List<String>,
    val groundTruth: String? = null,
    /** True for rendered frames (OcrSyntheticFrames), false for real screenshots. */
    val synthetic: Boolean = false
)

/** The fixed frame list — capture exactly these, do not substitute. */
object OcrBenchFrames {
    val FRAMES: List<OcrFrameSpec> = listOf(
        OcrFrameSpec(
            id = "settings-en",
            script = OcrScript.ENGLISH,
            capture = "Settings app home, system language ENGLISH, screenshot at 1080px max.",
            expects = listOf("Settings", "Battery")
        ),
        OcrFrameSpec(
            id = "settings-ar",
            script = OcrScript.ARABIC,
            capture = "Settings app home, system language ARABIC, screenshot at 1080px max.",
            expects = listOf("الإعدادات", "البطارية")
        ),
        OcrFrameSpec(
            id = "chat-mixed",
            script = OcrScript.MIXED,
            capture = "Musa AI chat: send the fixed line \"Hello موسى، افتح Settings\", " +
                "then screenshot the bubble at 1080px max.",
            expects = listOf("Hello", "موسى", "Settings")
        )
    )

    /** Repeat count per frame in the device protocol (median of 3). */
    const val REPEAT_COUNT: Int = 3
}

/** One frame's measurement (counts only — recognised text is never stored). */
data class OcrFrameResult(
    val frameId: String,
    val script: OcrScript,
    val elapsedMs: Long,
    val chars: Int,
    val available: Boolean,
    val error: String?,
    /** Expected word → found in recognised text. */
    val expectedFound: Map<String, Boolean>,
    /** Peak total PSS (dalvik + native) sampled during recognize(), KB. */
    val peakTotalPssKb: Int,
    /** Peak native PSS sampled during recognize(), KB. */
    val peakNativePssKb: Int,
    /**
     * Character error rate against the frame's ground truth
     * (Levenshtein distance / ground-truth length, 0.0 = perfect).
     * Null when the frame has no ground truth (real screenshots) —
     * never invented. Can exceed 1.0 when recognition inserts text.
     */
    val charErrorRate: Double? = null,
    /** Fraction of [OcrFrameSpec.expects] found (1.0 = all found). */
    val wordAccuracy: Double = 0.0
) {
    fun toLine(): String =
        "[$frameId] script=$script elapsedMs=$elapsedMs chars=$chars available=$available " +
            "error=${error ?: "-"} expectedFound=$expectedFound " +
            "peakTotalPssKb=$peakTotalPssKb peakNativePssKb=$peakNativePssKb " +
            "cer=${charErrorRate?.let { "%.3f".format(it) } ?: "-"} " +
            "wordAccuracy=${"%.3f".format(wordAccuracy)}"
}

/** One full benchmark run. */
data class OcrBenchReport(
    val engineUsed: String,
    val apkBytes: Long,
    val trainedDataBytes: Long,
    val results: List<OcrFrameResult>
) {
    fun toText(): String {
        val sb = StringBuilder()
        sb.append("OCR BENCH — engine=$engineUsed apkBytes=$apkBytes trainedDataBytes=$trainedDataBytes\n")
        for (result in results) sb.append(result.toLine()).append("\n")
        for (line in summaryLines()) sb.append(line).append("\n")
        return sb.toString()
    }

    /**
     * Per-script summary: median elapsed ms (over all runs of the
     * script), mean CER (over runs that have a CER only — real
     * frames without ground truth never contribute), mean word
     * accuracy. One line per script present in [results], plus an
     * overall line. Pure computation, unit-tested.
     */
    fun summaryLines(): List<String> {
        val lines = mutableListOf<String>()
        val byScript = results.groupBy { it.script }
        for ((script, frames) in byScript) {
            val medianMs = OcrTextScoring.medianLong(frames.map { it.elapsedMs })
            val cers = frames.mapNotNull { it.charErrorRate }
            val meanCer = if (cers.isEmpty()) null else cers.average()
            val meanWord = frames.map { it.wordAccuracy }.average()
            lines += "SUMMARY script=$script n=${frames.size} medianElapsedMs=$medianMs " +
                "meanCer=${meanCer?.let { "%.3f".format(it) } ?: "-"} " +
                "meanWordAccuracy=${"%.3f".format(meanWord)}"
        }
        if (results.isNotEmpty()) {
            val medianMs = OcrTextScoring.medianLong(results.map { it.elapsedMs })
            lines += "SUMMARY overall n=${results.size} medianElapsedMs=$medianMs"
        }
        return lines
    }
}

/**
 * Pure text scoring for OCR accuracy (no Android dependency —
 * unit-tested on the JVM). Both functions normalise whitespace
 * (trim + collapse every whitespace run to one space) before
 * comparing, so a line-break difference between the rendered text
 * and the recognised text is not counted as an error.
 */
object OcrTextScoring {

    /** Normalised form used for every comparison (never stored). */
    fun normalise(text: String): String =
        text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * Character error rate: Levenshtein distance between
     * [recognised] and [expected] (after normalisation), divided by
     * the expected length. 0.0 = perfect, 1.0 = nothing recognised
     * (empty recognised text against non-empty expected). Can exceed
     * 1.0 when recognition inserts extra characters. Both empty
     * returns 0.0; empty expected with non-empty recognised returns
     * 1.0 (there is no ground truth to be wrong against, only noise).
     */
    fun charErrorRate(recognised: String, expected: String): Double {
        val a = normalise(recognised)
        val b = normalise(expected)
        if (b.isEmpty()) return if (a.isEmpty()) 0.0 else 1.0
        if (a.isEmpty()) return 1.0
        return levenshtein(a, b).toDouble() / b.length.toDouble()
    }

    /** Fraction of [expectedWords] found in [recognised] (1.0 = all found). */
    fun wordAccuracy(recognised: String, expectedWords: List<String>): Double {
        if (expectedWords.isEmpty()) return 1.0
        val found = expectedWords.count { word ->
            recognised.contains(word, ignoreCase = true)
        }
        return found.toDouble() / expectedWords.size.toDouble()
    }

    /** Median of [values] (lower middle for even counts); 0 for empty. */
    fun medianLong(values: List<Long>): Long {
        if (values.isEmpty()) return 0L
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid]
        else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /** Classic Levenshtein edit distance (insert/delete/substitute = 1). */
    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    previous[j - 1] + cost
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}

/**
 * C-045 — per-frame medians over the repeated runs of one frame
 * (3 runs per set in the device protocol). Median, not mean: one
 * slow first run (cold Tesseract, cold page cache) must not drag
 * the reported number. [medianCer] is null when no run of the frame
 * has a CER — i.e. for every REAL frame, whose full transcript does
 * not exist; the null is printed as "-", never invented.
 */
data class OcrFrameMedians(
    val frameId: String,
    val script: OcrScript,
    val n: Int,
    val medianElapsedMs: Long,
    val medianPeakTotalPssKb: Int,
    val medianPeakNativePssKb: Int,
    /** Median CER over the runs that have one (synthetic only); null for real frames. */
    val medianCer: Double?,
    val meanWordAccuracy: Double
) {
    fun toLine(): String =
        "[$frameId] script=$script n=$n medianElapsedMs=$medianElapsedMs " +
            "medianPeakTotalPssKb=$medianPeakTotalPssKb " +
            "medianPeakNativePssKb=$medianPeakNativePssKb " +
            "medianCer=${medianCer?.let { "%.3f".format(it) } ?: "-"} " +
            "meanWordAccuracy=${"%.3f".format(meanWordAccuracy)}"
}

/**
 * C-045 — repeated-run summary (pure Kotlin, unit-tested on the
 * JVM). Groups [OcrFrameResult]s by frame id and reports the
 * median elapsed ms + median peak PSS (total + native) + median CER
 * (synthetic runs only — a real frame's CER is null and never
 * contributes) + mean word accuracy. Synthetic and real results
 * are NEVER mixed in one summary: the caller builds one section per
 * set, and the session report prints the two sections under
 * separate headers with their different meanings spelled out.
 */
object OcrRepeatedSummary {

    /** One median line per frame id, sorted by frame id. Empty in, empty out. */
    fun frameMedians(results: List<OcrFrameResult>): List<OcrFrameMedians> =
        results.groupBy { it.frameId }.entries.sortedBy { it.key }.map { (frameId, runs) ->
            val cers = runs.mapNotNull { it.charErrorRate }.sorted()
            val medianCer = when {
                cers.isEmpty() -> null
                cers.size % 2 == 1 -> cers[cers.size / 2]
                else -> (cers[cers.size / 2 - 1] + cers[cers.size / 2]) / 2.0
            }
            OcrFrameMedians(
                frameId = frameId,
                script = runs.first().script,
                n = runs.size,
                medianElapsedMs = OcrTextScoring.medianLong(runs.map { it.elapsedMs }),
                medianPeakTotalPssKb = OcrTextScoring.medianLong(
                    runs.map { it.peakTotalPssKb.toLong() }
                ).toInt(),
                medianPeakNativePssKb = OcrTextScoring.medianLong(
                    runs.map { it.peakNativePssKb.toLong() }
                ).toInt(),
                medianCer = medianCer,
                meanWordAccuracy = runs.map { it.wordAccuracy }.average()
            )
        }

    /** The median lines for one set (synthetic OR real — never both). */
    fun sectionLines(results: List<OcrFrameResult>): List<String> =
        frameMedians(results).map { it.toLine() }
}

/**
 * C-045 — one full OCR session: the synthetic set and the real set
 * measured in the same session (same device, same build, same
 * timestamp) but reported in SEPARATE sections. Synthetic frames
 * are rendered text (best case): their CER is the engine's ceiling.
 * Real screenshots have no full transcript: they are scored by
 * expected-word presence only, their CER is null, and no CER is
 * ever computed or implied for them. A session with only one set
 * run prints the other section as "not run" — an unmeasured set is
 * reported as unmeasured, never filled in from the other set.
 */
data class OcrBenchSessionReport(
    val runContext: RunContext,
    val engineUsed: String,
    val apkBytes: Long,
    val trainedDataBytes: Long,
    val syntheticResults: List<OcrFrameResult>,
    val realResults: List<OcrFrameResult>
) {
    fun toText(): String {
        val sb = StringBuilder()
        sb.append("OCR BENCH SESSION\n")
        sb.append("${runContext.toHeaderLine()}\n")
        sb.append("engine=$engineUsed apkBytes=$apkBytes trainedDataBytes=$trainedDataBytes\n")
        sb.append(
            "SYNTHETIC — rendered text, BEST CASE ONLY: a good CER here does NOT prove " +
                "good accuracy on real screenshots; a bad CER here DOES prove a real problem.\n"
        )
        if (syntheticResults.isEmpty()) {
            sb.append("SYNTHETIC: none — not run in this session.\n")
        } else {
            for (line in OcrRepeatedSummary.sectionLines(syntheticResults)) {
                sb.append(line).append("\n")
            }
        }
        sb.append(
            "REAL — real screenshots, NO full reference text: scored by expected-word " +
                "presence only. CER is null here, never invented.\n"
        )
        if (realResults.isEmpty()) {
            sb.append("REAL: none — not run in this session (no real frames supplied).\n")
        } else {
            for (line in OcrRepeatedSummary.sectionLines(realResults)) {
                sb.append(line).append("\n")
            }
        }
        return sb.toString()
    }
}

/** Result of loading the real frames from disk (see [OcrBench.loadRealFrames]). */
data class OcrRealFramesLoad(
    /** The frames found on disk (spec + bitmap each). The caller owns the Bitmaps. */
    val frames: List<Pair<OcrFrameSpec, Bitmap>>,
    /** Ids of the fixed real frames NOT found on disk — reported, never silently skipped. */
    val missingIds: List<String>
)

object OcrBench {

    /** Runs [engine] over [frames] (spec + bitmap each) and returns the report. */
    suspend fun run(
        context: Context,
        engine: OcrEngine,
        frames: List<Pair<OcrFrameSpec, Bitmap>>
    ): OcrBenchReport = coroutineScope {
        val results = mutableListOf<OcrFrameResult>()
        for ((spec, bitmap) in frames) {
            results += runOneFrame(engine, spec, bitmap)
        }
        OcrBenchReport(
            engineUsed = "tesseract-ara+eng",
            apkBytes = apkBytes(context),
            trainedDataBytes = trainedDataBytes(context),
            results = results
        )
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.runOneFrame(
        engine: OcrEngine,
        spec: OcrFrameSpec,
        bitmap: Bitmap
    ): OcrFrameResult {
        var peakTotalPssKb = 0
        var peakNativePssKb = 0
        // Peak sampler: polls PSS every 100 ms WHILE recognize() runs.
        // A spike shorter than the interval can be missed — the reported
        // peak is a lower bound (see the header). Child of the caller's
        // scope: cancelled + joined in the finally below, never leaked.
        val sampler = launch {
            while (isActive) {
                val info = Debug.MemoryInfo()
                Debug.getMemoryInfo(info)
                if (info.totalPss > peakTotalPssKb) peakTotalPssKb = info.totalPss
                if (info.nativePss > peakNativePssKb) peakNativePssKb = info.nativePss
                delay(100)
            }
        }
        val startMs = android.os.SystemClock.elapsedRealtime()
        val result: OcrResult
        try {
            result = engine.recognize(bitmap)
        } finally {
            sampler.cancel()
            sampler.join()
        }
        val elapsedMs = android.os.SystemClock.elapsedRealtime() - startMs
        val expectedFound = spec.expects.associateWith { word ->
            result.available && result.fullText.contains(word, ignoreCase = true)
        }
        val wordAccuracy = OcrTextScoring.wordAccuracy(
            if (result.available) result.fullText else "", spec.expects
        )
        val charErrorRate = spec.groundTruth?.let { truth ->
            if (result.available) OcrTextScoring.charErrorRate(result.fullText, truth) else 1.0
        }
        Log.i(
            "MusaOcrBench",
            "frame=${spec.id} elapsedMs=$elapsedMs chars=${result.fullText.length} " +
                "available=${result.available} peakTotalPssKb=$peakTotalPssKb"
        )
        return OcrFrameResult(
            frameId = spec.id,
            script = spec.script,
            elapsedMs = elapsedMs,
            chars = result.fullText.length,
            available = result.available,
            error = result.error,
            expectedFound = expectedFound,
            peakTotalPssKb = peakTotalPssKb,
            peakNativePssKb = peakNativePssKb,
            charErrorRate = charErrorRate,
            wordAccuracy = wordAccuracy
        )
    }

    /**
     * Runs the SYNTHETIC frames (rendered text, ground truth known)
     * and returns the report. Renders each frame, measures it, then
     * recycles the rendered bitmap in a finally block — the bitmaps
     * are bench-local and must never leak (~4 MB each at 1080px).
     * Device-only: rendering needs android.graphics. The caller
     * repeats this [OcrBenchFrames.REPEAT_COUNT] times and takes the
     * median from the report file, exactly like the real frames.
     */
    suspend fun runSynthetic(context: Context, engine: OcrEngine): OcrBenchReport {
        val rendered = OcrSyntheticFrames.renderAll()
        try {
            return run(context, engine, rendered)
        } finally {
            for ((_, bitmap) in rendered) {
                try {
                    bitmap.recycle()
                } catch (_: Exception) {
                    // Best-effort recycle.
                }
            }
        }
    }

    /**
     * C-045 — runs the SYNTHETIC frames [runs] times (default
     * [OcrBenchFrames.REPEAT_COUNT] = 3) and returns every single
     * run's result (3 runs × 3 frames = 9 results). The caller
     * reports the MEDIAN per frame via [OcrRepeatedSummary] — the
     * median is never computed here and no run is ever dropped.
     * Each call re-renders the frames and recycles them (see
     * [runSynthetic]); the returned results carry their CER
     * (ground truth known) and are the BEST-CASE numbers.
     */
    suspend fun runSyntheticRepeated(
        context: Context,
        engine: OcrEngine,
        runs: Int = OcrBenchFrames.REPEAT_COUNT
    ): List<OcrFrameResult> {
        require(runs > 0) { "runs must be positive." }
        val all = mutableListOf<OcrFrameResult>()
        repeat(runs) { all += runSynthetic(context, engine).results }
        return all
    }

    /**
     * C-045 — runs the supplied REAL frames [runs] times (default
     * 3) and returns every run's result. The same Bitmaps are
     * reused across runs (recognize() never consumes the caller's
     * Bitmap) and are NOT recycled here — the caller owns them.
     * Real results carry no CER (their [OcrFrameResult.charErrorRate]
     * is null); they are scored by expected-word presence only.
     */
    suspend fun runRealRepeated(
        context: Context,
        engine: OcrEngine,
        frames: List<Pair<OcrFrameSpec, Bitmap>>,
        runs: Int = OcrBenchFrames.REPEAT_COUNT
    ): List<OcrFrameResult> {
        require(runs > 0) { "runs must be positive." }
        val all = mutableListOf<OcrFrameResult>()
        repeat(runs) { all += run(context, engine, frames).results }
        return all
    }

    /**
     * C-045 — loads the fixed REAL frames from disk. The tester
     * puts the three screenshots in `filesDir/ocr_frames/` as
     * `<frame-id>.png` (settings-en.png, settings-ar.png,
     * chat-mixed.png — see the device plan in
     * council/round6/C-045_DEVICE_PROOFS_THINKING_OCR.md §8 for
     * the exact capture + transfer steps). A frame that is not on
     * disk is listed in [OcrRealFramesLoad.missingIds] and is NOT
     * measured, NOT faked, and NOT silently skipped — the session
     * report says which frames were missing. A corrupt/unreadable
     * PNG counts as missing, not as a zero. Device-only
     * (BitmapFactory); the caller owns and recycles the Bitmaps.
     */
    fun loadRealFrames(context: Context): OcrRealFramesLoad {
        val dir = File(context.filesDir, "ocr_frames")
        val found = mutableListOf<Pair<OcrFrameSpec, Bitmap>>()
        val missing = mutableListOf<String>()
        for (spec in OcrBenchFrames.FRAMES) {
            val file = File(dir, "${spec.id}.png")
            val bitmap = try {
                if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
            } catch (_: Exception) {
                null
            }
            if (bitmap != null) found += spec to bitmap else missing += spec.id
        }
        return OcrRealFramesLoad(found, missing)
    }

    /**
     * C-045 — writes a full session report (synthetic + real,
     * separate sections) to filesDir/ocr_bench_session.txt; returns
     * the file. The run context (device + app version + timestamp)
     * is part of the report, so the numbers are attributable.
     */
    suspend fun writeSessionReport(context: Context, report: OcrBenchSessionReport): File =
        withContext(Dispatchers.IO) {
            File(context.filesDir, "ocr_bench_session.txt").apply {
                writeText(report.toText())
            }
        }

    /** Installed APK size in bytes (applicationInfo.sourceDir length). */
    fun apkBytes(context: Context): Long = try {
        File(context.applicationInfo.sourceDir).length()
    } catch (_: Exception) {
        -1L
    }

    /** Total bytes of traineddata on disk (tessdata/ dir, all files). */
    fun trainedDataBytes(context: Context): Long = try {
        val dir = File(TesseractOcrEngine.tessDataDir(context), "tessdata")
        dir.listFiles()?.sumOf { it.length() } ?: 0L
    } catch (_: Exception) {
        -1L
    }

    /** Writes the report to filesDir/ocr_bench_result.txt; returns the file. */
    suspend fun writeReport(context: Context, report: OcrBenchReport): File =
        withContext(Dispatchers.IO) {
            File(context.filesDir, "ocr_bench_result.txt").apply {
                writeText(report.toText())
            }
        }
}
