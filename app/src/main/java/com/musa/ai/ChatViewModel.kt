package com.musa.ai

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musa.ai.agent.AgentAction
import com.musa.ai.agent.AgentEvent
import com.musa.ai.agent.AgentRunner
import com.musa.ai.agent.AppScreen
import com.musa.ai.agent.Operator
import com.musa.ai.agent.Planner
import com.musa.ai.agent.Reflector
import com.musa.ai.agent.ScreenState
import com.musa.ai.data.AgentLedger
import com.musa.ai.privacy.PiiRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Role { USER, MODEL }
enum class Source { ON_DEVICE, CLOUD }

data class ChatMessage(
    val id: Long,
    val role: Role,
    val text: String,
    val isStreaming: Boolean = false,
    val source: Source = Source.ON_DEVICE,
    val stats: GenStats? = null
)

enum class EngineState { NOT_LOADED, LOADING, READY, ERROR }

sealed class DownloadState {
    object Idle : DownloadState()
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : DownloadState()
    data class Error(val message: String) : DownloadState()
}

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val isGenerating: Boolean = false,
    val engineState: EngineState = EngineState.NOT_LOADED,
    val engineError: String? = null,
    val selectedModel: ModelInfo = ModelCatalog.DEFAULT,
    val downloadedIds: Set<String> = emptySet(),
    val downloadState: DownloadState = DownloadState.Idle,
    val downloadingModelId: String? = null,
    val backend: BackendChoice = BackendChoice.AUTO_GPU,
    val thinkingEnabled: Boolean = false,
    val cloudEnabled: Boolean = false,
    val geminiKey: String = "",
    val hfToken: String = "",
    val showSettings: Boolean = false
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("musa_ai_prefs", Context.MODE_PRIVATE)

    // Application-scoped singletons (Phase 2.0). The fallbacks only run
    // when the ViewModel is created with a plain Application (tests).
    private val repository: LlmEngineRepository =
        (application as? MusaApplication)?.llmRepository ?: LlmEngineRepository(application)
    private val ledger: AgentLedger =
        (application as? MusaApplication)?.agentLedger ?: AgentLedger(application)
    private val redactor: PiiRedactor =
        (application as? MusaApplication)?.piiRedactor ?: PiiRedactor()
    private val planner = Planner()

    private var nextId = 1L

    private val _ui = MutableStateFlow(
        ChatUiState(
            selectedModel = ModelCatalog.byId(
                prefs.getString("selected_model", ModelCatalog.DEFAULT.id)
                    ?: ModelCatalog.DEFAULT.id
            ),
            backend = BackendChoice.valueOf(
                prefs.getString("backend", BackendChoice.AUTO_GPU.name)
                    ?: BackendChoice.AUTO_GPU.name
            ),
            thinkingEnabled = prefs.getBoolean("thinking", false),
            cloudEnabled = prefs.getBoolean("cloud_enabled", false),
            geminiKey = prefs.getString("gemini_key", "") ?: "",
            hfToken = prefs.getString("hf_token", "") ?: ""
        )
    )
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    init {
        refreshDownloaded()
    }

    private fun refreshDownloaded() {
        val ctx = getApplication<Application>()
        _ui.update {
            it.copy(downloadedIds = ModelManager.downloadedModels(ctx).map { m -> m.id }.toSet())
        }
    }

    fun setInput(text: String) {
        _ui.update { it.copy(input = text) }
    }

    fun toggleSettings(show: Boolean) {
        _ui.update { it.copy(showSettings = show) }
    }

    /** Navigation target for the agent loop (UTG route execution). */
    fun navigateTo(route: AppScreen) {
        when (route) {
            AppScreen.SETTINGS -> _ui.update { it.copy(showSettings = true) }
            // Chat and Download share the "not settings" branch in
            // MainActivity: Download shows only when no model is
            // downloaded and cloud is off; otherwise Chat shows.
            AppScreen.CHAT, AppScreen.DOWNLOAD -> _ui.update { it.copy(showSettings = false) }
        }
    }

    fun selectModel(model: ModelInfo) {
        prefs.edit().putString("selected_model", model.id).apply()
        repository.unload()
        _ui.update {
            it.copy(
                selectedModel = model,
                engineState = EngineState.NOT_LOADED,
                engineError = null
            )
        }
    }

    fun setBackend(backend: BackendChoice) {
        prefs.edit().putString("backend", backend.name).apply()
        repository.unload()
        _ui.update { it.copy(backend = backend, engineState = EngineState.NOT_LOADED) }
    }

    fun setThinking(enabled: Boolean) {
        prefs.edit().putBoolean("thinking", enabled).apply()
        repository.newSession()
        _ui.update { it.copy(thinkingEnabled = enabled) }
    }

    fun setCloud(enabled: Boolean, key: String) {
        prefs.edit().putBoolean("cloud_enabled", enabled).putString("gemini_key", key).apply()
        _ui.update { it.copy(cloudEnabled = enabled, geminiKey = key) }
    }

    fun setHfToken(token: String) {
        prefs.edit().putString("hf_token", token).apply()
        _ui.update { it.copy(hfToken = token) }
    }

    fun deleteModel(model: ModelInfo) {
        val ctx = getApplication<Application>()
        if (_ui.value.selectedModel.id == model.id) repository.unload()
        ModelManager.deleteModel(ctx, model)
        refreshDownloaded()
        _ui.update { it.copy(engineState = EngineState.NOT_LOADED) }
    }

    fun newChat() {
        repository.newSession()
        _ui.update { it.copy(messages = emptyList()) }
    }

    fun downloadModel(model: ModelInfo) {
        val ctx = getApplication<Application>()
        val state = _ui.value
        if (state.downloadState is DownloadState.Downloading) return
        viewModelScope.launch {
            _ui.update {
                it.copy(
                    downloadState = DownloadState.Downloading(0, model.sizeBytes),
                    downloadingModelId = model.id
                )
            }
            val result = ModelManager.download(
                ctx, model,
                hfToken = _ui.value.hfToken.ifBlank { null }
            ) { downloaded, total ->
                _ui.update {
                    it.copy(downloadState = DownloadState.Downloading(downloaded, total))
                }
            }
            result.onSuccess {
                refreshDownloaded()
                _ui.update {
                    it.copy(downloadState = DownloadState.Idle, downloadingModelId = null)
                }
            }.onFailure { e ->
                _ui.update {
                    it.copy(
                        downloadState = DownloadState.Error(e.message ?: "فشل التحميل"),
                        downloadingModelId = null
                    )
                }
            }
        }
    }

    fun send() {
        val state = _ui.value
        val prompt = state.input.trim()
        if (prompt.isEmpty() || state.isGenerating) return
        val userMsg = ChatMessage(id = nextId++, role = Role.USER, text = prompt)
        _ui.update { it.copy(messages = it.messages + userMsg, input = "", isGenerating = true) }

        // Agent tasks (calculation, percentage, time, navigation) run
        // through the Planner → Operator → Reflector loop; open questions
        // go to normal chat (on-device or cloud).
        val plan = planner.plan(prompt, currentRoute())
        val isPureChat = plan.subgoals.size == 1 &&
            plan.subgoals[0].action is AgentAction.Reply
        if (!isPureChat) {
            runAgentTask(prompt)
        } else if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
            sendViaCloud(prompt)
        } else {
            sendOnDevice(prompt)
        }
    }

    /**
     * Run a goal through the agent loop (Phase 2.0). Progress is streamed
     * into one model message; the ledger checkpoints every step, so a
     * resumed run skips what is already done.
     */
    fun runAgentTask(goal: String) {
        val agentMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "جارٍ تنفيذ المهمة…",
            isStreaming = true, source = Source.ON_DEVICE
        )
        _ui.update { it.copy(messages = it.messages + agentMsg) }
        val startRoute = currentRoute()
        val log = StringBuilder()
        val runner = AgentRunner(
            operator = Operator(
                navigator = { route -> navigateTo(route) },
                modelReply = { prompt -> generateFullText(prompt) }
            ),
            ledger = ledger,
            currentScreenState = { currentScreenState() },
            onEvent = { event ->
                when (event) {
                    is AgentEvent.StepStarted -> {
                        log.append("• ${event.description}\n")
                        updateAgentMessage(agentMsg.id, log.toString())
                    }
                    is AgentEvent.StepDone -> {
                        log.append("  ✓ ${event.result}\n")
                        updateAgentMessage(agentMsg.id, log.toString())
                    }
                    is AgentEvent.StepFailed -> {
                        log.append("  ✗ ${event.error}\n")
                        updateAgentMessage(agentMsg.id, log.toString())
                    }
                    is AgentEvent.Replanned -> {
                        log.append("↻ ${event.reason}\n")
                        updateAgentMessage(agentMsg.id, log.toString())
                    }
                    is AgentEvent.RunFinished -> {
                        val result = event.result
                        val finalText = log.toString().trimEnd() +
                            "\n\n${result.summary} (تم في ${result.durationMs} مللي ثانية)"
                        _ui.update { s ->
                            s.copy(
                                messages = s.messages.map {
                                    if (it.id == agentMsg.id) {
                                        it.copy(text = finalText, isStreaming = false)
                                    } else it
                                },
                                isGenerating = false
                            )
                        }
                    }
                }
            }
        )
        viewModelScope.launch {
            runner.run(goal, startRoute)
        }
    }

    private fun updateAgentMessage(id: Long, text: String) {
        _ui.update { s ->
            s.copy(
                messages = s.messages.map { if (it.id == id) it.copy(text = text) else it }
            )
        }
    }

    /** Current visible state for the Reflector (route + content hash + count). */
    private fun currentScreenState(): ScreenState {
        val state = _ui.value
        val lastText = state.messages.lastOrNull()?.text ?: ""
        val route = currentRoute()
        return ScreenState(
            route = route,
            contentHash = Reflector.screenHash(route, lastText, state.messages.size),
            messageCount = state.messages.size
        )
    }

    private fun currentRoute(): AppScreen {
        val state = _ui.value
        return when {
            state.showSettings -> AppScreen.SETTINGS
            state.downloadedIds.isEmpty() && !state.cloudEnabled -> AppScreen.DOWNLOAD
            else -> AppScreen.CHAT
        }
    }

    /** One full on-device reply, for the agent loop's Reply action. */
    private suspend fun generateFullText(prompt: String): Result<String> {
        val state = _ui.value
        val model = state.selectedModel
        val ctx = getApplication<Application>()
        if (!repository.isLoaded(model.id)) {
            if (!ModelManager.isDownloaded(ctx, model)) {
                return Result.failure(
                    IllegalStateException("النموذج «${model.displayName}» غير محمّل بعد.")
                )
            }
            val loaded = repository.loadModel(model, state.backend)
            if (loaded.isFailure) {
                return Result.failure(
                    loaded.exceptionOrNull() ?: IllegalStateException("تعذّر تشغيل النموذج.")
                )
            }
        }
        var fullText = ""
        return try {
            repository.generateFlow(model, prompt, state.thinkingEnabled).collect { update ->
                if (update is GenerationUpdate.Token) fullText = update.fullText
            }
            Result.success(fullText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun sendViaCloud(prompt: String) {
        val state = _ui.value
        // PII gateway: minimise + redact BEFORE anything leaves the device.
        // The cloud never sees real emails, phones, IDs, cards or keys.
        // Raw prompts are never logged.
        val rawHistory = state.messages.dropLast(1)
            .takeLast(10)
            .map { (if (it.role == Role.USER) "user" else "model") to it.text }
        val history = redactor.minimiseHistory(rawHistory)
        val promptRedaction = redactor.redact(prompt)
        val historyRedactions = history.map { (role, text) -> role to redactor.redact(text) }
        val mapping = promptRedaction.mapping +
            historyRedactions.flatMap { it.second.mapping.entries }
                .associate { it.key to it.value }
        val safeHistory = historyRedactions.map { (role, redaction) -> role to redaction.text }

        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "",
            isStreaming = true, source = Source.CLOUD
        )
        _ui.update { it.copy(messages = it.messages + modelMsg) }
        val startMs = System.currentTimeMillis()
        viewModelScope.launch {
            val result = GeminiCloudClient.generate(state.geminiKey, promptRedaction.text, safeHistory)
            val elapsed = System.currentTimeMillis() - startMs
            result.onSuccess { rawText ->
                // Restore placeholders locally; mask anything that still
                // looks like a real secret.
                val text = redactor.inspectResponse(rawText, mapping)
                val done = modelMsg.copy(
                    text = text.ifBlank { "لم يصل رد من Gemini." },
                    isStreaming = false,
                    stats = GenStats(elapsed, text.length)
                )
                _ui.update { s ->
                    s.copy(
                        messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                        isGenerating = false
                    )
                }
            }.onFailure { e ->
                val done = modelMsg.copy(
                    text = "تعذّر الوصول إلى Gemini: ${e.message}",
                    isStreaming = false
                )
                _ui.update { s ->
                    s.copy(
                        messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                        isGenerating = false
                    )
                }
            }
        }
    }

    private fun sendOnDevice(prompt: String) {
        val state = _ui.value
        val model = state.selectedModel
        val ctx = getApplication<Application>()
        if (!ModelManager.isDownloaded(ctx, model)) {
            val msg = ChatMessage(
                id = nextId++, role = Role.MODEL,
                text = "النموذج «${model.displayName}» غير محمّل بعد. حمّله أولاً من شاشة النماذج (زر التحميل)."
            )
            _ui.update { it.copy(messages = it.messages + msg, isGenerating = false) }
            return
        }
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "",
            isStreaming = true, source = Source.ON_DEVICE
        )
        _ui.update { it.copy(messages = it.messages + modelMsg) }
        viewModelScope.launch {
            if (!repository.isLoaded(model.id)) {
                _ui.update { it.copy(engineState = EngineState.LOADING) }
                val loaded = repository.loadModel(model, state.backend)
                if (loaded.isFailure) {
                    val done = modelMsg.copy(
                        text = "تعذّر تشغيل النموذج: ${loaded.exceptionOrNull()?.message}",
                        isStreaming = false
                    )
                    _ui.update { s ->
                        s.copy(
                            messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                            isGenerating = false,
                            engineState = EngineState.ERROR,
                            engineError = loaded.exceptionOrNull()?.message
                        )
                    }
                    return@launch
                }
                _ui.update { it.copy(engineState = EngineState.READY) }
            }
            try {
                // collectLatest: a new prompt cancels the old stream.
                repository.generateFlow(model, prompt, state.thinkingEnabled)
                    .collectLatest { update ->
                        when (update) {
                            is GenerationUpdate.Token -> {
                                _ui.update { s ->
                                    s.copy(
                                        messages = s.messages.map {
                                            if (it.id == modelMsg.id) it.copy(text = update.fullText) else it
                                        }
                                    )
                                }
                            }
                            is GenerationUpdate.Done -> {
                                _ui.update { s ->
                                    s.copy(
                                        messages = s.messages.map {
                                            if (it.id == modelMsg.id) {
                                                it.copy(isStreaming = false, stats = update.stats)
                                            } else it
                                        },
                                        isGenerating = false
                                    )
                                }
                            }
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val done = modelMsg.copy(
                    text = "حدث خطأ أثناء التوليد: ${e.message}",
                    isStreaming = false
                )
                _ui.update { s ->
                    s.copy(
                        messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                        isGenerating = false,
                        engineState = EngineState.ERROR,
                        engineError = e.message
                    )
                }
            }
        }
    }

    override fun onCleared() {
        repository.unload()
        super.onCleared()
    }
}
