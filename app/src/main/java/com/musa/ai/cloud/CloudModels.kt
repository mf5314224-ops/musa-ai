package com.musa.ai.cloud

import com.musa.ai.GeminiCloudClient
import com.musa.ai.GeminiHttpException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

/**
 * C-033 — Cloud model registry + Gemini cloud client (Round 4).
 *
 * Completes a path that is already proven on the device: on 2026-12-06 the
 * owner's question «كيف يمكنني طبخ البيتزا» was answered in-app via CLOUD
 * in 1717ms with the owner's key live in the app. This file only gives
 * that path a model registry, explicit error classification, and a
 * GenerationTrace record — it does not invent a new transport.
 *
 * Hard limits (do not work around them):
 * - NON-STREAMING. Cloud chat is one REST `generateContent` call
 *   (HttpURLConnection, already in the app). The whole reply arrives in
 *   a single response; there is no token stream, no partial text, and no
 *   onToken callback. Nothing here may present a cloud reply as
 *   streaming, and no fake streaming (character-by-character reveal)
 *   is implemented.
 * - NO KEYS IN CODE. The API key is entered by the owner in Settings
 *   and read from prefs only. It is passed per call, never stored,
 *   logged, or written anywhere in this file.
 * - NO NEW RUNTIME DEPENDENCIES. HttpURLConnection via the existing
 *   [GeminiCloudClient] is the only transport.
 * - ONLY CONFIRMED IDS. The registry holds exactly the three Gemini
 *   text-chat ids verified in `council/round1/models.json` as
 *   CLOUD_READY. `gemini-3.8-live` is voice-only (AUDIO modality) and
 *   is deliberately NOT a text-chat model: [CloudModels.byId] returns
 *   null for it and it never appears in the text-chat picker.
 * - This file is pure Kotlin (no Android framework calls) so every
 *   function here is unit-testable on the JVM with no network.
 */

/** One selectable cloud text-chat model. No prices, no context sizes: unknown fields stay out. */
data class CloudModel(
    val id: String,
    val displayName: String,
    val description: String
)

object CloudModels {

    /** Default cloud model — the same id [GeminiCloudClient.DEFAULT_MODEL] already used. */
    const val DEFAULT_ID = "gemini-3.5-flash-lite"

    /**
     * Voice-only Live model. Present here ONLY so the exclusion is
     * explicit and greppable: it must never be offered for text chat.
     */
    const val LIVE_MODEL_ID = "gemini-3.8-live"

    val FLASH_LITE = CloudModel(
        id = "gemini-3.5-flash-lite",
        displayName = "Gemini 3.5 Flash-Lite",
        description = "النموذج السحابي الافتراضي — أُجيب به سؤال المالك في التطبيق عبر CLOUD في 1717ms (2026-12-06)."
    )
    val FLASH_25 = CloudModel(
        id = "gemini-2.5-flash",
        displayName = "Gemini 2.5 Flash",
        description = "بديل سحابي مؤكد في سجل النماذج (CLOUD_READY) — زمنه في التطبيق غير مقاس بعد."
    )
    val FLASH_38 = CloudModel(
        id = "gemini-3.8-flash",
        displayName = "Gemini 3.8 Flash",
        description = "البديل الاحتياطي في سجل النماذج (CLOUD_READY) — زمنه في التطبيق غير مقاس بعد."
    )

    /** The complete text-chat registry: exactly the three confirmed ids, nothing else. */
    val TEXT_CHAT_MODELS: List<CloudModel> = listOf(FLASH_LITE, FLASH_25, FLASH_38)

    val DEFAULT: CloudModel get() = FLASH_LITE

    /**
     * Text-chat models offerable to the user. A cloud model is shown
     * ONLY when a key is present: with no key the list is empty, so the
     * picker shows the Settings link instead of a model that cannot run.
     */
    fun textChatModels(hasApiKey: Boolean): List<CloudModel> =
        if (hasApiKey) TEXT_CHAT_MODELS else emptyList()

    /** Null for anything outside the registry — including the voice-only Live model. */
    fun byId(id: String): CloudModel? = TEXT_CHAT_MODELS.firstOrNull { it.id == id }

    fun isTextChatModel(id: String): Boolean = byId(id) != null

    /** Shown when the user picked cloud chat but no key is stored. Never a silent local fallback. */
    const val MISSING_KEY_MESSAGE = "أدخل مفتاح Gemini في الإعدادات."
}

/**
 * One cloud failure, classified so the UI can say exactly what happened
 * instead of a generic error. [userMessage] is the full Arabic text
 * shown to the owner; it never contains a key, a prompt, or a reply.
 */
sealed class CloudError(val userMessage: String) {
    object MissingKey : CloudError(CloudModels.MISSING_KEY_MESSAGE)
    object InvalidKey : CloudError("المفتاح غير صالح — أعد إدخال مفتاح Gemini في الإعدادات.")
    object RateLimited : CloudError("وصلتَ إلى حدّ الطلبات — انتظر قليلاً ثم أعد المحاولة.")
    object ServerError : CloudError("تعذّر الوصول إلى Gemini مؤقتاً — أعد المحاولة بعد قليل.")
    object NoInternet : CloudError("لا يوجد اتصال بالإنترنت — تحقّق من الاتصال ثم أعد المحاولة.")
    object InvalidModel : CloudError("النموذج السحابي المختار غير معروف — أعد اختياره من منتقي النماذج.")
    object Unknown : CloudError("تعذّر الوصول إلى Gemini — أعد المحاولة.")
}

/** A cloud failure as an exception, for callers that use Result. Carries the classified [error]. */
class CloudFailure(val error: CloudError, message: String? = null) :
    Exception(message ?: error.userMessage)

/**
 * Pure classifier: HTTP status (when the server answered) or the
 * exception type (when it did not). Rules, exactly as specified:
 * - 401 / 403 → [CloudError.InvalidKey] (re-enter the key in Settings).
 * - 429 → [CloudError.RateLimited] (wait, then retry).
 * - 5xx → [CloudError.ServerError] (one retry, then the message).
 * - No HTTP code + UnknownHost / connection failure → [CloudError.NoInternet].
 * - No HTTP code + read timeout → [CloudError.ServerError] (transient;
 *   the server was reached but did not answer in time).
 * - Anything else → [CloudError.Unknown].
 *
 * Note: a 400 for a bad key is NOT classified as InvalidKey — Gemini
 * reports an invalid key as 401/403 on this endpoint, and a 400 here is
 * unverified, so it stays Unknown rather than telling the owner the
 * wrong fix.
 */
fun classifyCloudFailure(statusCode: Int?, cause: Throwable?): CloudError {
    val code = statusCode ?: extractHttpCode(cause)
    if (code != null) {
        return when (code) {
            401, 403 -> CloudError.InvalidKey
            429 -> CloudError.RateLimited
            in 500..599 -> CloudError.ServerError
            else -> CloudError.Unknown
        }
    }
    return when (cause) {
        is SocketTimeoutException -> CloudError.ServerError
        is UnknownHostException, is ConnectException -> CloudError.NoInternet
        is IOException -> CloudError.NoInternet
        else -> CloudError.Unknown
    }
}

/**
 * Best-effort status extraction from an exception: typed
 * [GeminiHttpException] first, then the "HTTP NNN" text the old
 * client format carries, so classification survives either shape.
 */
fun extractHttpCode(cause: Throwable?): Int? {
    if (cause is GeminiHttpException) return cause.statusCode
    val text = cause?.message ?: return null
    return Regex("""HTTP (\d{3})""").find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
}

/** Outcome of one cloud call. [elapsedMs] covers all attempts; [attempts] counts HTTP attempts. */
sealed interface CloudCallOutcome {
    val modelId: String
    val elapsedMs: Long
    val attempts: Int

    data class Success(
        val text: String,
        override val modelId: String,
        override val elapsedMs: Long,
        override val attempts: Int
    ) : CloudCallOutcome

    data class Failure(
        val error: CloudError,
        override val modelId: String,
        override val elapsedMs: Long,
        override val attempts: Int
    ) : CloudCallOutcome
}

/**
 * One-shot cloud generation. Implementations must NOT stream: the
 * reply arrives whole, and [CloudCallOutcome.Success.text] is the
 * complete reply (possibly empty when the server returns no parts).
 */
interface CloudModelClient {
    suspend fun generate(
        apiKey: String,
        modelId: String,
        prompt: String,
        history: List<Pair<String, String>>
    ): CloudCallOutcome
}

/**
 * Gemini implementation of [CloudModelClient], wrapping the existing
 * [GeminiCloudClient] (REST generateContent, HttpURLConnection).
 * Guards, in order: unknown model id → [CloudError.InvalidModel]
 * (0 attempts, nothing sent); blank key → [CloudError.MissingKey]
 * (0 attempts); otherwise up to [MAX_ATTEMPTS] HTTP attempts, retrying
 * ONLY a [CloudError.ServerError] once, then returning the failure.
 * C-038: a read timeout is a ServerError (the server was reached
 * but did not answer within GeminiCloudClient.READ_TIMEOUT_MS =
 * 35s), so it IS the retried case — worst case for one turn is
 * ~70s of reads + connect timeouts, bounded by design.
 * Every outcome carries model id + elapsed ms + attempt count so the
 * caller can record the call in GenerationTrace (source=CLOUD).
 *
 * [generateFn] is injectable so unit tests can simulate 401 / 429 /
 * 5xx / offline without any network. Production passes the real
 * [GeminiCloudClient.generate]. Cancellation is never swallowed: a
 * [CancellationException] is rethrown, not classified.
 */
class GeminiCloudModelClient(
    private val generateFn: suspend (
        apiKey: String,
        prompt: String,
        history: List<Pair<String, String>>,
        model: String
    ) -> Result<String> = { apiKey, prompt, history, model ->
        GeminiCloudClient.generate(apiKey, prompt, history, model)
    }
) : CloudModelClient {

    override suspend fun generate(
        apiKey: String,
        modelId: String,
        prompt: String,
        history: List<Pair<String, String>>
    ): CloudCallOutcome {
        val startMs = System.currentTimeMillis()
        val elapsed = { System.currentTimeMillis() - startMs }
        if (CloudModels.byId(modelId) == null) {
            return CloudCallOutcome.Failure(CloudError.InvalidModel, modelId, elapsed(), 0)
        }
        if (apiKey.isBlank()) {
            return CloudCallOutcome.Failure(CloudError.MissingKey, modelId, elapsed(), 0)
        }
        var attempts = 0
        var lastError: CloudError = CloudError.Unknown
        while (attempts < MAX_ATTEMPTS) {
            attempts++
            val result = try {
                generateFn(apiKey, prompt, history, modelId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure<String>(e)
            }
            result.onSuccess { text ->
                return CloudCallOutcome.Success(text, modelId, elapsed(), attempts)
            }
            lastError = classifyCloudFailure(null, result.exceptionOrNull())
            if (lastError != CloudError.ServerError || attempts >= MAX_ATTEMPTS) break
        }
        return CloudCallOutcome.Failure(lastError, modelId, elapsed(), attempts)
    }

    companion object {
        /** One initial attempt + one retry, and only for a 5xx / timeout. */
        const val MAX_ATTEMPTS = 2
    }
}
