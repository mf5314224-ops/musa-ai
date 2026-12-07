/*
 * C-034 — TessDataProvisioner: traineddata provisioning for Tesseract OCR
 * C-039 — atomic-rename hardening (Gemini Round 4 verdict, parent-verified)
 * ============================================================================
 * Item:        C-034 (OCR measurement; decides the C-029 open question),
 *              C-039 (OCR measurement on device)
 * Title:       TessDataProvisioner — bundle ara+eng traineddata in assets,
 *              copy to getFilesDir()/tesseract/tessdata on first use
 * Path:        app/src/main/java/com/musa/ai/control/TessDataProvisioner.kt
 * Problem:     TesseractOcrEngine needs ara.traineddata + eng.traineddata
 *              in <filesDir>/tesseract/tessdata/ before OCR can run, and
 *              C-029 left "bundle in the APK vs download at runtime"
 *              undecided — so OCR could be entirely unavailable on a
 *              fresh install with no error anyone could act on.
 *
 * DECISION (C-034, 2026-12-06): BUNDLE in assets, copy on first use.
 *   - app/src/main/assets/tessdata/ara.traineddata +
 *     app/src/main/assets/tessdata/eng.traineddata (tessdata_fast),
 *     copied once to getFilesDir()/tesseract/tessdata/ by
 *     ensureInstalled() (no-op when already present).
 *   - Why bundle, not download: OCR is fully on-device by design (no
 *     network for recognition); a runtime download would make the
 *     first OCR depend on connectivity + a download failure mode +
 *     storage permission questions, for files totalling only ~5.5 MB.
 *     The README's download recommendation is for "multiple files";
 *     two small files are cheaper bundled. The APK grows by the same
 *     ~5.5 MB (plus the native libs C-027 measures at build time);
 *     the private-dir copy is a second copy on disk — that is the
 *     price of Tesseract needing a real filesystem path (assets are
 *     not files), and it is paid once.
 *   - Why copy, not read from assets: TessBaseAPI.init(dataPath, lang)
 *     takes a directory path, not streams; assets are compressed
 *     inside the APK and have no filesystem path.
 *
 * SIZES (MEASURED 2026-12-06, C-039 — real files in assets, not
 * estimates; downloaded from the official tessdata_fast source,
 * https://github.com/tesseract-ocr/tessdata_fast/raw/main/):
 *   - ara.traineddata: 1,432,056 bytes (1.43 MB decimal)
 *     sha256 e3206d3dc87fd50c24a0fb9f01838615911d25168f4e64415244b67d2bb3e729
 *   - eng.traineddata: 4,113,088 bytes (4.11 MB decimal)
 *     sha256 7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2
 *   - Total: 5,545,144 bytes (5.55 MB decimal) in the APK, and the
 *     same again in the private dir after the first-use copy.
 *   - Both files start with the traineddata container header
 *     (first 4 bytes little-endian 0x18 = 24 entries) — checked
 *     after download; they are genuine traineddata, not placeholders.
 *   - The code NEVER hardcodes an expected byte count. A copy is
 *     verified by comparing the destination length to the bytes
 *     actually copied, and a pre-existing file is verified by
 *     comparing its length to the asset's length (C-039, see below).
 *   - For contrast: tessdata_best ara is 12.6 MB and eng 15.4 MB —
 *     NOT used; fast is the decision unless the device measurement
 *     (OcrBench) proves its Arabic accuracy insufficient.
 *
 * C-039 HARDENING (Gemini Round 4 code verdict, parent-verified
 * against this file before C-039 — all three items were real):
 *   1. NON-ATOMIC FALLBACK DELETED. The old code wrote to
 *      "<lang>.traineddata.tmp", called tmp.renameTo(dest), and —
 *      when renameTo() returned false — fell back to copying the
 *      temp file DIRECTLY onto dest. That fallback is a non-atomic
 *      write: a crash or kill mid-copy leaves a partial dest file,
 *      and (see item 3) the old existence check would then trust
 *      it forever. The fallback is DELETED entirely: if renameTo()
 *      fails, ensureInstalled() reports a per-language failure
 *      ("atomic rename failed ... destination left untouched"),
 *      deletes the temp file, leaves any existing dest untouched,
 *      and the caller retries later. A failure is an error, never
 *      a silent partial write. (grep check: no write to dest
 *      except through renameTo() remains in this file.)
 *   2. MUTEX AROUND ensureInstalled(). Two concurrent first-use
 *      calls could previously copy the same language twice and
 *      race on the same .tmp file. The suspend Context overload
 *      is now guarded by a kotlinx.coroutines Mutex
 *      (installMutex.withLock), and the synchronous pure core is
 *      guarded by a JVM monitor (coreLock + synchronized), so
 *      direct JVM callers are serialised too. The two locks are
 *      always taken in the same order (Mutex, then monitor) and
 *      never the reverse, so they cannot deadlock each other.
 *   3. EXISTENCE CHECK VERIFIES THE FILE. The old check
 *      `dest.exists() && dest.length() > 0` trusted ANY non-empty
 *      file — a truncated dest (length > 0) left by an interrupted
 *      copy would never be recopied. The check now takes an
 *      optional asset-length provider: when the asset's length is
 *      known (the Context overload counts the asset's bytes), a
 *      pre-existing dest counts as present ONLY when its length
 *      equals the asset's length; a mismatch is recopied through
 *      the same atomic tmp+rename path. When the length is unknown
 *      (provider absent, or it returns <= 0), the check falls back
 *      to the old length > 0 rule — documented as best-effort, not
 *      as a guarantee. status() is still a cheap existence-only
 *      check (it has no asset access); ensureInstalled() is the
 *      verifying path.
 *   A stale .tmp left by a crashed earlier copy is deleted before
 *   each language's copy attempt, and the temp file is deleted on
 *   every failure path (copy error, rename failure, verification
 *   failure) — no failure leaves a .tmp behind.
 *
 * C-046 (Round 6): assetByteCount() no longer decompresses the full
 *   file to count its bytes. With `androidResources { noCompress +=
 *   "traineddata" }` in app/build.gradle.kts (snippet in
 *   council/round6/C-046_DEVICE_PROOFS_FGS_CAPTURE.md §7 — the
 *   gradle file itself is owned by another Round 6 item), the assets
 *   are stored uncompressed and AssetManager.openFd(assetPath).length
 *   returns the exact byte count in < 1 ms instead of streaming
 *   ~5.55 MB (~100 ms per call). The streaming count is KEPT as a
 *   fallback for the state before the noCompress change lands
 *   (openFd throws for a compressed asset), so the check is correct
 *   in both states and never fails a valid install.
 *
 * Dependencies: none new (java.io, Android assets, kotlinx-coroutines
 *   Mutex — already a project dependency). No network.
 * Integration: call OcrEngineFactory.ensureTrainedData(context) once
 *   before the first recognize() (it delegates here). recognize()
 *   itself does NOT provision — it is a per-frame hot path and
 *   provisioning does file IO.
 * Test:       TessDataProvisionerTest (JVM, no Android): missing dir
 *   → status lists ara+eng missing; ensureInstalled copies from fake
 *   assets, second call is a no-op (alreadyPresent); a short/partial
 *   file is recopied; a missing asset is reported per-language, not
 *   as a crash; an interrupted copy leaves neither a partial dest
 *   nor a .tmp; a dest whose length mismatches the asset length is
 *   recopied, a dest whose length matches is kept without opening
 *   the asset; a stale .tmp is removed; concurrent calls all
 *   succeed with a correct final file. The pure core takes an
 *   asset-opener lambda + a plain File dir, so it runs on the JVM;
 *   the Context overload is a thin wrapper over it.
 * Security:  files land in the app-private dir (no other app reads
 *   them); assets are read-only; a temp file + rename makes a partial
 *   copy invisible to the engine (it only ever sees complete files).
 */

package com.musa.ai.control

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Result of one provisioning run. [failed] maps language → reason;
 * empty means every requested language is present afterwards.
 */
data class TessDataInstallResult(
    val copied: List<String>,
    val alreadyPresent: List<String>,
    val failed: Map<String, String>,
    val bytesCopied: Long
) {
    /** True when nothing failed (every language present afterwards). */
    val success: Boolean get() = failed.isEmpty()
}

/** Which traineddata files are present in [tessDataDir]/tessdata/. */
data class TessDataStatus(
    val present: List<String>,
    val missing: List<String>
) {
    /** True when every requested language is present. */
    val ready: Boolean get() = missing.isEmpty()
}

object TessDataProvisioner {

    /** Assets subfolder holding the .traineddata files. */
    const val ASSET_DIR: String = "tessdata"

    /** Languages provisioned (Tesseract "ara+eng", one pass, both scripts). */
    val LANGUAGES: List<String> = listOf("ara", "eng")

    /**
     * Guards the suspend Context overload: two concurrent first-use
     * calls must not copy the same language twice or share one .tmp
     * file (C-039 item 2). Always taken before [coreLock], never
     * after — the two locks cannot deadlock each other.
     */
    private val installMutex = Mutex()

    /** Guards the synchronous pure core for direct JVM callers. */
    private val coreLock = Any()

    /** Where TesseractOcrEngine looks for <lang>.traineddata. */
    fun tessDataDirFor(filesDir: File): File = File(filesDir, "tesseract")

    /**
     * Cheap existence-only check: a language counts as present when
     * its file exists with length > 0. This does NOT verify the file
     * is complete — a truncated file with length > 0 passes here.
     * [ensureInstalled] is the verifying path (it compares the
     * destination length against the asset's length when known).
     */
    fun status(tessDataDir: File, languages: List<String> = LANGUAGES): TessDataStatus {
        val present = mutableListOf<String>()
        val missing = mutableListOf<String>()
        for (lang in languages) {
            val file = File(tessDataDir, "tessdata/$lang.traineddata")
            if (file.exists() && file.length() > 0) present += lang else missing += lang
        }
        return TessDataStatus(present, missing)
    }

    /**
     * Pure core (JVM-testable): copies each missing language from
     * [assetOpener] (asset path "$ASSET_DIR/<lang>.traineddata" →
     * stream, null when the asset is absent) into
     * [tessDataDir]/tessdata/<lang>.traineddata.
     *
     * Atomicity (C-039 item 1): every copy goes through
     * "<lang>.traineddata.tmp" + renameTo(). If renameTo() fails,
     * the language is reported as failed, the temp file is deleted,
     * and the destination is left untouched — there is NO direct
     * fallback copy onto dest, so no failure can leave a partial
     * dest file behind.
     *
     * Verification (C-039 item 3): a pre-existing dest counts as
     * present only when [assetLength] (when supplied) reports the
     * asset's byte count and dest.length() equals it; a mismatch is
     * recopied through the same atomic path. When [assetLength] is
     * null or returns <= 0 (length unknown), a non-empty dest is
     * accepted as present — best-effort, documented in [status].
     * A fresh copy is verified by length (destination length ==
     * bytes copied) — no hardcoded expected sizes anywhere.
     *
     * Concurrency (C-039 item 2): serialised by [coreLock], so two
     * threads calling this core directly cannot share one .tmp file.
     *
     * @param assetLength optional asset byte-count provider
     *   (asset path → byte count, <= 0 when unknown). It is only
     *   consulted for a language whose dest file already exists
     *   with length > 0, so a first install costs no extra read.
     */
    fun ensureInstalled(
        assetOpener: (assetPath: String) -> InputStream?,
        tessDataDir: File,
        languages: List<String> = LANGUAGES,
        assetLength: ((assetPath: String) -> Long)? = null
    ): TessDataInstallResult {
        synchronized(coreLock) {
            val copied = mutableListOf<String>()
            val alreadyPresent = mutableListOf<String>()
            val failed = mutableMapOf<String, String>()
            var bytesCopied = 0L
            val targetDir = File(tessDataDir, "tessdata")
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                for (lang in languages) failed[lang] = "cannot create ${targetDir.absolutePath}"
                return TessDataInstallResult(copied, alreadyPresent, failed, bytesCopied)
            }
            for (lang in languages) {
                val dest = File(targetDir, "$lang.traineddata")
                val assetPath = "$ASSET_DIR/$lang.traineddata"
                if (isDestUsable(dest, assetPath, assetLength)) {
                    alreadyPresent += lang
                    continue
                }
                val stream = try {
                    assetOpener(assetPath)
                } catch (e: Exception) {
                    null
                }
                if (stream == null) {
                    failed[lang] = "asset missing: $assetPath"
                    continue
                }
                val tmp = File(targetDir, "$lang.traineddata.tmp")
                try {
                    // A stale .tmp from a crashed earlier copy must
                    // not survive this run, whatever happens below.
                    try {
                        tmp.delete()
                    } catch (_: Exception) {
                    }
                    val bytes = stream.use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (!tmp.renameTo(dest)) {
                        // C-039: NO direct-copy fallback. A failed
                        // rename is a per-language failure; the
                        // destination is left untouched and the
                        // caller retries later.
                        failed[lang] =
                            "atomic rename failed: could not move ${tmp.name} " +
                                "to ${dest.name}; destination left untouched"
                        try {
                            tmp.delete()
                        } catch (_: Exception) {
                        }
                        continue
                    }
                    if (dest.exists() && dest.length() == bytes) {
                        copied += lang
                        bytesCopied += bytes
                    } else {
                        failed[lang] =
                            "copy verification failed: dest=${dest.length()} bytes, copied=$bytes bytes"
                        try {
                            dest.delete()
                        } catch (_: Exception) {
                        }
                        try {
                            tmp.delete()
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: Exception) {
                    failed[lang] = "copy failed: ${e.message}"
                    try {
                        tmp.delete()
                    } catch (_: Exception) {
                    }
                    // dest can only be an unusable file here (a usable
                    // dest skips the copy entirely), so removing it
                    // cannot destroy good data; it only clears a
                    // partial file a failed rename may have left.
                    try {
                        dest.delete()
                    } catch (_: Exception) {
                    }
                }
            }
            return TessDataInstallResult(copied, alreadyPresent, failed, bytesCopied)
        }
    }

    /**
     * True when [dest] may be kept without copying. A missing or
     * zero-length file is never usable. When [assetLength] knows the
     * asset's byte count (> 0), usability requires an exact length
     * match — a truncated dest (length > 0 but short) is recopied
     * instead of trusted (C-039 item 3). When the length is unknown,
     * any non-empty file is accepted (best-effort; see [status]).
     */
    private fun isDestUsable(
        dest: File,
        assetPath: String,
        assetLength: ((assetPath: String) -> Long)?
    ): Boolean {
        if (!dest.exists() || dest.length() == 0L) return false
        if (assetLength == null) return true
        val expected = try {
            assetLength(assetPath)
        } catch (_: Exception) {
            -1L
        }
        if (expected <= 0L) return true
        return dest.length() == expected
    }

    /**
     * Context overload: assets opener + the app's private tessdata
     * dir, serialised by [installMutex] (C-039 item 2). The
     * asset-length provider reads the asset's length from its file
     * descriptor (C-046: < 1 ms once the noCompress gradle change
     * lands; it streams the file once as a fallback while the asset
     * is still compressed). It runs only for a language whose dest
     * already exists, so a first install costs no extra read and a
     * repeat call costs one cheap length lookup per language.
     */
    suspend fun ensureInstalled(context: Context): TessDataInstallResult =
        withContext(Dispatchers.IO) {
            installMutex.withLock {
                ensureInstalled(
                    assetOpener = { assetPath ->
                        try {
                            context.assets.open(assetPath)
                        } catch (_: Exception) {
                            null
                        }
                    },
                    tessDataDir = TesseractOcrEngine.tessDataDir(context),
                    assetLength = { assetPath -> assetByteCount(context, assetPath) }
                )
            }
        }

    /**
     * C-046 — byte count of an asset WITHOUT decompressing it.
     * With `androidResources { noCompress += "traineddata" }` in
     * app/build.gradle.kts the asset is stored uncompressed in the
     * APK, so [android.content.res.AssetManager.openFd] returns a
     * descriptor whose [android.content.res.AssetFileDescriptor.length]
     * is the exact byte count — under 1 ms, no I/O of the 5.55 MB
     * total. The old implementation streamed and counted the whole
     * file (~100 ms per call, on every repeat ensureInstalled()).
     * Fallback: openFd throws when the asset is still compressed
     * (the noCompress change has not landed yet, or an older APK),
     * so a failure falls through to the old streaming count — the
     * check stays correct in both states and never fails a valid
     * install. Returns -1 only when the asset cannot be read at all.
     */
    private fun assetByteCount(context: Context, assetPath: String): Long {
        try {
            context.assets.openFd(assetPath).use { fd ->
                val length = fd.length
                if (length > 0) return length
            }
        } catch (_: Exception) {
            // Compressed asset (noCompress not applied yet) — fall
            // through to the streaming count below.
        }
        return try {
            context.assets.open(assetPath).use { input ->
                val sink = CountingOutputStream()
                input.copyTo(sink)
                sink.count
            }
        } catch (_: Exception) {
            -1L
        }
    }

    /** An OutputStream that counts bytes and discards them. */
    private class CountingOutputStream : OutputStream() {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            count += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            count += len
        }
    }
}
