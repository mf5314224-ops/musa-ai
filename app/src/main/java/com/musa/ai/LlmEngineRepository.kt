package com.musa.ai

import android.content.Context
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

    /** Stream finished, with timing stats. */
    data class Done(val stats: GenStats) : GenerationUpdate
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
                val result = engine.load(model, attempt)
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
     */
    fun generateFlow(
        model: ModelInfo,
        prompt: String,
        thinkingEnabled: Boolean
    ): Flow<GenerationUpdate> = callbackFlow {
        engine.generateStreaming(
            model = model,
            prompt = prompt,
            thinkingEnabled = thinkingEnabled,
            onToken = { trySend(GenerationUpdate.Token(it)) },
            onDone = {
                trySend(GenerationUpdate.Done(it))
                close()
            },
            onError = { close(it) }
        )
        awaitClose()
    }

    /** Close the current conversation (one Conversation per chat session). */
    fun newSession() {
        engine.newConversation()
    }

    fun unload() {
        engine.unload()
        loadedModelId = null
        activeBackend = null
        _loadState.update { EngineState.NOT_LOADED }
    }
}
