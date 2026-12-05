package com.musa.ai

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musa.ai.agent.AgentAction
import com.musa.ai.agent.AgentEvent
import com.musa.ai.agent.AgentPlan
import com.musa.ai.agent.AgentRunResult
import com.musa.ai.agent.AgentRunner
import com.musa.ai.agent.AppScreen
import com.musa.ai.agent.Operator
import com.musa.ai.agent.Planner
import com.musa.ai.agent.Reflector
import com.musa.ai.agent.ScreenState
import com.musa.ai.agent.Subgoal
import com.musa.ai.data.AgentLedger
import com.musa.ai.memory.ChecklistUiItem
import com.musa.ai.memory.MacroEntity
import com.musa.ai.memory.MemoryRecall
import com.musa.ai.memory.MemoryStore
import com.musa.ai.memory.TipEntity
import com.musa.ai.memory.WorkingMemory
import com.musa.ai.memory.describeAction
import com.musa.ai.memory.deserializeMacroSteps
import com.musa.ai.memory.isCorrectionMessage
import com.musa.ai.memory.parseAgentAction
import com.musa.ai.metrics.BenchmarkResult
import com.musa.ai.metrics.BenchmarkTasks
import com.musa.ai.metrics.MetricsSnapshot
import com.musa.ai.metrics.MetricsStore
import com.musa.ai.privacy.PiiRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
    val showSettings: Boolean = false,
    // Phase 2.1 — three-tier memory + macros.
    val showMemory: Boolean = false,
    val checklist: List<ChecklistUiItem> = emptyList(),
    val tips: List<TipEntity> = emptyList(),
    val macros: List<MacroEntity> = emptyList(),
    val lastCompletedRunId: String? = null,
    val memorySearchResults: List<MemoryRecall> = emptyList(),
    // Phase 3.0 — voice + proof dashboard.
    val showVoice: Boolean = false,
    val showDashboard: Boolean = false,
    val metricsSnapshot: MetricsSnapshot? = null,
    val benchmarkResults: List<BenchmarkResult> = emptyList(),
    val benchmarkRunning: Boolean = false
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
    private val memoryStore: MemoryStore =
        (application as? MusaApplication)?.memoryStore ?: MemoryStore(ledger)
    private val metricsStore: MetricsStore =
        (application as? MusaApplication)?.metricsStore ?: MetricsStore(ledger)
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
        refreshMemoryLists()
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

    /** Phase 2.1 — open/close the Memory screen. */
    fun toggleMemory(show: Boolean) {
        _ui.update { it.copy(showMemory = show) }
        if (show) refreshMemoryLists()
    }

    /** Phase 3.0 — open/close the voice screen. */
    fun toggleVoice(show: Boolean) {
        _ui.update { it.copy(showVoice = show) }
    }

    /** Phase 3.0 — open/close the proof dashboard (refreshes metrics on open). */
    fun toggleDashboard(show: Boolean) {
        _ui.update { it.copy(showDashboard = show) }
        if (show) refreshMetrics()
    }

    /** Phase 3.0 — reload the metrics snapshot from the ledger. */
    fun refreshMetrics() {
        viewModelScope.launch {
            try {
                val snapshot = metricsStore.collectSnapshot()
                _ui.update { it.copy(metricsSnapshot = snapshot) }
            } catch (e: Exception) {
                // Metrics are best-effort: a failure must never break chat.
            }
        }
    }

    /**
     * Phase 3.0 — run the local benchmark harness: each task goes
     * through the existing agent loop, one at a time, and the outcome
     * (pass/fail + duration) is recorded. Navigation tasks keep the
     * dashboard visible: [navigateTo] never clears showDashboard.
     */
    fun runBenchmark() {
        val state = _ui.value
        if (state.benchmarkRunning || state.isGenerating) return
        _ui.update { it.copy(benchmarkRunning = true, benchmarkResults = emptyList()) }
        viewModelScope.launch {
            val results = mutableListOf<BenchmarkResult>()
            for (task in BenchmarkTasks.TASKS) {
                val finished = CompletableDeferred<AgentRunResult?>()
                runAgentTask(task.prompt, onFinished = { finished.complete(it) })
                val result = withTimeoutOrNull(60_000) { finished.await() }
                val item = BenchmarkResult(
                    taskId = task.id,
                    name = task.name,
                    passed = result?.completed == true,
                    durationMs = result?.durationMs ?: -1,
                    summary = result?.summary ?: "انتهت المهلة (60 ثانية) دون نتيجة"
                )
                results.add(item)
                _ui.update { it.copy(benchmarkResults = results.toList()) }
            }
            _ui.update { it.copy(benchmarkRunning = false) }
            refreshMetrics()
        }
    }

    /** Reload tips, macros and the last checklist from Room into the UI state. */
    private fun refreshMemoryLists() {
        viewModelScope.launch {
            try {
                val tips = memoryStore.listTips()
                val macros = memoryStore.listMacros()
                val lastChecklist = memoryStore.getLastChecklist()
                _ui.update { s ->
                    s.copy(
                        tips = tips,
                        macros = macros,
                        checklist = if (s.checklist.isEmpty()) {
                            lastChecklist.map {
                                ChecklistUiItem(it.subgoalText, it.status)
                            }
                        } else {
                            s.checklist
                        }
                    )
                }
            } catch (e: Exception) {
                // Memory is best-effort: a DB failure must never break chat.
            }
        }
    }

    /** Navigation target for the agent loop (UTG route execution). */
    fun navigateTo(route: AppScreen) {
        when (route) {
            AppScreen.SETTINGS -> _ui.update { it.copy(showSettings = true, showMemory = false) }
            // Chat and Download share the "not settings" branch in
            // MainActivity: Download shows only when no model is
            // downloaded and cloud is off; otherwise Chat shows.
            AppScreen.CHAT, AppScreen.DOWNLOAD -> _ui.update {
                it.copy(showSettings = false, showMemory = false)
            }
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
        // Phase 3.0 — do not interleave a chat send with a running benchmark.
        if (prompt.isEmpty() || state.isGenerating || state.benchmarkRunning) return
        val prevMessages = state.messages
        val userMsg = ChatMessage(id = nextId++, role = Role.USER, text = prompt)
        _ui.update { it.copy(messages = it.messages + userMsg, input = "", isGenerating = true) }

        viewModelScope.launch {
            // Phase 2.1 — learn from corrections, best-effort.
            // "لا …" / "غلط" / "الصح" / "المفروض" after a model reply
            // means the user is correcting it: record a tip from it.
            try {
                if (isCorrectionMessage(prompt)) {
                    val modelIdx = prevMessages.indexOfLast { it.role == Role.MODEL }
                    if (modelIdx >= 0) {
                        val original = prevMessages.subList(0, modelIdx)
                            .lastOrNull { it.role == Role.USER }?.text ?: ""
                        memoryStore.recordCorrection(
                            original, prevMessages[modelIdx].text, prompt
                        )
                    }
                }
            } catch (e: Exception) {
                // A failed tip must never block the reply.
            }
            // Phase 2.1 — matching tips are applied to the plan / prompt.
            val matchedTips = try {
                memoryStore.applyTips(prompt)
            } catch (e: Exception) {
                emptyList()
            }
            if (matchedTips.isNotEmpty()) refreshMemoryLists()
            val tipsNote = matchedTips.map { it.correctBehavior }

            // Agent tasks (calculation, percentage, time, navigation) run
            // through the Planner → Operator → Reflector loop; open questions
            // go to normal chat (on-device or cloud).
            val plan = planner.plan(prompt, currentRoute(), tipsNote)
            val isPureChat = plan.subgoals.size == 1 &&
                plan.subgoals[0].action is AgentAction.Reply
            if (!isPureChat) {
                runAgentTask(prompt, tipsNote = tipsNote)
            } else if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
                sendViaCloud(prompt, tipsNote)
            } else {
                sendOnDevice(prompt, tipsNote)
            }
        }
    }

    /**
     * Record an explicit correction of a model message (the "✎ تصحيح"
     * button in the chat). The original prompt is the last user message
     * before that model reply; the tip is stored idempotently.
     */
    fun recordCorrection(messageId: Long, correctionText: String) {
        val correction = correctionText.trim()
        if (correction.isEmpty()) return
        val messages = _ui.value.messages
        val index = messages.indexOfFirst { it.id == messageId }
        if (index < 0) return
        val wrong = messages[index]
        if (wrong.role != Role.MODEL) return
        val original = messages.subList(0, index)
            .lastOrNull { it.role == Role.USER }?.text ?: ""
        viewModelScope.launch {
            try {
                memoryStore.recordCorrection(original, wrong.text, correction)
                refreshMemoryLists()
            } catch (e: Exception) {
                // Best-effort only.
            }
        }
    }

    /** Phase 2.1 — memory / macro actions for the Memory screen. */

    fun deleteTip(id: Long) {
        viewModelScope.launch {
            try {
                memoryStore.deleteTip(id)
                refreshMemoryLists()
            } catch (e: Exception) {
            }
        }
    }

    fun addTip(triggerKeywords: String, wrongBehavior: String, correctBehavior: String) {
        viewModelScope.launch {
            try {
                memoryStore.recordTip(triggerKeywords, wrongBehavior, correctBehavior)
                refreshMemoryLists()
            } catch (e: Exception) {
            }
        }
    }

    fun deleteMacro(id: Long) {
        viewModelScope.launch {
            try {
                memoryStore.deleteMacro(id)
                refreshMemoryLists()
            } catch (e: Exception) {
            }
        }
    }

    /**
     * Replay a macro: parse its recorded steps back into actions and run
     * them through the existing agent loop with a fixed plan.
     */
    fun runMacro(macroId: Long) {
        if (_ui.value.isGenerating) return
        _ui.update { it.copy(isGenerating = true) }
        viewModelScope.launch {
            try {
                val macro = memoryStore.getMacro(macroId)
                if (macro == null) {
                    _ui.update { it.copy(isGenerating = false) }
                    return@launch
                }
                val actions = deserializeMacroSteps(macro.stepsJson)
                    .mapNotNull { parseAgentAction(it.argsJson) }
                if (actions.isEmpty()) {
                    _ui.update { it.copy(isGenerating = false) }
                    return@launch
                }
                val plan = AgentPlan(
                    goal = "ماكرو: ${macro.name}",
                    subgoals = actions.mapIndexed { index, action ->
                        Subgoal(
                            id = "macro-${index + 1}",
                            description = describeAction(action),
                            action = action
                        )
                    }
                )
                runAgentTask(plan.goal, fixedPlan = plan)
            } catch (e: Exception) {
                _ui.update { it.copy(isGenerating = false) }
            }
        }
    }

    /** Save the last completed run as a macro under [name]. */
    fun saveLastRunAsMacro(name: String) {
        viewModelScope.launch {
            try {
                val runId = _ui.value.lastCompletedRunId ?: ledger.lastDoneRunId()
                    ?: return@launch
                val savedId = memoryStore.recordFromRun(runId, name)
                if (savedId != null) refreshMemoryLists()
            } catch (e: Exception) {
            }
        }
    }

    /** Tier 3 recall: search the archival memory for [query]. */
    fun searchMemory(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) {
            _ui.update { it.copy(memorySearchResults = emptyList()) }
            return
        }
        viewModelScope.launch {
            try {
                val results = memoryStore.recall(clean)
                _ui.update { it.copy(memorySearchResults = results) }
            } catch (e: Exception) {
            }
        }
    }

    /**
     * Run a goal through the agent loop (Phase 2.0). Progress is streamed
     * into one model message; the ledger checkpoints every step, so a
     * resumed run skips what is already done.
     *
     * Phase 2.1: [fixedPlan] replays a macro without re-planning, and
     * [tipsNote] (matched learned tips) is logged in the agent message.
     * The live checklist is published to the UI via [WorkingMemory].
     *
     * Phase 3.0: [onFinished] is invoked once with the run result (used
     * by the benchmark harness to score one task at a time). The run
     * duration is also recorded in the metrics store.
     */
    fun runAgentTask(
        goal: String,
        fixedPlan: AgentPlan? = null,
        tipsNote: List<String> = emptyList(),
        onFinished: ((AgentRunResult) -> Unit)? = null
    ) {
        val agentMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "جارٍ تنفيذ المهمة…",
            isStreaming = true, source = Source.ON_DEVICE
        )
        _ui.update { it.copy(messages = it.messages + agentMsg) }
        val startRoute = currentRoute()
        val log = StringBuilder()
        if (tipsNote.isNotEmpty()) {
            log.append("💡 تم تطبيق ${tipsNote.size} نصيحة محفوظة من تصحيحاتك السابقة.\n")
            updateAgentMessage(agentMsg.id, log.toString())
        }
        val workingMemory = WorkingMemory()
        val runner = AgentRunner(
            operator = Operator(
                navigator = { route -> navigateTo(route) },
                modelReply = { prompt -> generateFullText(prompt) }
            ),
            ledger = ledger,
            currentScreenState = { currentScreenState() },
            onEvent = { event ->
                _ui.update { it.copy(checklist = workingMemory.items) }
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
                        // Phase 3.0 — record the run duration for the metrics snapshot.
                        metricsStore.recordRunDuration(result.durationMs)
                        onFinished?.invoke(result)
                        val finalText = log.toString().trimEnd() +
                            "\n\n${result.summary} (تم في ${result.durationMs} مللي ثانية)"
                        _ui.update { s ->
                            s.copy(
                                messages = s.messages.map {
                                    if (it.id == agentMsg.id) {
                                        it.copy(text = finalText, isStreaming = false)
                                    } else it
                                },
                                isGenerating = false,
                                lastCompletedRunId = if (result.completed) {
                                    result.runId
                                } else {
                                    s.lastCompletedRunId
                                }
                            )
                        }
                        // Phase 2.1 — persist the checklist + archive the
                        // run for long-term recall (best-effort).
                        viewModelScope.launch {
                            try {
                                memoryStore.saveChecklist(result.runId, workingMemory.items)
                                memoryStore.remember(
                                    "مهمة: ${result.goal} — ${result.summary}"
                                )
                                refreshMemoryLists()
                            } catch (e: Exception) {
                            }
                        }
                    }
                }
            },
            workingMemory = workingMemory
        )
        viewModelScope.launch {
            runner.run(goal, startRoute, fixedPlan = fixedPlan)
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
            state.showSettings || state.showMemory -> AppScreen.SETTINGS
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

    /**
     * Phase 2.1 — prepend learned-tip notes to the model prompt. The
     * displayed user message keeps the original text.
     */
    private fun withTips(prompt: String, tips: List<String>): String {
        if (tips.isEmpty()) return prompt
        return "ملاحظات من تصحيحات سابقة (التزم بها):\n" +
            tips.joinToString("\n") { "- $it" } + "\n\n$prompt"
    }

    private fun sendViaCloud(prompt: String, tips: List<String> = emptyList()) {
        val state = _ui.value
        // PII gateway: minimise + redact BEFORE anything leaves the device.
        // The cloud never sees real emails, phones, IDs, cards or keys.
        // Raw prompts are never logged.
        val rawHistory = state.messages.dropLast(1)
            .takeLast(10)
            .map { (if (it.role == Role.USER) "user" else "model") to it.text }
        val history = redactor.minimiseHistory(rawHistory)
        val promptRedaction = redactor.redact(withTips(prompt, tips))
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
                // Phase 3.0 — cloud reply latency (send → first/only reply).
                metricsStore.recordFirstResponseLatency(elapsed)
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

    private fun sendOnDevice(prompt: String, tips: List<String> = emptyList()) {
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
        // Phase 3.0 — first-token latency: send() → first Token update.
        val sendStartMs = System.currentTimeMillis()
        viewModelScope.launch {
            var firstTokenRecorded = false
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
                repository.generateFlow(model, withTips(prompt, tips), state.thinkingEnabled)
                    .collectLatest { update ->
                        when (update) {
                            is GenerationUpdate.Token -> {
                                // Patch 1: the parser emits "" while it
                                // buffers a thinking draft — that is not a
                                // first token. Record latency only for the
                                // first non-empty visible update.
                                if (!firstTokenRecorded && update.fullText.isNotEmpty()) {
                                    firstTokenRecorded = true
                                    metricsStore.recordFirstResponseLatency(
                                        System.currentTimeMillis() - sendStartMs
                                    )
                                }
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
