package com.musa.ai

import android.content.Context
import kotlinx.coroutines.isActive
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads .litertlm model files into the app's private storage
 * (filesDir/models) and tracks which models are on the device.
 * Model files are never bundled in the APK.
 */
object ModelManager {

    private const val MODELS_DIR = "models"

    fun modelsDir(context: Context): File =
        File(context.filesDir, MODELS_DIR).apply { if (!exists()) mkdirs() }

    fun modelFile(context: Context, model: ModelInfo): File =
        File(modelsDir(context), model.fileName)

    /** A model counts as downloaded when the file exists and is at least 95% of the expected size. */
    fun isDownloaded(context: Context, model: ModelInfo): Boolean {
        val f = modelFile(context, model)
        return f.exists() && f.length() >= (model.sizeBytes * 95 / 100)
    }

    fun downloadedModels(context: Context): List<ModelInfo> =
        ModelCatalog.ALL.filter { isDownloaded(context, it) }

    fun totalDownloadedBytes(context: Context): Long {
        val dir = modelsDir(context)
        return dir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun deleteModel(context: Context, model: ModelInfo): Boolean =
        modelFile(context, model).delete()

    /**
     * Downloads a model with progress reporting. Follows redirects (Hugging
     * Face resolve URLs return 302 to the file CDN). For gated models
     * (Gemma) an HF access token is sent as a Bearer header.
     * Returns Result.success(file) or Result.failure(exception).
     */
    suspend fun download(
        context: Context,
        model: ModelInfo,
        hfToken: String?,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> {
        return try {
            val target = modelFile(context, model)
            val tmp = File(modelsDir(context), model.fileName + ".part")
            var downloaded: Long = 0
            var total: Long = model.sizeBytes
            var connection: HttpURLConnection? = null
            try {
                val url = URL(model.url)
                connection = url.openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 30_000
                connection.readTimeout = 60_000
                connection.setRequestProperty(
                    "User-Agent",
                    "MusaAI/1.0 (Android; on-device LLM)"
                )
                if (!hfToken.isNullOrBlank()) {
                    connection.setRequestProperty("Authorization", "Bearer ${hfToken.trim()}")
                }
                connection.connect()
                val code = connection.responseCode
                if (code !in 200..299) {
                    return Result.failure(
                        IllegalStateException("تعذّر تحميل النموذج (HTTP $code). تأكد من الإنترنت، ولو النموذج Gemma تأكد من توكن Hugging Face.")
                    )
                }
                val contentLength = connection.contentLengthLong
                if (contentLength > 0) total = contentLength
                connection.inputStream.use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            if (!coroutineContext.isActive) {
                                return Result.failure(
                                    IllegalStateException("تم إلغاء التحميل")
                                )
                            }
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                        output.flush()
                    }
                }
            } finally {
                connection?.disconnect()
            }
            if (downloaded < model.sizeBytes * 95 / 100) {
                tmp.delete()
                return Result.failure(
                    IllegalStateException("التحميل غير مكتمل (${downloaded / 1024 / 1024} ميجا من ${model.sizeLabel}). أعد المحاولة.")
                )
            }
            if (target.exists()) target.delete()
            tmp.renameTo(target)
            Result.success(target)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
