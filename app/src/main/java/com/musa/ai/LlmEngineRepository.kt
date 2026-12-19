package com.musa.ai

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.withContext

/**
 * Application-scoped repository owning the LiteRT-LM engine (Phase 2.0).
 *
 * Follows the LiteRT-LM Android guide (verified live 2026-12-05):
 *  - ONE Engine per model, owned by an application-scoped repository —
 *    never by a ViewModel (the engine outlives screens).
 *  - `Engine.initialize()` can take up to ~10 s: it runs on
 *    [Dispatchers.Default] here, never on the UI thread.
 *  - Backend fallback at runtime: GPU → NPU → CPU, recorded, not hardcoded.
 *  - Streaming via `sendMessageAsync(): Flow<Message>`, collected with
 *    `collectLatest` so a new prompt cancels the old stream.
 *  - One Conversation per chat session, closed when the session ends.
 *
 * The dispatcher is injected (constructor parameter, default
 * [Dispatchers.Default]) per the official coroutines best practices —
 * never hardcoded inside the class.
 */
sealed interface GenerationUpdate {
    /** Running full text (after think-block stripping). */
    data class Token(val fullText: String) : GenerationUpdate

    /**
     * Stream finished, with timing stats. [finalText] is the final visible
     * text (the parser's flush) — the ViewModel finalizes from it when it
     * arrives non-blank, else from the last non-blank Token text.
     *
     * Re-audit correction (2026-12-06): the old claim that "a sampled
     * stream can never lose the last chunk to the sampler" was FALSE —
     * `sample` does not flush its pending value on upstream close, so
     * Done was dropped on essentially every generation in build61+.
     * The ViewModel no longer samples; do NOT re-add a sampler here.
     */
    data class Done(val stats: GenStats, val finalText: String = "") : GenerationUpdate

    /**
     * C-038 — the model is currently in its thinking phase (or a
     * later chunk still carries thought). The ViewModel maps it
     * to ChatMessage.isThinking; the UI shows the "still
     * thinking" indicator only while this is true, so the
     * indicator follows the thinking phase/channel instead of a
     * fixed opening text. Carries no thought text, only a flag.
     */
    data class ThinkingActive(val active: Boolean) : GenerationUpdate
}

class LlmEngineRepository(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    private val engine = LlmEngine(context.applicationContext)

    private val _loadState = MutableStateFlow(EngineState.NOT_LOADED)
    val loadState: StateFlow<EngineState> = _loadState.asStateFlow()

    /** Which backend actually ended up running (null until first load). */
    var activeBackend: BackendChoice? = null
        private set

    private var loadedModelId: String? = null

    fun isLoaded(modelId: String): Boolean = engine.isLoaded(modelId)

    /** إيقاف أصلي فوري يصل للمحرك خارج قفله (زر الإيقاف/المهلة). */
    fun requestStop() = engine.requestStop()

    /**
     * Load [model], trying backends in order until one works.
     * AUTO_GPU tries GPU → NPU → CPU; CPU_ONLY tries CPU directly.
     * A failed attempt never leaves a half-loaded engine behind:
     * [LlmEngine.load] unloads on failure.
     */
    suspend fun loadModel(model: ModelInfo, backendChoice: BackendChoice): Result<Unit> =
        withContext(ioDispatcher) {
            _loadState.update { EngineState.LOADING }
            val attempts = when (backendChoice) {
                BackendChoice.AUTO_GPU -> listOf(
                    BackendChoice.AUTO_GPU,
                    BackendChoice.NPU,
                    BackendChoice.CPU_ONLY
                )
                BackendChoice.NPU -> listOf(BackendChoice.NPU, BackendChoice.CPU_ONLY)
                BackendChoice.CPU_ONLY -> listOf(BackendChoice.CPU_ONLY)
            }
            var lastError: Throwable? = null
            for (attempt in attempts) {
                // P0 fix — a native Error from one backend (e.g.
                // UnsatisfiedLinkError) must not abort the whole retry
                // loop: record it and try the next backend.
                val result = try {
                    engine.load(model, attempt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
                if (result.isSuccess) {
                    loadedModelId = model.id
                    activeBackend = attempt
                    _loadState.update { EngineState.READY }
                    return@withContext Result.success(Unit)
                }
                lastError = result.exceptionOrNull()
            }
            _loadState.update { EngineState.ERROR }
            Result.failure(
                lastError ?: IllegalStateException("تعذّر تشغيل النموذج على أي وحدة معالجة.")
            )
        }

    /**
     * Stream a reply as a cold [Flow] of [GenerationUpdate]. Callers
     * collect with `collectLatest` so starting a new generation cancels
     * the previous stream instead of stacking two inferences.
     *
     * [mode] selects the conversation build: CHAT (chat prompt, no
     * tools) for direct questions, AGENT (agent prompt + tools) for
     * the agent loop's Reply action.
     */
    fun generateFlow(
        model: ModelInfo,
        prompt: String,
        thinkingEnabled: Boolean,
        mode: ConversationMode = ConversationMode.CHAT,
        generationConfig: GenerationConfig = GenerationConfig.STAGE_1
    ): Flow<GenerationUpdate> = callbackFlow {
        // The final flush token (thinkParser.finish()) is emitted just
        // before Done; capture it so Done always carries the final text.
        var lastText = ""
        var completed = false
        engine.generateStreaming(
            model = model,
            prompt = prompt,
            thinkingEnabled = thinkingEnabled,
            onToken = { lastText = it; trySend(GenerationUpdate.Token(it)) },
            onDone = {
                completed = true
                trySend(GenerationUpdate.Done(it, lastText))
                close()
            },
            onError = { completed = true; close(it) },
            mode = mode,
            generationConfig = generationConfig,
            // C-038 — thinking-phase signal, forwarded as a flow
            // update (trySend is thread-safe; the engine calls it
            // from its Default-dispatcher coroutines).
            onThinkingChanged = { active -> trySend(GenerationUpdate.ThinkingActive(active)) }
        )
        // إلغاء الجامع قبل الاكتمال = إيقاف أصلي فوري، لا انتظار صامت.
        awaitClose { if (!completed) engine.requestStop() }
    }

    /**
     * Close the current conversation (one Conversation per chat session).
     * C-038 — suspend + mutex-guarded in the engine: waits for any
     * running generation to finish instead of racing native prefill.
     */
    suspend fun newSession() {
        engine.newConversation()
    }

    /** C-038 — suspend + mutex-guarded in the engine (see [newSession]). */
    suspend fun unload() {
        engine.unload()
        loadedModelId = null
        activeBackend = null
        _loadState.update { EngineState.NOT_LOADED }
    }
}
