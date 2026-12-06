package com.musa.ai

import android.content.Context
import android.util.Log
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
    val chars: Int,
    /**
     * Fix C (re-audit) — how many times the library executed a MusaTools
     * function during this generation (0 when no tools were registered,
     * i.e. CHAT mode). A large count with an empty answer is the
     * signature of the automatic tool-call loop.
     */
    val toolCalls: Int = 0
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
            } catch (e: CancellationException) {
                unload()
                throw e
            } catch (e: Throwable) {
                // P0 fix — the first native touch here
                // (setNativeMinLogSeverity triggers LiteRtLmJni init ->
                // NativeLibraryLoader.load()) fails with
                // UnsatisfiedLinkError, an Error, not an Exception:
                // catching Exception alone let it escape and kill the
                // calling coroutine instead of returning a failed load
                // the retry loop could handle.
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
            // P0 fix (build61) — DISABLE LiteRT-LM channels. With channels
            // left at the default (null), the model metadata's channel
            // config applies and output can arrive split into
            // Message.channels (e.g. a thinking channel) instead of
            // `contents`. Message.toString() returns contents ONLY, so a
            // channels-only stream produced zero visible tokens and every
            // generation came back EMPTY. Per LiteRT-LM 0.19.1 Config.kt:
            // "If empty, channels will be disabled" — all output then
            // arrives as `content`, including <think>...</think> text,
            // which ThinkStreamParser (Patch 1) already strips. Verified
            // in 0.19.1 Engine.kt: channelsJson is built from this list
            // and passed to nativeCreateConversation.
            channels = emptyList(),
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
        // P0 diagnostics — how many chunks arrived (logcat, MusaChat tag).
        var chunkCount = 0
        // Fix C (re-audit) — zero the tool-call counter for this
        // generation. Tool executions happen on the library's threads
        // inside MusaTools; the count is read after the collect below.
        MusaTools.resetToolCallCount()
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
                        // P0 fix (build61) — extract ALL visible text. The
                        // old code used message.toString() only, which is
                        // `contents` — text routed to a LiteRT-LM channel
                        // never appears in it. Channels are disabled in
                        // ensureConversation, so in practice everything
                        // arrives as content; non-thinking channel text is
                        // still folded in here as a safety net so a chunk
                        // is never silently dropped. Thinking/reasoning
                        // channels are excluded — thinking must never leak
                        // to the UI (ThinkStreamParser strips it from
                        // content instead).
                        val chunk = visibleChunkText(message)
                        // P0 diagnostics — chunk shapes in logcat so the
                        // next reproduction shows exactly what arrived.
                        if (chunkCount < 3) {
                            Log.d(
                                "MusaChat",
                                "P0 chunk#$chunkCount: contentLen=" +
                                    "${message.toString().length} " +
                                    "channels=${message.channels.keys} " +
                                    "chunkLen=${chunk.length}"
                            )
                        }
                        chunkCount++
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
            // P0 diagnostics — stream summary in logcat.
            // Fix C — toolCalls is the automatic-tool-call-loop signal:
            // a large count with rawChars 0 means the model kept calling
            // tools instead of answering.
            val toolCalls = MusaTools.toolCallCount
            Log.d("MusaChat", "P0 done: chunks=$chunkCount rawChars=${sb.length} toolCalls=$toolCalls")
            val elapsed = System.currentTimeMillis() - startMs
            // GenStats carries counts only — no raw text (thinking
            // included) is kept anywhere after the trace change (Fix 9).
            onDone(GenStats(elapsedMs = elapsed, chars = sb.length, toolCalls = toolCalls))
        } catch (e: CancellationException) {
            // Cancellation is cooperative: a new prompt cancels the old
            // stream (collectLatest) — never swallow it as a plain error.
            throw e
        } catch (e: Throwable) {
            // P0 fix — a native failure is an Error (e.g.
            // UnsatisfiedLinkError), not an Exception: catching Exception
            // alone let it escape and kill the calling coroutine instead
            // of surfacing as a Failed generation.
            // Fix C — keep the tool-call count visible even on failure
            // (the ViewModel's generateFullText catch reads it directly).
            Log.d("MusaChat", "P0 error: toolCalls=${MusaTools.toolCallCount} error=${e.message}")
            onError(e)
        }
    }

    /**
     * P0 fix (build61) — visible text of one streamed [Message].
     *
     * `Message.toString()` returns `contents` only; text the native side
     * routed to a channel (e.g. thinking) lives in [Message.channels]
     * and would be lost. Non-thinking channel text is folded in so no
     * chunk is ever silently dropped; thinking/reasoning channels are
     * excluded by key — thinking is stripped by ThinkStreamParser from
     * content, never shown. Channel values are per-chunk deltas, like
     * content, so appending them is consistent with the content path.
     */
    private fun visibleChunkText(message: Message): String {
        val contentText = message.toString()
        if (message.channels.isEmpty()) return contentText
        val extra = message.channels.entries
            .filterNot { (key, _) ->
                key.contains("think", ignoreCase = true) ||
                    key.contains("reason", ignoreCase = true)
            }
            .joinToString("") { it.value }
        return contentText + extra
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
