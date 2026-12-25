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
        images: List<CloudImage>,
        webTools: Set<String>,
        phoneTaskHandler: com.musa.ai.connectors.PhoneTaskHandler?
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
                if (images.isEmpty() && webTools.isEmpty()) generateFn(apiKey, prompt, history, model) else generateHttp(apiKey, prompt, history, model, images, webTools, phoneTaskHandler)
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
            images: List<CloudImage> = emptyList(),
            webTools: Set<String> = emptySet()
        ): String = buildRequestBody(modelId, prompt, history, images, webTools).toString()

        /**
         * When [webTools] is non-empty the model itself decides
         * whether to call get_weather / search_wikipedia
         * (tools/tool_calls) — any phrasing, no regex routing.
         */
        fun buildRequestBody(
            modelId: String,
            prompt: String,
            history: List<Pair<String, String>>,
            images: List<CloudImage> = emptyList(),
            webTools: Set<String> = emptySet()
        ): JSONObject {
            val messages = JSONArray()
            messages.put(
                JSONObject()
                    .put("role", "system")
                    .put("content", com.musa.ai.CLOUD_SYSTEM_PROMPT)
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
            val body = JSONObject()
                .put("model", modelId)
                .put("messages", messages)
                // Reasoning models (gpt-oss) spend tokens thinking
                // before answering; 1024 can end before any reply.
                .put("max_tokens", 2048)
                .put("temperature", 0.7)
            val defs = com.musa.ai.connectors.ModelTools.defs(webTools)
            if (defs.isNotEmpty()) {
                val tools = JSONArray()
                for (def in defs) {
                    val properties = JSONObject()
                    val required = JSONArray()
                    for (param in def.params) {
                        val prop = JSONObject()
                            .put("type", "string")
                            .put("description", param.description)
                        param.enumValues?.let { values ->
                            val enumArray = JSONArray()
                            values.forEach { enumArray.put(it) }
                            prop.put("enum", enumArray)
                        }
                        properties.put(param.name, prop)
                        if (param.required) required.put(param.name)
                    }
                    tools.put(
                        JSONObject()
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", def.name)
                                    .put("description", def.description)
                                    .put(
                                        "parameters",
                                        JSONObject()
                                            .put("type", "object")
                                            .put("properties", properties)
                                            .put("required", required)
                                    )
                            )
                    )
                }
                body.put("tools", tools).put("tool_choice", "auto")
            }
            return body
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

        /** One model-requested tool call from a chat-completions reply. */
        data class ToolCall(
            val id: String,
            val name: String,
            val args: Map<String, String> = emptyMap()
        ) {
            val argument: String
                get() = com.musa.ai.connectors.ModelTools.def(name)
                    ?.let { args[it.paramName] } ?: args.values.firstOrNull() ?: ""
        }

        fun parseToolCalls(json: String): List<ToolCall> {
            val choices = JSONObject(json).optJSONArray("choices") ?: return emptyList()
            if (choices.length() == 0) return emptyList()
            val message = choices.getJSONObject(0).optJSONObject("message")
                ?: return emptyList()
            val toolCalls = message.optJSONArray("tool_calls") ?: return emptyList()
            val calls = mutableListOf<ToolCall>()
            for (i in 0 until toolCalls.length()) {
                val call = toolCalls.getJSONObject(i)
                val fn = call.optJSONObject("function") ?: continue
                val name = fn.optString("name", "")
                if (name.isEmpty()) continue
                val argsRaw = fn.optString("arguments", "")
                val argsJson = runCatching { JSONObject(argsRaw) }.getOrNull()
                val args = mutableMapOf<String, String>()
                if (argsJson != null) {
                    argsJson.keys().forEach { key ->
                        args[key] = argsJson.optString(key, "")
                    }
                } else if (argsRaw.isNotBlank()) {
                    // Non-JSON arguments: keep as the primary argument.
                    val def = com.musa.ai.connectors.ModelTools.def(name)
                    if (def != null) args[def.paramName] = argsRaw.trim()
                }
                calls.add(ToolCall(call.optString("id", "call_$i"), name, args))
            }
            return calls
        }

        /** Assistant message echoed back verbatim with its tool_calls. */
        fun assistantMessageOf(json: String): JSONObject? {
            val choices = JSONObject(json).optJSONArray("choices") ?: return null
            if (choices.length() == 0) return null
            return choices.getJSONObject(0).optJSONObject("message")
        }

        fun toolResultMessage(callId: String, result: String): JSONObject =
            JSONObject()
                .put("role", "tool")
                .put("tool_call_id", callId)
                .put("content", result)

        suspend fun generateHttp(
            apiKey: String,
            prompt: String,
            history: List<Pair<String, String>>,
            model: CloudModel,
            images: List<CloudImage> = emptyList(),
            webTools: Set<String> = emptySet(),
            phoneTaskHandler: com.musa.ai.connectors.PhoneTaskHandler? = null
        ): Result<String> = withContext(Dispatchers.IO) {
            try {
                val body = buildRequestBody(model.id, prompt, history, images, webTools)
                var reply = try {
                    postChatCompletions(apiKey, model, body)
                } catch (e: GeminiHttpException) {
                    // Some free models reject tools (HTTP 400): chat
                    // must not break — retry once plain.
                    if (e.statusCode == 400 && webTools.isNotEmpty()) {
                        return@withContext Result.success(
                            parseReply(
                                postChatCompletions(
                                    apiKey, model,
                                    buildRequestBody(model.id, prompt, history, images, emptySet())
                                )
                            )
                        )
                    }
                    throw e
                }
                // Model-driven tool loop, at most MAX_TOOL_ROUNDS.
                // One PhoneTaskGuard per user message caps
                // run_phone_task at one call; denial / awaiting
                // approval ends the loop immediately.
                val guard = com.musa.ai.connectors.PhoneTaskGuard()
                var rounds = 0
                while (rounds < com.musa.ai.connectors.ModelTools.MAX_TOOL_ROUNDS) {
                    val calls = parseToolCalls(reply)
                    if (calls.isEmpty()) break
                    rounds++
                    val messages = body.getJSONArray("messages")
                    assistantMessageOf(reply)?.let { messages.put(it) }
                    for (call in calls) {
                        val outcome = com.musa.ai.connectors.ModelTools
                            .execute(call.name, call.args, guard, phoneTaskHandler)
                        if (outcome.endLoop) {
                            return@withContext Result.success(
                                outcome.userText ?: outcome.resultText
                            )
                        }
                        messages.put(toolResultMessage(call.id, outcome.resultText))
                    }
                    if (rounds >= com.musa.ai.connectors.ModelTools.MAX_TOOL_ROUNDS) {
                        body.put("tool_choice", "none")
                    }
                    reply = postChatCompletions(apiKey, model, body)
                }
                Result.success(parseReply(reply))
            } catch (e: CancellationException) {
                disconnectActive()
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        /** One POST to chat/completions; throws on HTTP error. */
        private fun postChatCompletions(
            apiKey: String,
            model: CloudModel,
            body: JSONObject
        ): String {
            val conn = URL(endpointFor(model.provider))
                .openConnection() as HttpURLConnection
            activeConnection = conn
            try {
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Authorization", "Bearer $apiKey")
                conn.connectTimeout = 12_000
                conn.readTimeout = READ_TIMEOUT_MS
                conn.doOutput = true
                conn.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
                val code = conn.responseCode
                val responseBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText() ?: ""
                if (code !in 200..299) {
                    val detail = responseBody.replace(apiKey, "•••").take(200).trim()
                    throw GeminiHttpException(
                        code,
                        "خطأ من ${model.provider.displayName} (HTTP $code)" +
                            if (detail.isNotEmpty()) ": $detail" else "."
                    )
                }
                return responseBody
            } finally {
                conn.disconnect()
                if (activeConnection === conn) activeConnection = null
            }
        }
    }
}
