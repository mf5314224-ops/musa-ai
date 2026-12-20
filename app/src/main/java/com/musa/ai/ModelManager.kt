package com.musa.ai

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads .litertlm model files into the app's private storage
 * (filesDir/models) and tracks which models are on the device.
 * Model files are never bundled in the APK.
 *
 * C-047 (Round 7) — resumable downloads, FINAL (Gemini + ChatGPT):
 * the phone's Wi-Fi stalls mid-download (proven 2026-12-07: stuck at
 * 282 MB of 347 MB for 150+ s). The old code deleted the .part file
 * whenever a download ended below 95% and restarted from zero, so a
 * stall always meant losing everything. The new code:
 * - keeps the .part file across attempts and resumes with HTTP Range;
 * - retries (up to 4 attempts) with backoff after stalls/timeouts;
 * - requires the FULL expected byte count before a file counts as
 *   complete — there is NO 95% tolerance any more (ChatGPT Fix 1:
 *   a 95%-complete file can still fail to load in LiteRT-LM);
 * - validates Content-Range start/end/total on every 206 before
 *   appending resumed data, and validates received bytes against the
 *   declared response length (ChatGPT Fix 2);
 * - handles HTTP 416 with the server's Content-Range (bytes * / TOTAL):
 *   an already-complete .part is kept and finalized, not deleted;
 * - lets CancellationException propagate instead of converting it
 *   into an ordinary failure, so the UI can show a distinct
 *   "cancelled — resume available" state (ChatGPT Fix 4);
 * - runs the blocking I/O on Dispatchers.IO (never Main).
 *
 * Integrity note (ChatGPT Fix 1, stated explicitly): the catalog
 * (ModelInfo) carries NO SHA-256 or any other checksum field for any
 * model (verified 2026-12-07 — grep over ModelCatalog.kt finds no
 * sha256/checksum), so there is no trusted hash to check a download
 * against. Integrity in this round rests on (a) requiring the full
 * server-declared byte count and (b) Content-Range validation on
 * resume. Adding a `sha256` field to ModelInfo (populated from the
 * Hugging Face API's file metadata) is recorded future hardening,
 * not part of C-047.
 */
object ModelManager {

    private const val MODELS_DIR = "models"
    private const val PART_SUFFIX = ".part"
    private const val PREFS_NAME = "musa_ai_prefs"
    private const val VERIFIED_BYTES_PREFIX = "verified_bytes_"

    /** Download attempts per download() call: 1 initial + 3 retries. */
    private const val MAX_ATTEMPTS = 4
    /** Backoff before attempts 2, 3, 4. */
    private val RETRY_BACKOFF_MS = longArrayOf(2_000L, 5_000L, 10_000L)
    private const val CONNECT_TIMEOUT_MS = 30_000
    /** A stall longer than this aborts the attempt; resume continues it. */
    private const val READ_TIMEOUT_MS = 120_000

    fun modelsDir(context: Context): File =
        File(context.filesDir, MODELS_DIR).apply { if (!exists()) mkdirs() }

    fun modelFile(context: Context, model: ModelInfo): File =
        File(modelsDir(context), model.fileName)

    /** The resumable partial file for [model] (kept across attempts). */
    fun partFile(context: Context, model: ModelInfo): File =
        File(modelsDir(context), model.fileName + PART_SUFFIX)

    /** Bytes already downloaded for [model] (0 when nothing yet). */
    fun downloadedPartBytes(context: Context, model: ModelInfo): Long {
        val part = partFile(context, model)
        return if (part.exists()) part.length() else 0L
    }

    /**
     * Bytes of the last verified-complete download of [model], persisted
     * after a successful download. The catalog size is a rounded label
     * (real Qwen3-0.6B = 347,251,840 B vs catalog 328 MiB), so a
     * truncated file could pass a check against the catalog size alone.
     */
    private fun verifiedSizeBytes(context: Context, model: ModelInfo): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(VERIFIED_BYTES_PREFIX + model.id, 0L)

    /** Expected size: the larger of the catalog size and the verified size. */
    private fun expectedSizeBytes(context: Context, model: ModelInfo): Long =
        maxOf(model.sizeBytes, verifiedSizeBytes(context, model))

    /**
     * A model counts as downloaded when the file exists and holds the FULL
     * expected byte count (C-047 final: the 95% rule is gone — a file at
     * 95–99% is NOT complete; LiteRT-LM must never be handed a truncated
     * model). A file larger than expected still counts (e.g. the catalog
     * size was later corrected downward).
     */
    fun isDownloaded(context: Context, model: ModelInfo): Boolean {
        val f = modelFile(context, model)
        return f.exists() && f.length() >= expectedSizeBytes(context, model)
    }

    fun downloadedModels(context: Context): List<ModelInfo> =
        ModelCatalog.ALL.filter { isDownloaded(context, it) }

    fun totalDownloadedBytes(context: Context): Long {
        val dir = modelsDir(context)
        return dir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    /**
     * Deletes the finished file AND any partial download: an explicit
     * delete means "remove it", not "pause it". A later download starts
     * from zero. Also clears the persisted verified size (Gemini R2):
     * stale verification metadata must not survive the file it verified.
     */
    fun deleteModel(context: Context, model: ModelInfo): Boolean {
        partFile(context, model).delete()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(VERIFIED_BYTES_PREFIX + model.id)
            .apply()
        return modelFile(context, model).delete()
    }

    /**
     * Downloads a model with progress reporting. Follows redirects (Hugging
     * Face resolve URLs return 302 to the file CDN). For gated models
     * (Gemma) an HF access token is sent as a Bearer header.
     *
     * Resumable (C-047): an existing .part file is continued with an
     * HTTP Range request; a stall or timeout retries from the .part size
     * (up to [MAX_ATTEMPTS] attempts with backoff) instead of deleting
     * everything. The .part is deleted only when the server refuses the
     * range (HTTP 416 with a smaller total) or answers 200 to a Range
     * request — never because an attempt ended early.
     *
     * Cancellation is NOT converted into an ordinary failure: a
     * [CancellationException] propagates to the caller, which shows a
     * distinct "cancelled — resume available" state. The .part is kept
     * in every case (failure, stall, cancel).
     *
     * Returns Result.success(file) or Result.failure(exception).
     */
    suspend fun download(
        context: Context,
        model: ModelInfo,
        hfToken: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val target = modelFile(context, model)
        val tmp = partFile(context, model)
        var total: Long = expectedSizeBytes(context, model)
        var lastError: Exception? = null
        var attempt = 0
        while (attempt < MAX_ATTEMPTS) {
            // Cancellation propagates (NOT converted to a failure): the
            // caller shows a distinct Cancelled state with the kept byte
            // count. Note the known limitation: a coroutine blocked in a
            // socket read only unblocks on data or the read timeout — the
            // backoff delay below is the prompt cancellation point.
            coroutineContext.ensureActive()
            if (attempt > 0) delay(RETRY_BACKOFF_MS[(attempt - 1).coerceAtMost(RETRY_BACKOFF_MS.lastIndex)])
            attempt++
            try {
                when (val r = downloadAttempt(model, hfToken, tmp, total, onProgress)) {
                    is AttemptResult.Downloaded -> if (r.total > 0) total = r.total
                    is AttemptResult.AlreadyComplete -> {
                        total = r.total
                        // The .part is already the complete file (the
                        // server answered 416: nothing left to fetch).
                        return@withContext finalizeDownload(context, model, target, tmp, total)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                // Keep the .part: the next attempt resumes from it.
            }
            val done = if (tmp.exists()) tmp.length() else 0L
            if (done > total) {
                // More bytes than the declared total: the file cannot be
                // valid — drop it rather than ever presenting it as a model.
                tmp.delete()
                return@withContext Result.failure(
                    IllegalStateException(
                        "الملف المحمّل أكبر من الحجم المتوقع (${done / 1024 / 1024} ميجا مقابل ${total / 1024 / 1024} ميجا) — قد يكون تالفاً. تم حذفه؛ أعد التحميل من البداية."
                    )
                )
            }
            if (done > 0 && done >= total) {
                return@withContext finalizeDownload(context, model, target, tmp, total)
            }
            // Incomplete: loop and retry (the .part stays for resume).
        }
        val done = if (tmp.exists()) tmp.length() else 0L
        val reason = lastError?.message ?: "توقف الاتصال"
        Result.failure(
            IllegalStateException(
                "التحميل لم يكتمل بسبب مشكلة في الاتصال. تم الاحتفاظ بالجزء الذي تم تحميله " +
                    "(${done / 1024 / 1024} / ${total / 1024 / 1024} ميجا)، ويمكنك الضغط على «إعادة المحاولة» " +
                    "لاستكمال التحميل إذا كان الملف المؤقت صالحاً. ($reason)",
                lastError
            )
        )
    }

    /**
     * Renames a complete .part to the finished file and persists the
     * verified byte count. The caller guarantees [tmp] holds the full
     * file; this re-checks before renaming so a short file can never
     * become a "downloaded" model.
     */
    private fun finalizeDownload(
        context: Context,
        model: ModelInfo,
        target: File,
        tmp: File,
        total: Long
    ): Result<File> {
        if (!tmp.exists() || tmp.length() < total) {
            return Result.failure(
                IllegalStateException(
                    "الملف المحمّل غير مكتمل (${if (tmp.exists()) tmp.length() / 1024 / 1024 else 0} / ${total / 1024 / 1024} ميجا). أعد المحاولة."
                )
            )
        }
        val expectedSha = model.sha256?.lowercase()
        if (expectedSha != null) {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            tmp.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expectedSha) {
                tmp.delete()
                return Result.failure(IllegalStateException(
                    "بصمة الملف المحمّل لا تطابق البصمة الرسمية، فتم حذفه. أعد التحميل."))
            }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            return Result.failure(
                IllegalStateException("اكتمل التحميل لكن تعذّر حفظ النموذج. أعد المحاولة.")
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(VERIFIED_BYTES_PREFIX + model.id, target.length())
            .apply()
        return Result.success(target)
    }

    /** Outcome of one [downloadAttempt] call. */
    private sealed interface AttemptResult {
        /** The attempt finished a (possibly resumed) transfer; [total] is the server-declared file size. */
        data class Downloaded(val total: Long) : AttemptResult
        /** The server answered 416 and the .part is already the complete file. */
        data class AlreadyComplete(val total: Long) : AttemptResult
    }

    /**
     * One download attempt. Resumes from the existing .part size with an
     * HTTP Range request; appends to the .part. Returns the server-declared
     * total ([AttemptResult.Downloaded]) or reports that the .part is
     * already complete ([AttemptResult.AlreadyComplete]). Throws on
     * transport/HTTP failure — the .part is always kept for the next
     * attempt, except when the server proves it stale (416 with a smaller
     * total, or 200 to a Range request).
     */
    private suspend fun downloadAttempt(
        model: ModelInfo,
        hfToken: String?,
        tmp: File,
        knownTotal: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): AttemptResult {
        var resumeFrom = if (tmp.exists()) tmp.length() else 0L
        // At most two passes: one with Range, and one from scratch when
        // the server answers 200 (ignored Range) or 416 (bad Range).
        // NOTE (ChatGPT Fix 2): there is NO pre-emptive delete of a .part
        // larger than knownTotal — the catalog size is only a label, and
        // a complete .part from a larger file version must survive until
        // the server answers (416 with its total decides).
        var pass = 0
        while (pass < 2) {
            pass++
            var connection: HttpURLConnection? = null
            try {
                val url = URL(model.url)
                connection = url.openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = true
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.setRequestProperty(
                    "User-Agent",
                    "MusaAI/1.0 (Android; on-device LLM)"
                )
                if (!hfToken.isNullOrBlank()) {
                    connection.setRequestProperty("Authorization", "Bearer ${hfToken.trim()}")
                }
                if (resumeFrom > 0) {
                    connection.setRequestProperty("Range", "bytes=$resumeFrom-")
                }
                connection.connect()
                val code = connection.responseCode
                if (code == 416) {
                    // Unsatisfied range. The server's Content-Range
                    // ("bytes */TOTAL") states the real total: when the
                    // .part already IS the complete file, keep it.
                    val serverTotal = parseUnsatisfiedRangeTotal(
                        connection.getHeaderField("Content-Range")
                    )
                    if (serverTotal != null && resumeFrom == serverTotal &&
                        tmp.exists() && tmp.length() == serverTotal
                    ) {
                        return AttemptResult.AlreadyComplete(serverTotal)
                    }
                    tmp.delete()
                    resumeFrom = 0L
                    continue
                }
                if (code == HttpURLConnection.HTTP_OK && resumeFrom > 0) {
                    // Server ignored the Range and is already sending the
                    // full body from byte 0 in THIS response: discard the
                    // stale .part and consume this body from zero instead
                    // of throwing it away and re-requesting (the old code
                    // `continue`d, so one download cost two requests and
                    // ModelManagerResumeTest.serverIgnoringRangeRestartsClean
                    // saw requestCount == 2). Falling through is safe:
                    // resumeFrom == 0 makes the write below truncate
                    // (append = false) and total = Content-Length.
                    tmp.delete()
                    resumeFrom = 0L
                }
                if (code !in 200..299) {
                    throw IllegalStateException(
                        "تعذّر تحميل النموذج (HTTP $code). تأكد من الإنترنت، ولو النموذج Gemma تأكد من توكن Hugging Face."
                    )
                }
                val contentLength = connection.contentLengthLong
                val total: Long
                if (code == HttpURLConnection.HTTP_PARTIAL) {
                    // Validate the resumed range BEFORE appending any byte:
                    // a wrong start would produce a file of the right size
                    // that is silently corrupt.
                    val range = parseContentRange(connection.getHeaderField("Content-Range"))
                        ?: throw RangeMismatchException(
                            "ردّ الخادم بنطاق استئناف غير صالح (Content-Range مفقود أو مشوّه). لم يتم إلحاق أي بيانات."
                        )
                    if (range.start != resumeFrom) {
                        throw RangeMismatchException(
                            "نطاق الاستئناف من الخادم يبدأ من ${range.start} بدلاً من $resumeFrom. لم يتم إلحاق أي بيانات."
                        )
                    }
                    if (contentLength > 0 && range.end - range.start + 1 != contentLength) {
                        throw RangeMismatchException(
                            "طول الاستجابة المعلن (${contentLength} بايت) لا يطابق نطاق Content-Range. لم يتم إلحاق أي بيانات."
                        )
                    }
                    total = range.total
                } else {
                    total = if (contentLength > 0) contentLength else knownTotal
                }
                var downloaded = resumeFrom
                var bytesReadThisAttempt = 0L
                onProgress(downloaded, total)
                connection.inputStream.use { input ->
                    FileOutputStream(tmp, /* append = */ resumeFrom > 0).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            bytesReadThisAttempt += read
                            onProgress(downloaded, total)
                        }
                        output.flush()
                    }
                }
                // Validate received bytes against the declared response
                // length: a server that declares more than it sends (or a
                // dropped connection) must fail this attempt, not silently
                // bank a short .part as progress.
                if (contentLength > 0 && bytesReadThisAttempt != contentLength) {
                    throw IllegalStateException(
                        "انقطع التحميل قبل اكتمال الاستجابة (وصل $bytesReadThisAttempt بايت من $contentLength المعلنة). سيستأنف من حيث توقف."
                    )
                }
                return AttemptResult.Downloaded(total)
            } finally {
                connection?.disconnect()
            }
        }
        // Unreachable in practice: the second pass either returns or throws.
        throw IllegalStateException("تعذّر تحميل النموذج (رفض الخادم الاستئناف).")
    }
}

/** A server response whose Content-Range does not match the requested resume point. */
class RangeMismatchException(message: String) : IllegalStateException(message)

/** Parsed Content-Range header: "bytes <start>-<end>/<total>". */
private data class ContentRange(val start: Long, val end: Long, val total: Long)

/**
 * Parses a Content-Range header, or null when it is absent, malformed,
 * or semantically impossible (negative start, end before start, end at
 * or past the total). A null result on a 206 means the range cannot be
 * verified — the caller must refuse to append.
 */
private fun parseContentRange(header: String?): ContentRange? {
    if (header.isNullOrBlank()) return null
    val value = header.trim()
    if (!value.startsWith("bytes ")) return null
    val rangeAndTotal = value.removePrefix("bytes ").trim()
    val total = rangeAndTotal.substringAfter('/', "").trim().toLongOrNull() ?: return null
    val rangePart = rangeAndTotal.substringBefore('/').trim()
    val start = rangePart.substringBefore('-').trim().toLongOrNull() ?: return null
    val end = rangePart.substringAfter('-', "").trim().toLongOrNull() ?: return null
    if (total <= 0 || start < 0 || end < start || end >= total) return null
    return ContentRange(start, end, total)
}

/**
 * Total from an unsatisfied-range response: "bytes * / <total>".
 * Returns null when the header is absent or malformed.
 */
private fun parseUnsatisfiedRangeTotal(header: String?): Long? {
    if (header.isNullOrBlank()) return null
    val value = header.trim()
    if (!value.startsWith("bytes */")) return null
    return value.removePrefix("bytes */").trim().toLongOrNull()?.takeIf { it > 0 }
}
