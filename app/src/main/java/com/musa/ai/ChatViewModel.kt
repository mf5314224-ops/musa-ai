package com.musa.ai

import android.app.Application
import android.content.Context
import android.util.Log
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
import com.musa.ai.agent.TurnIntent
import com.musa.ai.data.AgentLedger
import com.musa.ai.data.ChatHistoryStore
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
import com.musa.ai.metrics.GenerationTraceLog
import com.musa.ai.metrics.MetricsSnapshot
import com.musa.ai.metrics.MetricsStore
import com.musa.ai.metrics.TurnTrace
import com.musa.ai.privacy.PiiRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

enum class Role { USER, MODEL }
enum class Source { ON_DEVICE, CLOUD }

/** Fix 4 — dark-mode preference: follow the system, or force light / dark. */
enum class DarkModePreference { SYSTEM, LIGHT, DARK }

data class ChatMessage(
    val id: Long,
    val role: Role,
    val text: String,
    val isStreaming: Boolean = false,
    val source: Source = Source.ON_DEVICE,
    val stats: GenStats? = null,
    /**
     * Fix 2 (Refinement A) — latches true on the first character OUTSIDE
     * <think> and NEVER returns to false for this message. The UI shows
     * "…" only when `isStreaming && !hasVisibleContent`; once content has
     * been shown, an empty parser update must never blank the cell again.
     */
    val hasVisibleContent: Boolean = false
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
    val benchmarkRunning: Boolean = false,
    // Fix 4 — dark-mode preference (SYSTEM default: follow the system).
    val darkMode: DarkModePreference = DarkModePreference.SYSTEM
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        /** Fix 1 (Refinement 3) — DB write cadence while streaming (ms). */
        const val PERSIST_THROTTLE_MS = 400L

        /**
         * Fix 3 / Refinement C — analysis/comparison verbs: a short
         * question WITH one of these still deserves Thinking; without
         * them, a <6-word question is a direct answer, not a think.
         */
        private val ANALYSIS_WORDS = listOf(
            "قارن", "حلل", "اشرح", "لماذا", "كيف", "ما الفرق", "خطوات", "استنتج",
            "compare", "analyze", "explain", "why", "how", "difference", "steps"
        )
    }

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
    // Fix 1 — durable conversation history (chat_messages table).
    private val chatHistory: ChatHistoryStore =
        (application as? MusaApplication)?.chatHistoryStore ?: ChatHistoryStore(ledger)
    private val planner = Planner()

    private var nextId = 1L

    /**
     * Fix 1 (Correction D) — the ACTIVE conversation id. Every
     * conversation gets its own UUID; newChat() mints a new one and
     * LEAVES the old messages in Room (never deleted). On launch the
     * newest stored conversation is restored (see restoreConversation).
     * The id counter is seeded from Room's MAX(id) at launch, so ids
     * can never collide after a restart.
     */
    private var currentConversationId: String = UUID.randomUUID().toString()

    /** Fix 1 — throttle for the agent-path DB updates (see updateAgentMessage). */
    private var lastAgentPersistMs = 0L

    /**
     * Fix C (re-audit) — tool-call counter for the current agent run:
     * total times the library executed a MusaTools function across all
     * Reply generations in this run. Reset at the start of runAgentTask,
     * accumulated in generateFullText, read into the trace in RunFinished.
     * A Reply that spins the automatic tool-call loop shows up here as a
     * large count with an empty answer.
     */
    private var agentToolCallsTotal: Int = 0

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
            hfToken = prefs.getString("hf_token", "") ?: "",
            darkMode = runCatching {
                DarkModePreference.valueOf(
                    prefs.getString("dark_mode", DarkModePreference.SYSTEM.name)
                        ?: DarkModePreference.SYSTEM.name
                )
            }.getOrDefault(DarkModePreference.SYSTEM)
        )
    )
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    init {
        refreshDownloaded()
        refreshMemoryLists()
        restoreConversation()
    }

    /**
     * Fix 1 — restore the newest conversation from Room on launch, and
     * seed the id counter from Room's MAX(id) (Correction D — the
     * `nextId = 1L` restart collision is gone: a fresh launch starts
     * past every stored id). Rows left streaming by an app kill are
     * shown as incomplete (with an explicit marker) and marked finished
     * in the DB — never silently dropped. Skipped when the user already
     * sent a message before the restore finished (the live session is
     * newer). Restored messages keep their persisted stats line.
     */
    private fun restoreConversation() {
        viewModelScope.launch {
            try {
                // Correction D — seed the counter from the DB first, so
                // even an empty newest conversation cannot reuse an id.
                nextId = maxOf(nextId, (chatHistory.getMaxId() ?: 0L) + 1L)
                val latestId = chatHistory.getConversationIds().firstOrNull()
                    ?: return@launch
                currentConversationId = latestId
                val rows = chatHistory.observeMessages(latestId).first()
                if (rows.isEmpty()) return@launch
                if (_ui.value.messages.isNotEmpty()) return@launch
                val restored = rows.map { row ->
                    val interrupted = row.isStreaming
                    val base = ChatMessage(
                        id = row.id,
                        role = if (row.role == "USER") Role.USER else Role.MODEL,
                        text = row.text,
                        isStreaming = false,
                        source = if (row.source == "CLOUD") Source.CLOUD else Source.ON_DEVICE,
                        stats = if (row.statsElapsedMs != null) {
                            GenStats(row.statsElapsedMs, row.statsChars ?: row.text.length)
                        } else {
                            null
                        },
                        hasVisibleContent = row.text.isNotEmpty()
                    )
                    if (interrupted && row.role == "MODEL") {
                        base.copy(
                            text = (row.text.ifBlank { "— رسالة لم تكتمل" }) +
                                "\n\n(انقطع التوليد — أعد المحاولة)"
                        )
                    } else base
                }
                _ui.update { it.copy(messages = restored) }
                chatHistory.markInterruptedMessages()
            } catch (e: Exception) {
                // History is best-effort: a DB failure must never break chat.
            }
        }
    }

    /** Fix 4 — dark-mode preference (persisted, restored on launch). */
    fun setDarkMode(mode: DarkModePreference) {
        prefs.edit().putString("dark_mode", mode.name).apply()
        _ui.update { it.copy(darkMode = mode) }
    }

    /**
     * Fix 3 / Refinement C — per-turn Thinking decision.
     * - Chat default is OFF (the persisted toggle; Correction 1 — do NOT
     *   default Thinking ON for chat, it is still unreliable).
     * - Auto-disabled on models that are not thinking-capable (Qwen3 0.6B
     *   collapses inside thinking tags); the engine enforces this too.
     * - Short direct questions (<6 words, no analysis/comparison verb)
     *   skip Thinking: they need a direct answer, not a thinking draft.
     * The agent path passes its own [requested] flag (multi-step → ON).
     */
    private fun shouldUseThinking(prompt: String, requested: Boolean, model: ModelInfo): Boolean {
        if (!requested || !model.thinkingCapable) return false
        val words = prompt.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.size < 6 && ANALYSIS_WORDS.none { it in prompt }) return false
        return true
    }

    /** Fix 9 — trace text: PII-redacted (local only) + truncated. */
    private fun traceText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return try {
            redactor.redact(text).text.take(TurnTrace.MAX_TEXT_CHARS)
        } catch (e: Exception) {
            text.take(TurnTrace.MAX_TEXT_CHARS)
        }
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

    /**
     * Correction D — a new chat mints a NEW conversation id and clears
     * only the UI. Previous conversations stay in Room (never deleted
     * here) — they are restorable via getConversationIds() and are what
     * the drawer history will list. nextId stays monotonic (seeded from
     * Room's MAX(id) at launch).
     */
    fun newChat() {
        currentConversationId = UUID.randomUUID().toString()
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
        // Fix 9 — one diagnostic trace per turn (in-memory only).
        val trace = TurnTrace(
            requestId = UUID.randomUUID().toString(),
            conversationId = currentConversationId,
            modelId = state.selectedModel.id
        )
        trace.plannerInput = traceText(prompt)

        viewModelScope.launch {
            // Fix 1 — the user message is saved immediately (finished row).
            // Its source is the channel that will answer it.
            try {
                chatHistory.saveUserMessage(
                    userMsg.id,
                    currentConversationId,
                    prompt,
                    if (state.cloudEnabled && state.geminiKey.isNotBlank()) "CLOUD" else "ON_DEVICE"
                )
            } catch (e: Exception) {
                // Persistence is best-effort: a DB failure must never block the reply.
            }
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

            // Fix 7 + Correction B — the intent router is the SINGLE
            // decider (CHAT / ACTION / CALCULATION / NAVIGATION). Chat
            // goes straight to on-device/cloud chat (DirectChat bypass,
            // no Planner pass); every other intent enters the agent loop
            // with ONE plan computed here and passed in as fixedPlan, so
            // Planner.plan() only decomposes — it never re-classifies.
            // (Correction B note: Reflector was NOT the physics-refusal
            // culprit — the code never lets it replace a chat answer.
            // The refusal source is still open; the GenerationTrace +
            // the A/B/C/D device test will settle it.)
            val intent = planner.classifyTurn(prompt)
            trace.plannerOutput = "IntentRouter: $intent"
            when (intent) {
                TurnIntent.CHAT -> {
                    if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
                        sendViaCloud(prompt, tipsNote, trace)
                    } else {
                        sendOnDevice(prompt, tipsNote, trace)
                    }
                }
                else -> {
                    val plan = planner.plan(prompt, currentRoute(), tipsNote)
                    trace.plannerOutput = "IntentRouter: $intent; plan: " + traceText(
                        plan.subgoals.joinToString("; ") { "${it.id}:${it.description}" }
                    )
                    runAgentTask(prompt, fixedPlan = plan, tipsNote = tipsNote, trace = trace)
                }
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
        onFinished: ((AgentRunResult) -> Unit)? = null,
        trace: TurnTrace? = null
    ) {
        val agentMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "جارٍ تنفيذ المهمة…",
            isStreaming = true, source = Source.ON_DEVICE
        )
        _ui.update { it.copy(messages = it.messages + agentMsg) }
        trace?.route = "AGENT_TASK"
        // Fix C — reset the run-level tool-call counter (accumulated in
        // generateFullText, read into the trace in RunFinished).
        agentToolCallsTotal = 0
        // Fix 1 — the agent message row is created as streaming up front.
        viewModelScope.launch {
            try {
                chatHistory.startAssistantMessage(agentMsg.id, currentConversationId, "ON_DEVICE")
            } catch (e: Exception) {
            }
        }
        val startRoute = currentRoute()
        // Fix 3 — agent Thinking default (Correction 1): Thinking ON only
        // when the task needs multi-step planning (or the user enabled it).
        // The plan is computed here (same inputs the runner would use) so
        // the decision is available before the run starts.
        val effectivePlan = fixedPlan ?: planner.plan(goal, startRoute)
        val agentThinking = _ui.value.thinkingEnabled ||
            (effectivePlan.subgoals.size > 1 && _ui.value.selectedModel.thinkingCapable)
        trace?.thinkingEnabled = agentThinking
        val log = StringBuilder()
        if (tipsNote.isNotEmpty()) {
            log.append("💡 تم تطبيق ${tipsNote.size} نصيحة محفوظة من تصحيحاتك السابقة.\n")
            updateAgentMessage(agentMsg.id, log.toString())
        }
        val workingMemory = WorkingMemory()
        val runner = AgentRunner(
            operator = Operator(
                navigator = { route -> navigateTo(route) },
                modelReply = { prompt -> generateFullText(prompt, agentThinking) }
            ),
            ledger = ledger,
            currentScreenState = { currentScreenState() },
            onEvent = { event ->
                _ui.update { it.copy(checklist = workingMemory.items) }
                when (event) {
                    is AgentEvent.StepStarted -> {
                        // Fix 9 — trace the operator step (action + tool).
                        trace?.operatorAction = traceText(event.description)
                        val action = effectivePlan.subgoals
                            .firstOrNull { it.description == event.description }?.action
                        trace?.toolName = when (action) {
                            is AgentAction.Calculate -> "MusaTools.calculate"
                            is AgentAction.Percentage -> "MusaTools.percentage"
                            is AgentAction.CurrentTime -> "MusaTools.now"
                            is AgentAction.Navigate -> "navigator"
                            is AgentAction.Reply -> "modelReply"
                            is AgentAction.AskUser -> "askUser"
                            null -> null
                        }
                        trace?.reflectorInput = action?.let {
                            "expectsScreenChange=" + (it !is AgentAction.Calculate &&
                                it !is AgentAction.Percentage &&
                                it !is AgentAction.CurrentTime)
                        }
                        log.append("• ${event.description}\n")
                        updateAgentMessage(agentMsg.id, log.toString())
                    }
                    is AgentEvent.StepDone -> {
                        // Fix 9 — a finished step means the Reflector confirmed it.
                        trace?.toolResult = traceText(event.result)
                        trace?.reflectorOutput = "Confirmed"
                        log.append("  ✓ ${event.result}\n")
                        updateAgentMessage(agentMsg.id, log.toString())
                    }
                    is AgentEvent.StepFailed -> {
                        trace?.reflectorOutput = "Failed: ${event.error}"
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
                                        it.copy(text = finalText, isStreaming = false, hasVisibleContent = finalText.isNotEmpty())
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
                        // Fix 1 — complete the persisted row (stats only;
                        // the agent-run link is not a column anymore —
                        // Correction C schema — the run summary is in the
                        // message text itself).
                        viewModelScope.launch {
                            try {
                                chatHistory.completeAssistantMessage(agentMsg.id, finalText)
                            } catch (e: Exception) {
                            }
                        }
                        // Fix 9 — close the trace (Fix 7's evidence: the
                        // plan + operator + reflector trail for this turn).
                        trace?.displayedFinalOutput = traceText(finalText)
                        trace?.visibleCharCount = finalText.length
                        // Fix C — tool-call counter for this run (0 means
                        // the library never executed a MusaTools function;
                        // a large count with an empty Reply proves the
                        // automatic tool-call loop).
                        trace?.toolCallCount = agentToolCallsTotal
                        trace?.finishTimeMs = System.currentTimeMillis()
                        trace?.finishReason = if (result.completed) "COMPLETED" else "AGENT_FAILED"
                        trace?.let { GenerationTraceLog.add(it.toTrace()) }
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
            runner.run(goal, startRoute, fixedPlan = effectivePlan)
        }
    }

    private fun updateAgentMessage(id: Long, text: String) {
        _ui.update { s ->
            s.copy(
                messages = s.messages.map { if (it.id == id) it.copy(text = text) else it }
            )
        }
        // Fix 1 (Refinement 3) — throttled mid-run DB update (~400 ms).
        val now = System.currentTimeMillis()
        if (now - lastAgentPersistMs >= PERSIST_THROTTLE_MS) {
            lastAgentPersistMs = now
            viewModelScope.launch {
                try {
                    chatHistory.updateAssistantContent(id, text)
                } catch (e: Exception) {
                }
            }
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

    /**
     * One full on-device reply, for the agent loop's Reply action.
     * [thinking] is the agent path's requested flag (multi-step → ON);
     * [shouldUseThinking] still applies the per-turn rules (capable
     * model, no Thinking for short direct questions).
     */
    private suspend fun generateFullText(prompt: String, thinking: Boolean): Result<String> {
        val state = _ui.value
        val model = state.selectedModel
        val useThinking = shouldUseThinking(prompt, thinking, model)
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
            // Correction B(2): the agent loop's Reply action uses the
            // AGENT conversation (agent prompt + tools); direct chat uses
            // CHAT (chat prompt, no tools).
            repository.generateFlow(model, prompt, useThinking, ConversationMode.AGENT).collect { update ->
                if (update is GenerationUpdate.Token) fullText = update.fullText
                // P0 fix (build61) — Done carries the final text; ignoring
                // it meant a flow that completed with zero Token updates
                // returned a successful EMPTY reply, which the agent path
                // then persisted as a bare-empty completed row.
                // Re-audit guard (same as streamOnDeviceOnce): never let a
                // blank Done flush blank a good answer from the Tokens.
                if (update is GenerationUpdate.Done) {
                    if (update.finalText.isNotBlank()) fullText = update.finalText
                }
            }
            // Fix C — tool-call counter (re-audit): how many times the
            // library actually executed one of MusaTools' functions during
            // this generation. Read after the collect returns; also read
            // in the catch below, so a failed generation keeps its count.
            agentToolCallsTotal += MusaTools.toolCallCount
            // P0 fix — a generation with no visible output is a FAILURE,
            // never a successful empty string.
            if (fullText.isBlank()) {
                Result.failure(IllegalStateException("Empty generation (no visible output)"))
            } else {
                Result.success(fullText)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // P0 fix — surface native Errors as failures, never as empty success.
            // Fix C — keep the tool-call count even for a failed generation.
            agentToolCallsTotal += MusaTools.toolCallCount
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

    private fun sendViaCloud(prompt: String, tips: List<String> = emptyList(), trace: TurnTrace? = null) {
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
        trace?.route = "CLOUD"
        trace?.thinkingEnabled = false // Cloud replies never use on-device Thinking.
        // Fix 1 — the cloud reply row is created as streaming up front.
        viewModelScope.launch {
            try {
                chatHistory.startAssistantMessage(modelMsg.id, currentConversationId, "CLOUD")
            } catch (e: Exception) {
            }
        }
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
                    stats = GenStats(elapsed, text.length),
                    hasVisibleContent = text.isNotBlank()
                )
                _ui.update { s ->
                    s.copy(
                        messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                        isGenerating = false
                    )
                }
                // Fix 1 — complete the persisted row (with stats).
                viewModelScope.launch {
                    try {
                        chatHistory.completeAssistantMessage(
                            modelMsg.id, done.text, statsElapsedMs = elapsed, statsChars = text.length
                        )
                    } catch (e: Exception) {
                    }
                }
                // Fix 9 — close the trace.
                trace?.displayedFinalOutput = traceText(done.text)
                trace?.visibleCharCount = done.text.length
                trace?.emptyFinal = false
                trace?.finishTimeMs = System.currentTimeMillis()
                trace?.finishReason = "COMPLETED"
                trace?.let { GenerationTraceLog.add(it.toTrace()) }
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
                viewModelScope.launch {
                    try {
                        chatHistory.failAssistantMessage(modelMsg.id, done.text)
                    } catch (e: Exception) {
                    }
                }
                trace?.displayedFinalOutput = traceText(done.text)
                trace?.visibleCharCount = done.text.length
                trace?.emptyFinal = false
                trace?.errorType = e.message
                trace?.finishTimeMs = System.currentTimeMillis()
                trace?.finishReason = "CLOUD_ERROR"
                trace?.let { GenerationTraceLog.add(it.toTrace()) }
            }
        }
    }

    private fun sendOnDevice(prompt: String, tips: List<String> = emptyList(), trace: TurnTrace? = null) {
        val state = _ui.value
        val model = state.selectedModel
        val ctx = getApplication<Application>()
        if (!ModelManager.isDownloaded(ctx, model)) {
            val msg = ChatMessage(
                id = nextId++, role = Role.MODEL,
                text = "النموذج «${model.displayName}» غير محمّل بعد. حمّله أولاً من شاشة النماذج (زر التحميل)."
            )
            _ui.update { it.copy(messages = it.messages + msg, isGenerating = false) }
            viewModelScope.launch {
                try {
                    chatHistory.saveAssistantCompleted(msg.id, currentConversationId, msg.text, "ON_DEVICE")
                } catch (e: Exception) {
                }
            }
            trace?.route = "DIRECT_CHAT"
            trace?.thinkingEnabled = false // No generation ran.
            trace?.displayedFinalOutput = traceText(msg.text)
            trace?.visibleCharCount = msg.text.length
            trace?.emptyFinal = false
            trace?.finishTimeMs = System.currentTimeMillis()
            trace?.finishReason = "MODEL_NOT_DOWNLOADED"
            trace?.let { GenerationTraceLog.add(it.toTrace()) }
            return
        }
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "",
            isStreaming = true, source = Source.ON_DEVICE
        )
        _ui.update { it.copy(messages = it.messages + modelMsg) }
        trace?.route = "DIRECT_CHAT"
        // Fix 1 — the assistant row is created as streaming up front.
        viewModelScope.launch {
            try {
                chatHistory.startAssistantMessage(modelMsg.id, currentConversationId, "ON_DEVICE")
            } catch (e: Exception) {
            }
        }
        // Phase 3.0 — first-token latency: send() → first Token update.
        val sendStartMs = System.currentTimeMillis()
        viewModelScope.launch {
            try {
                runOnDeviceAttempts(prompt, tips, modelMsg, sendStartMs, trace)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // P0 safety net — no generation turn may ever die silently
                // (or crash) leaving a streaming row behind: surface the
                // real error as a completed failure row.
                val errorText = "تعذّر توليد الرد: ${e.message ?: e.javaClass.simpleName}"
                Log.e("MusaChat", "runOnDeviceAttempts escaped: ${e.message}", e)
                try {
                    chatHistory.completeAssistantMessage(modelMsg.id, errorText)
                } catch (_: Exception) {
                }
                finishModelMessage(modelMsg.id, errorText, null, isError = true, error = e.message)
                trace?.finishReason = "FAILED"
                trace?.errorType = e.javaClass.simpleName
                trace?.finishTimeMs = System.currentTimeMillis()
                trace?.let { GenerationTraceLog.add(it.toTrace()) }
                _ui.update { it.copy(isGenerating = false) }
            }
        }
    }

    /** One streaming attempt's outcome (Fix 6 silent Thinking fallback). */
    private sealed interface StreamOutcome {
        data class Ok(val text: String, val stats: GenStats) : StreamOutcome
        /**
         * No visible text (empty final, or the thinking loop overflowed
         * its budget). [stats] is still carried when Done arrived, so
         * the trace records the raw char count of the empty attempt.
         */
        data class Empty(val reason: String, val stats: GenStats? = null) : StreamOutcome
        data class Failed(val displayText: String, val error: String?) : StreamOutcome
    }

    /**
     * Streams an on-device reply with the silent Thinking fallback (Fix 6
     * / Refinement C): if the first attempt ends empty — the model emitted
     * only thinking, which the parser hid — or the thinking loop overflows
     * its budget, retry ONCE with Thinking OFF on the SAME message cell.
     * A bare empty cell is never left as a completed reply: after the
     * retry a short fallback text is shown instead.
     */
    private suspend fun runOnDeviceAttempts(
        prompt: String,
        tips: List<String>,
        modelMsg: ChatMessage,
        sendStartMs: Long,
        trace: TurnTrace?
    ) {
        val model = _ui.value.selectedModel
        var thinkingForTurn = shouldUseThinking(prompt, _ui.value.thinkingEnabled, model)
        trace?.thinkingEnabled = thinkingForTurn
        var attempt = 0
        while (attempt < 2) {
            val outcome = streamOnDeviceOnce(
                model, prompt, tips, thinkingForTurn, modelMsg, sendStartMs,
                recordFirstToken = attempt == 0, trace = trace
            )
            when (outcome) {
                is StreamOutcome.Ok -> {
                    val finalText = outcome.text.ifBlank {
                        "لم أستطع توليد رد واضح. جرّب إعادة المحاولة."
                    }
                    finishModelMessage(modelMsg.id, finalText, outcome.stats, isError = false)
                    trace?.displayedFinalOutput = traceText(finalText)
                    // Fix 9 — counts, not text: rawCharCount is the raw
                    // generated length (thinking included); no raw text
                    // (and no thinking text) is ever stored in a trace.
                    trace?.rawCharCount = outcome.stats.chars
                    trace?.visibleCharCount = finalText.length
                    // Fix C — tool-call counter for this generation.
                    trace?.toolCallCount = outcome.stats.toolCalls
                    trace?.emptyFinal = false
                    trace?.finishTimeMs = System.currentTimeMillis()
                    trace?.finishReason = if (attempt == 0) "COMPLETED" else "COMPLETED_AFTER_THINKING_RETRY"
                    trace?.let { GenerationTraceLog.add(it.toTrace()) }
                    viewModelScope.launch {
                        try {
                            chatHistory.completeAssistantMessage(
                                modelMsg.id, finalText,
                                statsElapsedMs = outcome.stats.elapsedMs,
                                statsChars = finalText.length
                            )
                        } catch (e: Exception) {
                        }
                    }
                    return
                }
                is StreamOutcome.Empty -> {
                    // Correction F — log the empty output CLEARLY and do
                    // NOT treat it as success: the trace records
                    // emptyFinal + the retry reason, never COMPLETED.
                    Log.w(
                        "MusaChat",
                        "Empty Output: requestId=${trace?.requestId} " +
                            "reason=${outcome.reason} " +
                            "thinkingWas=$thinkingForTurn attempt=$attempt"
                    )
                    trace?.emptyFinal = true
                    trace?.rawCharCount = outcome.stats?.chars
                    trace?.visibleCharCount = 0
                    // Fix C — tool-call counter (null when Done never
                    // arrived, i.e. no engine stats exist for this turn).
                    trace?.toolCallCount = outcome.stats?.toolCalls
                    trace?.finishTimeMs = System.currentTimeMillis()
                    if (thinkingForTurn && attempt == 0) {
                        // Silent fallback: one retry with Thinking OFF.
                        trace?.finishReason = if (outcome.reason == "THINKING_OVERFLOW") {
                            "THINKING_OVERFLOW_RETRY"
                        } else {
                            "EMPTY_THINKING_RETRY"
                        }
                        repository.newSession()
                        resetStreamingCell(modelMsg.id)
                        thinkingForTurn = false
                        attempt++
                        continue
                    }
                    val fallback = "لم يصل رد واضح. جرّب إعادة المحاولة."
                    finishModelMessage(modelMsg.id, fallback, null, isError = false)
                    trace?.displayedFinalOutput = traceText(fallback)
                    trace?.finishReason = "EMPTY_AFTER_RETRY"
                    trace?.let { GenerationTraceLog.add(it.toTrace()) }
                    viewModelScope.launch {
                        try {
                            chatHistory.completeAssistantMessage(modelMsg.id, fallback)
                        } catch (e: Exception) {
                        }
                    }
                    return
                }
                is StreamOutcome.Failed -> {
                    finishModelMessage(modelMsg.id, outcome.displayText, null, isError = true, error = outcome.error)
                    trace?.displayedFinalOutput = traceText(outcome.displayText)
                    trace?.visibleCharCount = outcome.displayText.length
                    trace?.emptyFinal = false
                    trace?.errorType = outcome.error
                    trace?.finishTimeMs = System.currentTimeMillis()
                    trace?.finishReason = "ERROR"
                    trace?.let { GenerationTraceLog.add(it.toTrace()) }
                    viewModelScope.launch {
                        try {
                            chatHistory.failAssistantMessage(modelMsg.id, outcome.displayText)
                        } catch (e: Exception) {
                        }
                    }
                    return
                }
            }
        }
    }

    /** Finalize one model message cell (text + stats + generating flag). */
    private fun finishModelMessage(
        id: Long,
        text: String,
        stats: GenStats?,
        isError: Boolean,
        error: String? = null
    ) {
        _ui.update { s ->
            s.copy(
                messages = s.messages.map {
                    if (it.id == id) {
                        it.copy(
                            text = text,
                            isStreaming = false,
                            stats = stats ?: it.stats,
                            hasVisibleContent = text.isNotEmpty()
                        )
                    } else it
                },
                isGenerating = false,
                engineState = if (isError) EngineState.ERROR else s.engineState,
                engineError = if (isError) error else s.engineError
            )
        }
    }

    /** Clear a streaming cell for the Thinking-OFF retry (same message id). */
    private fun resetStreamingCell(id: Long) {
        _ui.update { s ->
            s.copy(
                messages = s.messages.map {
                    if (it.id == id) it.copy(text = "", hasVisibleContent = false) else it
                }
            )
        }
    }

    /**
     * One streaming attempt. Returns Ok (with the final visible text),
     * Empty (nothing visible), or Failed.
     * The flicker guard (Fix 2) lives here: a Token update never replaces
     * visible content with an empty or SHORTER text mid-stream — a late
     * orphan `</think>` can make the parser return "" after content was
     * shown. The final text is taken from Done when it arrives non-blank,
     * else from the last non-blank Token text — no single dropped update
     * can empty a generation.
     *
     * Re-audit fix (2026-12-06): the old `.sample(40)` (Refinement A)
     * is REMOVED. `sample` does NOT flush its pending value when the
     * upstream closes (kotlinx-coroutines 1.8.1 Delay.kt — "the latest
     * element is not emitted if it does not fit into the sampling
     * window"), so the final `Done` update was dropped on essentially
     * every generation and `finalText` stayed "" even though the tokens
     * arrived. Token rate is ~5-6/s, so the 40 ms throttle was solving a
     * problem that does not exist; build52 ran this same path with no
     * sampler at all.
     */
    private suspend fun streamOnDeviceOnce(
        model: ModelInfo,
        prompt: String,
        tips: List<String>,
        thinking: Boolean,
        modelMsg: ChatMessage,
        sendStartMs: Long,
        recordFirstToken: Boolean,
        trace: TurnTrace? = null
    ): StreamOutcome {
        var firstTokenRecorded = !recordFirstToken
        var lastPersistMs = 0L
        if (!repository.isLoaded(model.id)) {
            _ui.update { it.copy(engineState = EngineState.LOADING) }
            val loaded = repository.loadModel(model, _ui.value.backend)
            if (loaded.isFailure) {
                val message = loaded.exceptionOrNull()?.message
                return StreamOutcome.Failed("تعذّر تشغيل النموذج: $message", message)
            }
            _ui.update { it.copy(engineState = EngineState.READY) }
        }
        return try {
            var finalText = ""
            // Last non-blank Token text — the fallback final text if Done
            // never arrives (see KDoc: a dropped Done must not empty a
            // generation that already streamed visible tokens).
            var lastTokenText = ""
            var finalStats: GenStats? = null
            // collectLatest: a new prompt cancels the old stream.
            // NO .sample() here: sample drops the final Done on upstream
            // close (no flush), which emptied every generation in build61+.
            repository.generateFlow(model, withTips(prompt, tips), thinking)
                .collectLatest { update ->
                    when (update) {
                        is GenerationUpdate.Token -> {
                            if (update.fullText.isNotBlank()) lastTokenText = update.fullText
                            // Patch 1: the parser emits "" while it
                            // buffers a thinking draft — that is not a
                            // first token. Record latency only for the
                            // first non-empty visible update.
                            if (!firstTokenRecorded && update.fullText.isNotEmpty()) {
                                firstTokenRecorded = true
                                trace?.firstTokenTimeMs = System.currentTimeMillis()
                                metricsStore.recordFirstResponseLatency(
                                    System.currentTimeMillis() - sendStartMs
                                )
                            }
                            _ui.update { s ->
                                s.copy(
                                    messages = s.messages.map {
                                        if (it.id == modelMsg.id) {
                                            val newText = when {
                                                update.fullText.isEmpty() && it.hasVisibleContent -> it.text
                                                it.hasVisibleContent && update.fullText.length < it.text.length -> it.text
                                                else -> update.fullText
                                            }
                                            it.copy(
                                                text = newText,
                                                hasVisibleContent = it.hasVisibleContent || update.fullText.isNotEmpty()
                                            )
                                        } else it
                                    }
                                )
                            }
                            // Fix 1 (Refinement 3) — throttled mid-stream
                            // DB update (~400 ms), same row, no new rows.
                            val now = System.currentTimeMillis()
                            if (now - lastPersistMs >= PERSIST_THROTTLE_MS) {
                                lastPersistMs = now
                                val snapshot = _ui.value.messages
                                    .firstOrNull { it.id == modelMsg.id }?.text ?: ""
                                viewModelScope.launch {
                                    try {
                                        chatHistory.updateAssistantContent(modelMsg.id, snapshot)
                                    } catch (e: Exception) {
                                    }
                                }
                            }
                        }
                        is GenerationUpdate.Done -> {
                            // Guard: a late orphan `</think>` can make the
                            // parser flush "" — never let Done blank a good
                            // answer accumulated from the Tokens.
                            if (update.finalText.isNotBlank()) finalText = update.finalText
                            finalStats = update.stats
                        }
                    }
                }
            // Finalize from Done if it arrived, else from the accumulated
            // Token text — the outcome must not depend on Done delivery.
            val effectiveFinal = finalText.ifBlank { lastTokenText }
            if (effectiveFinal.isBlank()) {
                StreamOutcome.Empty("EMPTY_FINAL", finalStats)
            } else {
                StreamOutcome.Ok(
                    effectiveFinal,
                    // Done carries engine stats; if it never arrived, the
                    // turn duration is the honest fallback (never 0 for a
                    // generation that visibly streamed).
                    finalStats ?: GenStats(
                        (System.currentTimeMillis() - sendStartMs).coerceAtLeast(0),
                        effectiveFinal.length
                    )
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ThinkingOverflowException) {
            StreamOutcome.Empty("THINKING_OVERFLOW")
        } catch (e: Throwable) {
            // P0 fix — a native failure is an Error, not an Exception:
            // catching Exception alone let it escape streamOnDeviceOnce
            // (the load call sits before the try) and kill the coroutine.
            StreamOutcome.Failed("حدث خطأ أثناء التوليد: ${e.message}", e.message)
        }
    }

    override fun onCleared() {
        repository.unload()
        super.onCleared()
    }
}
