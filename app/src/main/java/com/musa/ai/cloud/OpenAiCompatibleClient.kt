package com.musa.ai.cloud

import com.musa.ai.GeminiHttpException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException

/**
 * OpenAI-compatible cloud client for the FREE OpenRouter and Groq
 * models in [CloudModels]. Same contract as [GeminiCloudModelClient]:
 * non-streaming one-shot REST, key passed per call and never stored
 * or logged, unknown model / blank key refused before anything is
 * sent, one retry only on a classified ServerError.
 *
 * Free-only guarantee is by construction: the registry lists only
 * OpenRouter `:free` ids (plus the `openrouter/free` router) and
 * Groq free-plan ids, and this client refuses any id outside the
 * registry — a paid id can never be sent from here.
 */
class OpenAiCompatibleCloudClient(
    private val generateFn: suspend (
        apiKey: String,
        prompt: String,
        history: List<Pair<String, String>>,
        model: CloudModel
    ) -> Result<String> = { apiKey, prompt, history, model ->
        generateHttp(apiKey, prompt, history, model)
    }
) : CloudModelClient, StoppableCloudClient {

    override fun requestStop() = disconnectActive()

    override suspend fun generate(
        apiKey: String,
        modelId: String,
        prompt: String,
        history: List<Pair<String, String>>,
        images: List<CloudImage>
    ): CloudCallOutcome {
        val startMs = System.currentTimeMillis()
        val elapsed = { System.currentTimeMillis() - startMs }
        val model = CloudModels.byId(modelId)
        if (model == null || model.provider == CloudProvider.GEMINI) {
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
                if (images.isEmpty()) generateFn(apiKey, prompt, history, model) else generateHttp(apiKey, prompt, history, model, images)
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


    /** SSE streaming: emits content deltas as they arrive. */
    fun generateStreaming(apiKey: String, modelId: String, prompt: String, history: List<Pair<String,String>>, images: List<CloudImage> = emptyList()): Flow<String> = flow {
        val model = CloudModels.byId(modelId) ?: return@flow
        if (apiKey.isBlank() || model.provider == CloudProvider.GEMINI) return@flow
        val conn = URL(endpointFor(model.provider)).openConnection() as HttpURLConnection
        activeConnection = conn
        conn.requestMethod = "POST"; conn.setRequestProperty("Content-Type","application/json")
        conn.setRequestProperty("Authorization","Bearer $apiKey"); conn.setRequestProperty("Accept","text/event-stream")
        conn.connectTimeout = 12_000; conn.readTimeout = READ_TIMEOUT_MS; conn.doOutput = true
        val body = JSONObject(buildRequestJson(model.id,prompt,history,images)).put("stream",true).toString()
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) return@flow
        conn.inputStream.bufferedReader().useLines { lines ->
            for (line in lines) { val delta = parseSseDelta(line); if (delta.isNotEmpty()) emit(delta) }
        }
    }.flowOn(Dispatchers.IO)

    companion object {
        const val MAX_ATTEMPTS = 2
        const val READ_TIMEOUT_MS = 35_000

        /** الاتصال الجاري ليقطعه requestStop فعليًا. */
        @Volatile
        private var activeConnection: HttpURLConnection? = null

        fun disconnectActive() {
            try {
                activeConnection?.disconnect()
            } catch (_: Throwable) {
            }
        }

        fun endpointFor(provider: CloudProvider): String = when (provider) {
            CloudProvider.OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions"
            CloudProvider.GROQ -> "https://api.groq.com/openai/v1/chat/completions"
            CloudProvider.GEMINI -> ""
        }

        fun buildRequestJson(
            modelId: String,
            prompt: String,
            history: List<Pair<String, String>>,
            images: List<CloudImage> = emptyList()
        ): String {
            val messages = JSONArray()
            messages.put(
                JSONObject()
                    .put("role", "system")
                    .put("content", "أنت موسى، مساعد ذكي يرد بالعربية بوضوح وإيجاز.")
            )
            for ((role, text) in history) {
                messages.put(
                    JSONObject()
                        .put("role", if (role == "user") "user" else "assistant")
                        .put("content", text)
                )
            }
            if (images.isEmpty()) {
                messages.put(JSONObject().put("role", "user").put("content", prompt))
            } else {
                val content = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
                for (image in images) {
                    content.put(JSONObject().put("type", "image_url").put("image_url",
                        JSONObject().put("url", "data:${image.mimeType};base64,${image.base64Data}")))
                }
                messages.put(JSONObject().put("role", "user").put("content", content))
            }
            return JSONObject()
                .put("model", modelId)
                .put("messages", messages)
                // Reasoning models (gpt-oss) spend tokens thinking
                // before answering; 1024 can end before any reply.
                .put("max_tokens", 2048)
                .put("temperature", 0.7)
                .toString()
        }


        fun parseSseDelta(line: String): String {
            val t = line.trim(); if (!t.startsWith("data:")) return ""
            val data = t.removePrefix("data:").trim(); if (data == "[DONE]") return ""
            return try { JSONObject(data).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content","") ?: "" } catch (e: Exception) { "" }
        }

        fun parseReply(json: String): String {
            val root = JSONObject(json)
            val choices = root.optJSONArray("choices") ?: return ""
            if (choices.length() == 0) return ""
            val message = choices.getJSONObject(0).optJSONObject("message") ?: return ""
            return message.optString("content", "").trim()
        }

        suspend fun generateHttp(
            apiKey: String,
            prompt: String,
            history: List<Pair<String, String>>,
            model: CloudModel,
            images: List<CloudImage> = emptyList()
        ): Result<String> = withContext(Dispatchers.IO) {
            try {
                val conn = URL(endpointFor(model.provider))
                    .openConnection() as HttpURLConnection
                activeConnection = conn
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "Bearer $apiKey")
                conn.connectTimeout = 12_000
                conn.readTimeout = READ_TIMEOUT_MS
                conn.doOutput = true
                conn.outputStream.use {
                    it.write(
                        buildRequestJson(model.id, prompt, history, images)
                            .toByteArray(Charsets.UTF_8)
                    )
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText() ?: ""
                conn.disconnect()
                if (code !in 200..299) {
                    val detail = body.replace(apiKey, "•••").take(200).trim()
                    return@withContext Result.failure(
                        GeminiHttpException(
                            code,
                            "خطأ من ${model.provider.displayName} (HTTP $code)" +
                                if (detail.isNotEmpty()) ": $detail" else "."
                        )
                    )
                }
                Result.success(parseReply(body))
            } catch (e: CancellationException) {
                disconnectActive()
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                if (activeConnection != null) activeConnection = null
            }
        }
    }
}
