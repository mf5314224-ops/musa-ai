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
import com.google.ai.edge.litertlm.Message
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

/** The assistant's identity, in Egyptian Arabic (agent path — mentions the calculator tool). */
const val SYSTEM_PROMPT =
    "أنت موسى، مساعد ذكي يعمل بالكامل على هاتف المستخدم نفسه بدون إنترنت. " +
        "أجب بالعربية المصرية المبسطة، باختصار ووضوح. " +
        "أجب عن الأسئلة العامة والمعرفية من معرفتك مباشرة — أنت تعرف الإجابات العامة مثل عواصم الدول والحقائق المشهورة، فلا تقل أبداً أنك تحتاج إلى أداة بحث أو أنك لا تملك أدوات. " +
        "لو السؤال يحتاج حسابات استخدم أداة الحساب المتاحة لك. " +
        "لو مش متأكد من إجابة قل ذلك بصراحة ولا تخترع معلومات."

/**
 * Correction B(2) — DirectChat system prompt: pure conversation, NO
 * tool mention at all. The agent path (SYSTEM_PROMPT above) keeps the
 * calculator-tool line; this one never tells the model tools exist, so
 * it cannot answer with a tools-refusal. Whether removing tools alone
 * fixes the physics refusal is NOT assumed — the GenerationTrace + the
 * A/B/C/D device test will settle it.
 */
const val CHAT_SYSTEM_PROMPT =
    "أنت موسى، مساعد ذكي يعمل بالكامل على هاتف المستخدم نفسه بدون إنترنت. " +
        "أجب بالعربية المصرية المبسطة، باختصار ووضوح. " +
        "أجب عن الأسئلة العامة والمعرفية من معرفتك مباشرة — أنت تعرف الإجابات العامة مثل عواصم الدول والحقائق المشهورة. " +
        "لو مش متأكد من إجابة قل ذلك بصراحة ولا تخترع معلومات."

/** Which conversation the cached LiteRT-LM Conversation was built for (Correction B). */
enum class ConversationMode { CHAT, AGENT }

/** Timing stats for one generation (counts only — no raw text is kept here). */
data class GenStats(
    val elapsedMs: Long,
    /** Raw generated length in chars (thinking included) — a count, never text. */
    val chars: Int
)

/**
 * Wraps Google's LiteRT-LM engine (on-device) and, as an optional hybrid
 * fallback, the Gemini cloud API (free tier) for hard questions.
 */
class LlmEngine(private val context: Context) {

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var loadedModelId: String? = null
    /** What the cached [conversation] was built for — a mode/thinking change rebuilds it. */
    private var conversationMode: ConversationMode? = null
    private var conversationThinking: Boolean? = null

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
        conversationMode = null
        conversationThinking = null
        engine = null
        loadedModelId = null
    }

    fun newConversation() {
        try { conversation?.close() } catch (_: Exception) { }
        conversation = null
        conversationMode = null
        conversationThinking = null
    }

    /**
     * Builds (or reuses) the Conversation for this [mode].
     *
     * Correction B(2): DirectChat gets its own chat-specific system
     * prompt + NO tools; the agent path gets the agent prompt + tools.
     * The cached conversation is reused only when mode AND thinking
     * match — a switch (chat ↔ agent, Thinking on/off) closes it and
     * builds a fresh one, so a chat turn can never inherit the agent's
     * tools (or vice versa). setThinking() calls newSession(), which
     * resets the mode tracking, so the next turn rebuilds correctly.
     */
    private fun ensureConversation(
        model: ModelInfo,
        thinkingEnabled: Boolean,
        mode: ConversationMode,
        generationConfig: GenerationConfig = GenerationConfig.STAGE_1
    ): Conversation {
        val thinking = thinkingEnabled && model.thinkingCapable
        conversation?.let {
            if (conversationMode == mode && conversationThinking == thinking) return it
            try { it.close() } catch (_: Exception) { }
            conversation = null
        }
        val eng = engine ?: throw IllegalStateException("النموذج غير محمّل بعد.")
        // Fix 8 — generation settings, STAGE 1 ONLY (Correction E):
        // maxOutputToken 2048 alone; temperature 0.7, topK 40, topP 0.95
        // are the build52 originals, kept until the stage-1 device test
        // is measured. Later stages live in GenerationConfig (staged,
        // not applied). 2048 applies to Qwen3-1.7B ONLY — 0.6B/Gemma
        // stay at 1024. NOTE (Verdict 2): 2048 is the requested cap;
        // the real output is capped by context (Qwen3-1.7B default
        // Context 4096; Total = Prompt + History + Output).
        // NOTE (checked 2026-12-06): litertlm-android 0.19.1
        // SamplerConfig exposes ONLY topK / topP / temperature — there
        // is NO repetition/presence penalty parameter in it. Penalties
        // live in the separate RepetitionPenaltyConfig, passed per-send
        // in generateStreaming (Verdict 1) — disabled by default.
        val config = ConversationConfig(
            systemInstruction = Contents.of(
                if (mode == ConversationMode.CHAT) CHAT_SYSTEM_PROMPT else SYSTEM_PROMPT
            ),
            samplerConfig = SamplerConfig(
                topK = generationConfig.topK,
                topP = if (thinking) generationConfig.topPThinkingOn else generationConfig.topPThinkingOff,
                temperature = if (thinking) generationConfig.temperatureThinkingOn else generationConfig.temperatureThinkingOff
            ),
            tools = if (mode == ConversationMode.AGENT) listOf(tool(MusaTools())) else emptyList(),
            thinkingConfig = ThinkingConfig(
                enableThinking = thinking,
                // Thinking budget 512 ALREADY EXISTS (Correction E —
                // verified wired here, not added as new): if the stream
                // stays inside <think> past ~512 tokens, the parser
                // trips thinkingOverflow and the caller retries with
                // Thinking OFF instead of burning the output budget.
                thinkingTokenBudget = if (thinking) 512 else 0
            ),
            maxOutputToken = if (model.id == ModelCatalog.QWEN_17B.id) {
                generationConfig.maxOutputToken
            } else {
                1024
            }
        )
        return eng.createConversation(config).also {
            conversation = it
            conversationMode = mode
            conversationThinking = thinking
        }
    }

    /**
     * Streams the model's reply token by token. onToken receives the running
     * full text, already passed through [ThinkStreamParser], so thinking
     * content never reaches the UI — not even for one frame. onDone receives
     * timing stats (chars is the RAW generated length, thinking included).
     *
     * Correction C(3) — `message.toString()` VERIFIED: the official
     * LiteRT-LM Android guide states `sendMessageAsync(text)` returns a
     * `Flow<Message>` of chunks and "`toString` gives a chunk's text",
     * so toString() is the documented extraction (not a guess).
     *
     * Verdict 1 — penalties are passed per-send as a SEPARATE
     * RepetitionPenaltyConfig (NOT in SamplerConfig): when the config
     * carries a penalty, the Message overload is used with the named
     * `repetitionPenaltyConfig` argument (verified against a real
     * 0.18.1 Kotlin project using this exact call shape); otherwise
     * the plain String overload runs, byte-identical to build52.
     */
    suspend fun generateStreaming(
        model: ModelInfo,
        prompt: String,
        thinkingEnabled: Boolean,
        onToken: (String) -> Unit,
        onDone: (GenStats) -> Unit,
        onError: (Throwable) -> Unit,
        mode: ConversationMode = ConversationMode.CHAT,
        generationConfig: GenerationConfig = GenerationConfig.STAGE_1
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
            val conv = ensureConversation(model, thinkingEnabled, mode, generationConfig)
            withContext(Dispatchers.Default) {
                // Verdict 1 — penalty call site: the penalty config rides
                // on the send, not on the conversation config.
                val penalty = generationConfig.penaltyConfig()
                val messageFlow = if (penalty != null) {
                    conv.sendMessageAsync(
                        Message.user(prompt),
                        repetitionPenaltyConfig = penalty
                    )
                } else {
                    conv.sendMessageAsync(prompt)
                }
                messageFlow
                    .catch { e -> onError(e) }
                    .collect { message ->
                        val chunk = message.toString()
                        if (chunk.isNotEmpty()) {
                            sb.append(chunk)
                            onToken(thinkParser.feed(chunk))
                            // Refinement C — thinking budget cap: if the
                            // stream stays inside <think> past ~512 tokens
                            // without closing the tag, the thinking loop is
                            // stuck. Abort here so the caller can retry
                            // once with Thinking OFF instead of burning
                            // the whole output budget inside thinking.
                            if (thinkParser.thinkingOverflow) throw ThinkingOverflowException()
                        }
                    }
            }
            // Flush: if thinking was expected but no think block ever
            // arrived, the whole buffered head is the answer — show it now.
            onToken(thinkParser.finish())
            val elapsed = System.currentTimeMillis() - startMs
            // GenStats carries counts only — no raw text (thinking
            // included) is kept anywhere after the trace change (Fix 9).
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
