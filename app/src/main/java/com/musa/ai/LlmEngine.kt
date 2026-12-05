package com.musa.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** NPU is used only as an automatic fallback (GPU → NPU → CPU); it is not a user-facing choice. */
enum class BackendChoice { AUTO_GPU, CPU_ONLY, NPU }

/** The assistant's identity, in Egyptian Arabic. */
const val SYSTEM_PROMPT =
    "أنت موسى، مساعد ذكي يعمل بالكامل على هاتف المستخدم نفسه بدون إنترنت. " +
        "أجب بالعربية المصرية المبسطة، باختصار ووضوح. " +
        "أجب عن الأسئلة العامة والمعرفية من معرفتك مباشرة — أنت تعرف الإجابات العامة مثل عواصم الدول والحقائق المشهورة، فلا تقل أبداً أنك تحتاج إلى أداة بحث أو أنك لا تملك أدوات. " +
        "لو السؤال يحتاج حسابات استخدم أداة الحساب المتاحة لك. " +
        "لو مش متأكد من إجابة قل ذلك بصراحة ولا تخترع معلومات."

data class GenStats(val elapsedMs: Long, val chars: Int)

/**
 * Wraps Google's LiteRT-LM engine (on-device) and, as an optional hybrid
 * fallback, the Gemini cloud API (free tier) for hard questions.
 */
class LlmEngine(private val context: Context) {

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var loadedModelId: String? = null

    fun isLoaded(modelId: String): Boolean = engine != null && loadedModelId == modelId

    @OptIn(ExperimentalApi::class)
    suspend fun load(model: ModelInfo, backendChoice: BackendChoice): Result<Unit> =
        withContext(Dispatchers.Default) {
            try {
                unload()
                val modelFile = ModelManager.modelFile(context, model)
                if (!modelFile.exists()) {
                    return@withContext Result.failure(
                        IllegalStateException("ملف النموذج غير موجود. حمّله أولاً من شاشة النماذج.")
                    )
                }
                val backend = when (backendChoice) {
                    BackendChoice.AUTO_GPU -> Backend.GPU()
                    BackendChoice.NPU -> Backend.NPU(
                        nativeLibraryDir = context.applicationInfo.nativeLibraryDir
                    )
                    BackendChoice.CPU_ONLY -> Backend.CPU()
                }
                // NOTE (2026-12-05, device-verified): do NOT enable speculative
                // decoding here. It is a global flag and it makes Engine
                // creation fail with "embedding_lookup != nullptr" on the
                // litert-community Qwen3 files, because those files carry no
                // multi-token-prediction draft weights. The flag poisoned all
                // three backends (GPU, NPU, CPU) since it is never reset.
                // Speculative decoding stays off until a model that ships an
                // MTP draft is used.
                Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
                val config = EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backend,
                    cacheDir = context.cacheDir.path
                )
                val eng = Engine(config)
                eng.initialize() // Can take several seconds; runs off the UI thread.
                engine = eng
                loadedModelId = model.id
                Result.success(Unit)
            } catch (e: Exception) {
                unload()
                Result.failure(e)
            }
        }

    fun unload() {
        try { conversation?.close() } catch (_: Exception) { }
        try { engine?.close() } catch (_: Exception) { }
        conversation = null
        engine = null
        loadedModelId = null
    }

    fun newConversation() {
        try { conversation?.close() } catch (_: Exception) { }
        conversation = null
    }

    private fun ensureConversation(model: ModelInfo, thinkingEnabled: Boolean): Conversation {
        conversation?.let { return it }
        val eng = engine ?: throw IllegalStateException("النموذج غير محمّل بعد.")
        val config = ConversationConfig(
            systemInstruction = Contents.of(SYSTEM_PROMPT),
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
            tools = listOf(tool(MusaTools())),
            thinkingConfig = ThinkingConfig(
                enableThinking = thinkingEnabled && model.thinkingCapable,
                thinkingTokenBudget = if (thinkingEnabled && model.thinkingCapable) 512 else 0
            ),
            maxOutputToken = 1024
        )
        return eng.createConversation(config).also { conversation = it }
    }

    /**
     * Streams the model's reply token by token. onToken receives the running
     * full text, already passed through [ThinkStreamParser], so thinking
     * content never reaches the UI — not even for one frame. onDone receives
     * timing stats (chars is the RAW generated length, thinking included).
     */
    suspend fun generateStreaming(
        model: ModelInfo,
        prompt: String,
        thinkingEnabled: Boolean,
        onToken: (String) -> Unit,
        onDone: (GenStats) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        val startMs = System.currentTimeMillis()
        val sb = StringBuilder()
        // Patch 1: the parser buffers the head of the stream while it is
        // unclassified (a thinking draft with Thinking ON carries no opening
        // <think> tag — the old stripThinkBlocks stripped nothing). One
        // parser per generation; expectThinking is true only when this
        // generation actually asked for thinking on a thinking-capable model.
        val thinkParser = ThinkStreamParser(
            expectThinking = thinkingEnabled && model.thinkingCapable
        )
        try {
            val conv = ensureConversation(model, thinkingEnabled)
            withContext(Dispatchers.Default) {
                conv.sendMessageAsync(prompt)
                    .catch { e -> onError(e) }
                    .collect { message ->
                        val chunk = message.toString()
                        if (chunk.isNotEmpty()) {
                            sb.append(chunk)
                            onToken(thinkParser.feed(chunk))
                        }
                    }
            }
            // Flush: if thinking was expected but no think block ever
            // arrived, the whole buffered head is the answer — show it now.
            onToken(thinkParser.finish())
            val elapsed = System.currentTimeMillis() - startMs
            onDone(GenStats(elapsedMs = elapsed, chars = sb.length))
        } catch (e: CancellationException) {
            // Cancellation is cooperative: a new prompt cancels the old
            // stream (collectLatest) — never swallow it as a plain error.
            throw e
        } catch (e: Exception) {
            onError(e)
        }
    }
}

/**
 * Minimal Gemini cloud client (REST, no extra dependencies). Used only when
 * the user enables cloud mode and pastes their own Gemini API key in
 * Settings. The key is stored only in the app's private preferences.
 */
object GeminiCloudClient {

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

    fun buildRequestJson(prompt: String, history: List<Pair<String, String>>): String {
        val contents = JSONArray()
        for ((role, text) in history) {
            val parts = JSONArray().put(JSONObject().put("text", text))
            contents.put(
                JSONObject()
                    .put("role", if (role == "user") "user" else "model")
                    .put("parts", parts)
            )
        }
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        contents.put(JSONObject().put("role", "user").put("parts", parts))
        val body = JSONObject()
            .put("contents", contents)
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT))
                )
            )
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.7).put("maxOutputTokens", 1024)
            )
        return body.toString()
    }

    fun parseReply(json: String): String {
        val root = JSONObject(json)
        val candidates = root.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val content = candidates.getJSONObject(0).optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            sb.append(parts.getJSONObject(i).optString("text", ""))
        }
        return sb.toString().trim()
    }

    suspend fun generate(
        apiKey: String,
        prompt: String,
        history: List<Pair<String, String>>,
        model: String = DEFAULT_MODEL
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            )
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.connectTimeout = 30_000
            conn.readTimeout = 90_000
            conn.doOutput = true
            conn.outputStream.use { it.write(buildRequestJson(prompt, history).toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText() ?: ""
            conn.disconnect()
            if (code !in 200..299) {
                return@withContext Result.failure(
                    IllegalStateException("خطأ من Gemini (HTTP $code). تأكد من المفتاح والإنترنت.")
                )
            }
            Result.success(parseReply(body))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
