package com.musa.ai

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.graphics.toArgb
import com.musa.ai.agent.AgentAction
import com.musa.ai.agent.AgentFiveToolsProofRunner
import com.musa.ai.agent.AgentToolInvocation
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedExecutionResult
import com.musa.ai.agent.DeviceControlAction
import com.musa.ai.agent.GuardedAgentRunnerBridge
import com.musa.ai.agent.RunnerStepCommand
import com.musa.ai.agent.RunnerStepOutcome
import com.musa.ai.agent.FiveToolsProofMatrixReport
import com.musa.ai.agent.ToolCallRequest
import com.musa.ai.agent.ToolExecutorPort
import com.musa.ai.agent.ToolResult
import com.musa.ai.core.security.AuditSettingsSnapshot
import com.musa.ai.core.security.SecurityAndDiagnosticsAuditor
import com.musa.ai.core.security.SecurityAuditReport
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
import com.musa.ai.cloud.CloudCallOutcome
import com.musa.ai.cloud.CloudError
import com.musa.ai.cloud.CloudModelClient
import com.musa.ai.cloud.CloudModels
import com.musa.ai.cloud.CloudProvider
import com.musa.ai.cloud.GeminiCloudModelClient
import com.musa.ai.cloud.OpenAiCompatibleCloudClient
import com.musa.ai.cloud.StoppableCloudClient
import com.musa.ai.agent.CloudPlanner
import com.musa.ai.agent.LocalPlanExecutor
import com.musa.ai.agent.screenmap.ScreenMapStores
import com.musa.ai.agent.PlanStep
import com.musa.ai.generation.GenerationTurnOwner
import com.musa.ai.ui.home.RealAgentActionBridge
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
import com.musa.ai.metrics.CloudLatencyLog
import com.musa.ai.metrics.GenerationTrace
import com.musa.ai.metrics.GenerationTraceLog
import com.musa.ai.metrics.MetricsSnapshot
import com.musa.ai.metrics.MetricsStore
import com.musa.ai.metrics.TurnTrace
import com.musa.ai.privacy.PiiRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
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
    val hasVisibleContent: Boolean = false,
    /**
     * C-038 — the model is currently in its thinking phase (or a
     * later chunk still carries thought). Set from
     * GenerationUpdate.ThinkingActive, which the engine drives
     * from the thought channel / thinking phase — not from a
     * fixed opening text. The UI shows the "still thinking"
     * indicator only while this is true AND the message is
     * streaming; it clears on every terminal state. Never
     * carries thought text.
     */
    val isThinking: Boolean = false
)

enum class EngineState { NOT_LOADED, LOADING, READY, ERROR }

sealed class DownloadState {
    object Idle : DownloadState()
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : DownloadState()
    /** Persistent download error (Gemini emulator fix): stays on the
     *  model's card as download-error-<id> until the next attempt —
     *  never a transient Snackbar that a slow emulator can miss. */
    data class Error(val message: String, val modelId: String? = null) : DownloadState()
    /**
     * C-047 — the download was cancelled by the user (or by leaving the
     * screen). This is NOT a failure: the .part is kept and the UI
     * offers resume with the exact kept byte count. [totalBytes] is the
     * last server-declared total seen during the download (catalog size
     * when no total was learned yet).
     */
    data class Cancelled(
        val modelId: String,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : DownloadState()
}

/**
 * Saving a cloud key when no local model is downloaded IS the
 * onboarding activation («تفعيل Gemini والبدء»): it must turn cloud
 * on and enter the chat, otherwise Back from Settings re-gates to
 * the welcome screen forever (CI 574 loop). With a downloaded local
 * model the chosen model stays in charge — saving a key never
 * silently switches away from it. The launch-time heal passes
 * [requireNeverEntered] so only a trapped first-run (key saved,
 * chat never reached) is auto-activated, never a returning user
 * who deliberately turned cloud off.
 */
internal fun shouldActivateCloudFromSavedKey(
    downloadedIdsEmpty: Boolean,
    cloudEnabled: Boolean,
    hasEnteredChat: Boolean,
    hasAnyKey: Boolean,
    requireNeverEntered: Boolean
): Boolean =
    downloadedIdsEmpty && !cloudEnabled && hasAnyKey &&
        (!requireNeverEntered || !hasEnteredChat)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val savedConversationIds: List<String> = emptyList(),
    val savedConversationTitles: Map<String, String> = emptyMap(),
    val input: String = "",
    val isGenerating: Boolean = false,
    val engineState: EngineState = EngineState.NOT_LOADED,
    val engineError: String? = null,
    val selectedModel: ModelInfo = ModelCatalog.DEFAULT,
    val downloadedIds: Set<String> = emptySet(),
    val downloadState: DownloadState = DownloadState.Idle,
    val downloadingModelId: String? = null,
    /**
     * C-047 — true once the user has reached the chat at least once
     * (a model downloaded, or cloud enabled). Once true, deleting the
     * last local model never yanks them back to the Download screen:
     * they stay in chat with a notice (ChatGPT §4). Persisted.
     */
    val hasEnteredChat: Boolean = false,
    /**
     * C-047 — kept partial-download bytes per model id (0/absent when
     * nothing is kept). Powers the "تم الاحتفاظ بـ X ميجا" resume line
     * on the Download screen and in Settings. Refreshed by
     * [ChatViewModel.refreshDownloaded].
     */
    val resumedBytes: Map<String, Long> = emptyMap(),
    val backend: BackendChoice = BackendChoice.AUTO_GPU,
    val thinkingEnabled: Boolean = false,
    val cloudEnabled: Boolean = false,
    val geminiKey: String = "",
    val openRouterKey: String = "",
    val groqKey: String = "",
    /**
     * C-033 — the cloud model used when cloud chat runs. This is
     * SEPARATE from [selectedModel] (the on-device model): picking a
     * cloud model never replaces the local model, and the local model
     * stays selected if cloud chat cannot run (e.g. no key).
     */
    val selectedCloudModelId: String = CloudModels.DEFAULT_ID,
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
    val showAgents: Boolean = false,
    val showDebate: Boolean = false,
    val showLiveWindow: Boolean = false,
    val showLinux: Boolean = false,
    val showPlugins: Boolean = false,
    val metricsSnapshot: MetricsSnapshot? = null,
    val benchmarkResults: List<BenchmarkResult> = emptyList(),
    val benchmarkRunning: Boolean = false,
    /**
     * C-038 — the latest generation traces (max 10, in-memory
     * only) for the Proof dashboard's advanced performance
     * section: thinking time / thought chars / retry trail /
     * cloud wait per turn. Refreshed when the dashboard opens.
     * This is where the thinking-metrics line lives now — it is
     * NEVER appended to a user-facing chat bubble anymore.
     */
    val recentTraces: List<GenerationTrace> = emptyList(),
    // Fix 4 — dark-mode preference (SYSTEM default: follow the system).
    val darkMode: DarkModePreference = DarkModePreference.SYSTEM,
    val queuedMessages: List<QueuedMessage> = emptyList(),
    val themePreset: MusaThemePreset = MusaThemePreset.OCEAN,
    val controlTier: PhoneControlTier = PhoneControlTier.CONFIRM_SENSITIVE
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

    // Stage-1 screen-map (Sico-GUI): on-device experience memory fed
    // by verified plan steps. Lazy so plain-Application tests that
    // never run a phone plan never touch the file.
    private val screenMap by lazy {
        ScreenMapStores.get(getApplication<Application>())
    }

    private var nextId = 1L

    /**
     * C-038 (C-033 follow-up) — the in-flight generation jobs.
     * [cloudJob] is the current cloud call, [generationJob] the
     * current on-device streaming launch. Both are cancelled by
     * [newChat] (leaving the conversation) so a request never
     * keeps running — or writes its answer into a conversation
     * the user already left. Cancelling [cloudJob] cancels the
     * OkHttp/HttpURLConnection call through the client's
     * CancellationException path (never swallowed, never
     * retried after cancel). The ViewModel's own clearing
     * cancels viewModelScope, which cancels both jobs too.
     */
    private var cloudJob: Job? = null
    private var generationJob: Job? = null

    /**
     * مالك دور التوليد (عقد موحد 2026-12-19): هوية لكل طلب، ونهاية
     * واحدة تصفّر isGenerating. مهلة أو رد متأخر لطلب قديم لا يلمس
     * طلبًا لاحقًا أبدًا.
     */
    private val turnOwner = GenerationTurnOwner()
    private var watchdogJob: Job? = null

    /** خطوات خطة متوقفة عند خطوة خطيرة بانتظار موافقة صريحة. */
    private var pendingPlanSteps: List<PlanStep> = emptyList()

    fun hasPendingPlanApproval(): Boolean = pendingPlanSteps.isNotEmpty()

    /**
     * النهاية الوحيدة لدور الإرسال: تصفّر isGenerating فقط إن كان
     * [requestId] ما زال الحالي. تُستدعى من invokeOnCompletion لعمل
     * الدور (finally فعلي) ومن المسارات المتزامنة بلا عمل.
     */
    private fun finishTurn(requestId: Long) {
        if (turnOwner.finish(requestId)) {
            watchdogJob?.cancel()
            _ui.update { it.copy(isGenerating = false) }
        }
    }

    /** ربط نهاية الدور باكتمال عمله مهما كانت طريقة انتهائه. */
    private fun attachTurnCompletion(requestId: Long) {
        val job = cloudJob ?: generationJob
        if (job == null) {
            finishTurn(requestId)
        } else {
            job.invokeOnCompletion { finishTurn(requestId) }
        }
    }
    /** C-047 — the in-flight model download, so the UI can cancel it. */
    private var downloadJob: Job? = null
    /** Background model warm-up (preload) job; never blocks the UI. */
    private var warmUpJob: Job? = null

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
            geminiKey = SecureKeyStore.read(application, "gemini_key"),
            openRouterKey = SecureKeyStore.read(application, "openrouter_key"),
            groqKey = SecureKeyStore.read(application, "groq_key"),
            // C-033 — a stored id outside the registry (e.g. the
            // voice-only Live model, or a typo) falls back to the default.
            selectedCloudModelId = prefs.getString("selected_cloud_model", CloudModels.DEFAULT_ID)
                ?.takeIf { CloudModels.isTextChatModel(it) } ?: CloudModels.DEFAULT_ID,
            hfToken = SecureKeyStore.read(application, "hf_token"),
            hasEnteredChat = prefs.getBoolean("has_entered_chat", false),
            darkMode = runCatching {
                DarkModePreference.valueOf(
                    prefs.getString("dark_mode", DarkModePreference.SYSTEM.name)
                        ?: DarkModePreference.SYSTEM.name
                )
            }.getOrDefault(DarkModePreference.SYSTEM),
            themePreset = runCatching { MusaThemePreset.valueOf(prefs.getString("theme_preset", MusaThemePreset.OCEAN.name) ?: MusaThemePreset.OCEAN.name) }.getOrDefault(MusaThemePreset.OCEAN),
            controlTier = runCatching { PhoneControlTier.valueOf(prefs.getString("control_tier", PhoneControlTier.CONFIRM_SENSITIVE.name) ?: PhoneControlTier.CONFIRM_SENSITIVE.name) }.getOrDefault(PhoneControlTier.CONFIRM_SENSITIVE)
        )
    )
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    // ---- Gemini Batch3 blocks 81/82, adapted to the real ViewModel ----
    // No container/toolRegistry/emitSnackbar/settingsState/offline queue
    // exists here. The proof runner is fed a local ToolExecutorPort that
    // executes REAL in-app operations (UI navigation state, a cache file,
    // draft input, MusaTools calculate/now) and reports SHA-256 state
    // fingerprints before/after each step — the runner itself rejects a
    // state-changing step whose fingerprint did not change, so a fake
    // success cannot pass. Snackbar is replaced by [batch3Notice] plus a
    // contract-markdown chat message (rendered as a card by ChatScreen).
    private val _fiveToolsProof = MutableStateFlow<FiveToolsProofMatrixReport?>(null)
    val fiveToolsProof: StateFlow<FiveToolsProofMatrixReport?> = _fiveToolsProof.asStateFlow()

    private val _securityAudit = MutableStateFlow<SecurityAuditReport?>(null)
    val securityAudit: StateFlow<SecurityAuditReport?> = _securityAudit.asStateFlow()

    private val _batch3Notice = MutableStateFlow<String?>(null)
    val batch3Notice: StateFlow<String?> = _batch3Notice.asStateFlow()

    private var fiveToolsProofJob: Job? = null

    // ---- Gemini Batch6: guarded tool execution wiring ----
    // No AppContainer/ToolRegistry exists in this repo; MainActivity
    // owns the shared AgentApprovalCoordinator (sheet) and injects the
    // GuardedAgentToolExecutor here. The five-tools proof port below is
    // the real tool-execution entry: READ_ONLY runs directly, while
    // MUTATING/EXTERNAL_COMM/DESTRUCTIVE suspend on the approval sheet
    // and consume the one-time token before the raw tool runs. Until
    // attached (unit tests / previews) the raw port is used unchanged.
    @Volatile
    private var guardedToolExecutor: GuardedAgentToolExecutor? = null

    fun attachGuardedToolExecutor(executor: GuardedAgentToolExecutor) {
        guardedToolExecutor = executor
    }

    // Batch7: unified execution gate for Accessibility/device actions
    // and runner steps. MainActivity injects the shared bridge (same
    // coordinator/sheet as the tool gate). Device actions have no
    // other entry point in this ViewModel: anything that wants to tap,
    // type, swipe, launch, or run a device command must come through
    // executeGuardedDeviceAction, where MUTATING / EXTERNAL_COMM /
    // DESTRUCTIVE suspend on the approval sheet and a denial halts
    // (shouldHaltLoop) with no automatic retry. Until attached, this
    // fails closed instead of touching the device raw.
    @Volatile
    private var guardedAgentRunnerBridge: GuardedAgentRunnerBridge? = null

    fun attachGuardedAgentRunnerBridge(bridge: GuardedAgentRunnerBridge) {
        guardedAgentRunnerBridge = bridge
    }

    suspend fun executeGuardedDeviceAction(
        taskId: String,
        action: DeviceControlAction,
        summaryAr: String? = null
    ): RunnerStepOutcome {
        val bridge = guardedAgentRunnerBridge
            ?: return RunnerStepOutcome(
                succeeded = false,
                riskTier = com.musa.ai.agent.ActionRiskTier.MUTATING,
                requiredApproval = true,
                outputOrReason = "بوابة الموافقة الموحدة غير مربوطة بعد — تم إيقاف التنفيذ احترازيًا.",
                shouldHaltLoop = true
            )
        return bridge.executeStep(
            RunnerStepCommand.DeviceStep(
                taskId = taskId,
                action = action,
                summaryAr = summaryAr
            )
        )
    }

    private fun guardedProofExecutor(): ToolExecutorPort {
        val raw = inAppProofExecutor()
        val guarded = guardedToolExecutor ?: return raw
        return ToolExecutorPort { req: ToolCallRequest ->
            var captured: ToolResult? = null
            when (
                val outcome = guarded.execute(
                    AgentToolInvocation(
                        taskId = req.conversationId,
                        toolName = req.toolName,
                        targetAppOrResource = "داخل تطبيق موسى AI",
                        summaryAr = "تنفيذ أداة ${req.toolName} ضمن إثبات الأدوات الخمس",
                        args = req.args
                    )
                ) {
                    captured = raw.execute(req)
                    req.toolName
                }
            ) {
                is GuardedExecutionResult.Executed -> captured ?: ToolResult.Failure(
                    code = "NO_RESULT",
                    reasonAr = "نُفّذت الأداة دون نتيجة موثقة."
                )
                is GuardedExecutionResult.Denied -> ToolResult.Failure(
                    code = "APPROVAL_DENIED",
                    reasonAr = outcome.reasonAr
                )
            }
        }
    }

    fun onRunFiveToolsE2eProof() {
        if (fiveToolsProofJob?.isActive == true) return
        val savedInput = _ui.value.input
        fiveToolsProofJob = viewModelScope.launch {
            try {
                val runner = AgentFiveToolsProofRunner(guardedProofExecutor())
                val report = withContext(Dispatchers.IO) {
                    runner.runFullProofSuite(conversationId = currentConversationId)
                }
                _fiveToolsProof.value = report
                _batch3Notice.value =
                    "إثبات الأدوات الخمس: ${report.passedCount}/${report.totalCount} (${report.totalDurationMs}ms)"
                _ui.update { s ->
                    s.copy(
                        input = savedInput,
                        messages = s.messages + ChatMessage(
                            id = nextId++,
                            role = Role.MODEL,
                            text = report.toContractMarkdown()
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _batch3Notice.value = "تعذّر تشغيل إثبات الأدوات الخمس: ${e.message ?: e.javaClass.simpleName}"
                _ui.update { it.copy(input = savedInput) }
            }
        }
    }

    /** Real in-app executor: every step mutates/verifies actual state. */
    private fun inAppProofExecutor(): ToolExecutorPort {
        val proofFile = java.io.File(
            getApplication<Application>().cacheDir, "batch3_proof.txt"
        )
        fun stateHash(): String {
            val s = _ui.value
            val fileText = runCatching {
                if (proofFile.exists()) proofFile.readText() else "<absent>"
            }.getOrDefault("<unreadable>")
            val raw = listOf(
                "settings=${s.showSettings}", "dashboard=${s.showDashboard}",
                "memory=${s.showMemory}", "input=${s.input}",
                "messages=${s.messages.size}", "file=$fileText"
            ).joinToString("|")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(12)
        }
        return ToolExecutorPort { req: ToolCallRequest ->
            val started = System.currentTimeMillis()
            val before = stateHash()
            try {
                val evidence = when (req.toolName) {
                    "read_screen" -> {
                        val tools = MusaTools()
                        val calc = tools.calculate(6.0, "*", 7.0)
                        check(calc == 42.0) { "MusaTools.calculate أعاد $calc" }
                        "uiStateHash=$before messages=${_ui.value.messages.size} " +
                            "calc(6*7)=$calc now=${tools.now()}"
                    }
                    "open_app" -> {
                        // Real in-app navigation to Settings (dashboard
                        // keeps precedence in MainActivity, so the user
                        // is not yanked away from the proof screen).
                        _ui.update { it.copy(showSettings = true) }
                        "showSettings=true query=${req.args["query"].orEmpty()}"
                    }
                    "tap_element" -> {
                        val target = req.args["text"].orEmpty()
                        proofFile.writeText(
                            "tapped=$target@${System.currentTimeMillis()}\n"
                        )
                        val readBack = proofFile.readText()
                        check(readBack.contains("tapped=$target")) {
                            "قراءة ملف الإثبات لا تطابق النقر"
                        }
                        "proofFile=${proofFile.name} bytes=${proofFile.length()} target=$target"
                    }
                    "input_text" -> {
                        val text = req.args["text"].orEmpty()
                        _ui.update { it.copy(input = text) }
                        proofFile.appendText(
                            "input=$text@${System.currentTimeMillis()}\n"
                        )
                        check(_ui.value.input == text) { "مسودة الإدخال لم تتغير" }
                        "draftInput=$text chars=${text.length}"
                    }
                    "navigate_system" -> {
                        // BACK: leave Settings, clear the proof draft.
                        _ui.update { it.copy(showSettings = false, input = "") }
                        proofFile.appendText(
                            "back@${System.currentTimeMillis()}\n"
                        )
                        "action=${req.args["action"].orEmpty()} showSettings=false"
                    }
                    else -> return@ToolExecutorPort ToolResult.Failure(
                        code = "UNKNOWN_TOOL",
                        reasonAr = "أداة غير معروفة: ${req.toolName}",
                        durationMs = System.currentTimeMillis() - started
                    )
                }
                ToolResult.Success(
                    verified = true,
                    beforeHash = before,
                    afterHash = stateHash(),
                    evidence = evidence,
                    durationMs = (System.currentTimeMillis() - started).coerceAtLeast(0L)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolResult.Failure(
                    code = "EXECUTION_FAILED",
                    reasonAr = e.message ?: e.javaClass.simpleName,
                    durationMs = (System.currentTimeMillis() - started).coerceAtLeast(0L)
                )
            }
        }
    }

    fun onRunSecurityAndAccessibilityAudit() {
        viewModelScope.launch {
            val s = _ui.value
            val report = withContext(Dispatchers.IO) {
                SecurityAndDiagnosticsAuditor.runAudit(
                    settings = AuditSettingsSnapshot(
                        // No FastAPI/relay endpoints or app blocklist exist
                        // in the real settings — empty is the honest value
                        // (blocklist emptiness correctly reports WARN).
                        fastApiBaseUrl = "",
                        relayWebhookUrl = "",
                        appBlocklist = emptySet(),
                        confirmationLevelName = when (s.controlTier) {
                            PhoneControlTier.CONFIRM_EACH -> "STRICT"
                            PhoneControlTier.CONFIRM_SENSITIVE -> "BALANCED"
                            PhoneControlTier.TRUSTED -> "RELAXED"
                        },
                        accentArgb = s.themePreset.seed.toArgb().toLong() and 0xFFFFFFFFL,
                        configuredTlsPinField = null,
                        minTouchTargetDp = 48
                    ),
                    // No offline-command queue exists in the real code.
                    storedApprovalTokens = emptyList(),
                    recentLogSamples = s.recentTraces.map {
                        "route=${it.route} finish=${it.finishReason} model=${it.modelId}"
                    } + listOfNotNull(s.engineError),
                    isAccessibilityEnabled = isAccessibilityServiceEnabled(),
                    isCaptureSessionActive = s.showLiveWindow
                )
            }
            _securityAudit.value = report
            _batch3Notice.value =
                "مسح الأمان والتباين: PASS=${report.passedCount} • WARN=${report.warnCount} • FAIL=${report.failCount}"
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val app = getApplication<Application>()
        val enabled = runCatching {
            android.provider.Settings.Secure.getString(
                app.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull().orEmpty()
        return enabled.split(':').any { it.startsWith(app.packageName + "/") }
    }

    /**
     * Block 82, adapted: no diagnostics-text builder existed in this
     * ViewModel, so this exposes one. It never includes API keys (only
     * whether cloud is on) and appends the redacted audit when present.
     */
    fun diagnosticsText(): String {
        val s = _ui.value
        return buildString {
            appendLine("=== Musa AI diagnostics ===")
            appendLine("engine=${s.engineState} model=${s.selectedModel.id} backend=${s.backend}")
            appendLine("cloudEnabled=${s.cloudEnabled} cloudModel=${s.selectedCloudModelId}")
            appendLine("messages=${s.messages.size} generating=${s.isGenerating}")
            appendLine("controlTier=${s.controlTier} themePreset=${s.themePreset}")
            _fiveToolsProof.value?.let { rep ->
                appendLine(
                    "fiveToolsProof=${rep.passedCount}/${rep.totalCount} (${rep.totalDurationMs}ms)"
                )
            }
            _securityAudit.value?.let { audit ->
                appendLine(audit.toRedactedText())
            }
        }
    }

    init {
        runCatching { SecureKeyStore.migrate(application) }
        viewModelScope.launch { _ui.collect { if (!it.isGenerating) drainQueueIfIdle() } }
        refreshDownloaded()
        // CI 574 heal: an install trapped by the old save-key-only
        // path (key stored, cloud off, chat never entered, no local
        // model) activates cloud on launch instead of showing the
        // welcome screen again — no need to re-save the key.
        activateCloudFromSavedKey(null, requireNeverEntered = true)
        // Speed: preload the selected downloaded model in the
        // background so the first send does not pay engine load.
        // Skipped when cloud answers (local load would waste RAM).
        if (!_ui.value.cloudEnabled) warmUpModel()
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
                val ids = chatHistory.getConversationIds()
                val titles = chatHistory.getConversationTitles()
                _ui.update { it.copy(savedConversationIds = ids, savedConversationTitles = titles) }
                // محمود: عند فتح التطبيق تبدأ محادثة جديدة دائمًا.
                // المحادثات القديمة محفوظة في الشريط الجانبي.
                currentConversationId = UUID.randomUUID().toString()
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
    fun setThemePreset(p: MusaThemePreset) { prefs.edit().putString("theme_preset", p.name).apply(); _ui.update { it.copy(themePreset = p) } }
    fun setControlTier(tier: PhoneControlTier) { prefs.edit().putString("control_tier", tier.name).apply(); _ui.update { it.copy(controlTier = tier) } }
    fun removeQueued(id: Long) { _ui.update { it.copy(queuedMessages = it.queuedMessages.filterNot { q -> q.id == id }) } }
    /**
     * إيقاف حقيقي فوري: يصل للمحرك المحلي خارج قفله (cancelProcess)
     * ويقطع مقبس السحابة، ثم يلغي الأعمال ويبطل هوية الدور حتى لا
     * يلمس رد متأخر دورًا لاحقًا. الرسائل المنتظرة تبقى.
     */
    fun interruptGeneration() {
        turnOwner.invalidateCurrent()
        watchdogJob?.cancel()
        repository.requestStop()
        (cloudClient as? StoppableCloudClient)?.requestStop()
        openAiCloudClient.requestStop()
        cloudJob?.cancel(); generationJob?.cancel()
        _ui.update { s -> s.copy(isGenerating = false, messages = s.messages.map { if (it.isStreaming) it.copy(isStreaming = false, isThinking = false, text = it.text.ifBlank { "— تم الإيقاف" }) else it }) }
    }
    fun sendQueuedNow(id: Long) {
        val item = _ui.value.queuedMessages.firstOrNull { it.id == id } ?: return
        removeQueued(id); interruptGeneration()
        _ui.update { it.copy(input = item.text) }; send()
    }
    private var drainingQueue = false
    private fun drainQueueIfIdle() {
        val s = _ui.value
        if (drainingQueue || s.isGenerating || s.benchmarkRunning || s.queuedMessages.isEmpty()) return
        drainingQueue = true
        val next = s.queuedMessages.first()
        _ui.update { it.copy(queuedMessages = it.queuedMessages.drop(1), input = next.text) }
        drainingQueue = false; send()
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
        val downloaded = ModelManager.downloadedModels(ctx).map { m -> m.id }.toSet()
        val resumed = ModelCatalog.ALL.associate { model ->
            model.id to ModelManager.downloadedPartBytes(ctx, model)
        }.filterValues { it > 0 }
        _ui.update {
            it.copy(downloadedIds = downloaded, resumedBytes = resumed)
        }
        if (downloaded.isNotEmpty()) markEnteredChat()
    }

    /**
     * Model warm-up: preload the selected model into the engine in
     * the background (measured into MetricsStore). No-op when the
     * model is not downloaded, already loaded/loading, or a
     * generation is running. Failure is silent (state back to
     * NOT_LOADED) — the normal send path retries the load and
     * reports honestly there. Never downloads anything.
     */
    fun warmUpModel() {
        val state = _ui.value
        val model = state.selectedModel
        if (state.isGenerating || state.engineState == EngineState.LOADING) return
        if (model.id !in state.downloadedIds) return
        if (repository.isLoaded(model.id)) {
            _ui.update { it.copy(engineState = EngineState.READY) }
            return
        }
        warmUpJob?.cancel()
        warmUpJob = viewModelScope.launch {
            _ui.update { it.copy(engineState = EngineState.LOADING, engineError = null) }
            val started = System.currentTimeMillis()
            val loaded = repository.loadModel(model, _ui.value.backend)
            // A model/backend switch during warm-up wins: only
            // publish READY if this model is still the selected one.
            if (_ui.value.selectedModel.id != model.id) return@launch
            if (loaded.isSuccess) {
                metricsStore.recordWarmUp(System.currentTimeMillis() - started)
                _ui.update { it.copy(engineState = EngineState.READY, engineError = null) }
            } else {
                Log.w("MusaWarmUp", "warm-up failed for ${model.id}: ${loaded.exceptionOrNull()?.message}")
                _ui.update { it.copy(engineState = EngineState.NOT_LOADED) }
            }
        }
    }

    /**
     * C-047 — the user has reached the chat at least once. Once true,
     * deleting the last local model never re-gates them to the Download
     * screen (ChatGPT §4). Persisted so a returning user is never
     * re-gated, even after an app restart.
     */
    private fun markEnteredChat() {
        if (!_ui.value.hasEnteredChat) {
            prefs.edit().putBoolean("has_entered_chat", true).apply()
            _ui.update { it.copy(hasEnteredChat = true) }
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

    fun toggleAgents(show: Boolean) {
        _ui.update { it.copy(showAgents = show) }
    }

    fun toggleDebate(show: Boolean) {
        _ui.update { it.copy(showDebate = show) }
    }

    fun toggleLiveWindow(show: Boolean) {
        _ui.update { it.copy(showLiveWindow = show) }
    }

    fun toggleLinux(show: Boolean) {
        _ui.update { it.copy(showLinux = show) }
    }

    fun togglePlugins(show: Boolean) {
        _ui.update { it.copy(showPlugins = show) }
    }

    /** Phase 3.0 — reload the metrics snapshot from the ledger. */
    fun refreshMetrics() {
        viewModelScope.launch {
            try {
                val snapshot = metricsStore.collectSnapshot()
                _ui.update {
                    it.copy(
                        metricsSnapshot = snapshot,
                        // C-038 — advanced performance section input
                        // (in-memory traces only, latest 10).
                        recentTraces = GenerationTraceLog.snapshot().takeLast(10)
                    )
                }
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
        // اختيار نموذج محلي يعني العمل على الجهاز دون إنترنت.
        prefs.edit().putString("selected_model", model.id)
            .putBoolean("cloud_enabled", false).apply()
        // C-038 — repository.unload() is suspend + mutex-guarded
        // now: it waits for a running generation instead of
        // racing native prefill, so it runs in a launched job
        // and the state update below no longer waits for it.
        warmUpJob?.cancel()
        viewModelScope.launch { repository.unload(); warmUpModel() }
        _ui.update {
            it.copy(
                selectedModel = model,
                cloudEnabled = false,
                engineState = EngineState.NOT_LOADED,
                engineError = null
            )
        }
    }

    fun setBackend(backend: BackendChoice) {
        prefs.edit().putString("backend", backend.name).apply()
        warmUpJob?.cancel()
        viewModelScope.launch { repository.unload(); warmUpModel() }
        _ui.update { it.copy(backend = backend, engineState = EngineState.NOT_LOADED) }
    }

    fun setThinking(enabled: Boolean) {
        prefs.edit().putBoolean("thinking", enabled).apply()
        // C-038 — suspend + mutex-guarded (see selectModel).
        viewModelScope.launch { repository.newSession() }
        _ui.update { it.copy(thinkingEnabled = enabled) }
    }

    fun setCloud(enabled: Boolean, key: String) {
        prefs.edit().putBoolean("cloud_enabled", enabled).apply(); SecureKeyStore.write(getApplication<Application>(), "gemini_key", key)
        _ui.update { it.copy(cloudEnabled = enabled, geminiKey = key) }
        // C-047 — enabling cloud IS entering the chat: the user must
        // never be re-gated to the Download screen afterwards.
        if (enabled) markEnteredChat()
    }

    /**
     * Store a provider key encrypted in AndroidKeyStore (never
     * plaintext prefs). [modelId] is the cloud model row the key was
     * saved from, so activation runs THAT model, not a default whose
     * provider may have no key.
     *
     * CI 574 loop fix: saving the key used to only store it — cloud
     * stayed off and hasEnteredChat stayed false, so Back from
     * Settings returned to the welcome screen and «تفعيل Gemini
     * والبدء» led back to Settings, with no path to the chat. Now,
     * with no downloaded local model, saving a non-blank key
     * activates cloud and enters the chat (see
     * [shouldActivateCloudFromSavedKey]).
     */
    fun setProviderKey(provider: CloudProvider, key: String, modelId: String? = null) {
        SecureKeyStore.write(getApplication<Application>(), provider.keyPref, key)
        _ui.update {
            when (provider) {
                CloudProvider.GEMINI -> it.copy(geminiKey = key)
                CloudProvider.OPENROUTER -> it.copy(openRouterKey = key)
                CloudProvider.GROQ -> it.copy(groqKey = key)
            }
        }
        if (key.isNotBlank()) {
            activateCloudFromSavedKey(modelId, requireNeverEntered = false)
        }
    }

    /**
     * Turn cloud on from an already-saved key and enter the chat,
     * when [shouldActivateCloudFromSavedKey] allows it. Picks the
     * model the key was saved from, else the selected cloud model,
     * else the first cloud model whose provider has a key — never a
     * model that cannot actually run. Persists cloud_enabled +
     * selected_cloud_model and marks chat entered, so the welcome
     * gate never fires again, including after an app restart.
     */
    private fun activateCloudFromSavedKey(
        preferredModelId: String?,
        requireNeverEntered: Boolean
    ) {
        val state = _ui.value
        val hasAnyKey = state.geminiKey.isNotBlank() ||
            state.openRouterKey.isNotBlank() || state.groqKey.isNotBlank()
        if (!shouldActivateCloudFromSavedKey(
                downloadedIdsEmpty = state.downloadedIds.isEmpty(),
                cloudEnabled = state.cloudEnabled,
                hasEnteredChat = state.hasEnteredChat,
                hasAnyKey = hasAnyKey,
                requireNeverEntered = requireNeverEntered
            )
        ) return
        val preferred = preferredModelId
            ?.takeIf { CloudModels.isTextChatModel(it) }
        val modelId = when {
            preferred != null && keyForModel(preferred).isNotBlank() -> preferred
            keyForModel(state.selectedCloudModelId).isNotBlank() ->
                state.selectedCloudModelId
            else -> CloudModels.TEXT_CHAT_MODELS
                .firstOrNull { keyForModel(it.id).isNotBlank() }?.id
                ?: return
        }
        prefs.edit()
            .putBoolean("cloud_enabled", true)
            .putString("selected_cloud_model", modelId)
            .apply()
        _ui.update {
            it.copy(cloudEnabled = true, selectedCloudModelId = modelId)
        }
        markEnteredChat()
    }

    /** The stored key for the provider that serves [modelId] ("" when none). */
    private fun keyForModel(modelId: String): String {
        val state = _ui.value
        return when (CloudModels.byId(modelId)?.provider) {
            CloudProvider.OPENROUTER -> state.openRouterKey
            CloudProvider.GROQ -> state.groqKey
            else -> state.geminiKey
        }
    }

    /**
     * C-033 — the cloud transport (a plain property, NOT a constructor
     * parameter: AndroidViewModelFactory only knows the (Application)
     * constructor, so an extra constructor parameter would break
     * instantiation). The client itself is fully unit-tested in
     * isolation with an injected fake transport.
     */
    private val cloudClient: CloudModelClient = GeminiCloudModelClient()

    /**
     * Model-driven web tools offered to the selected CLOUD model
     * (it decides when to call them, any phrasing). MainActivity
     * refreshes this from the Settings extension toggles each send.
     * Local models never see tools — regex fallback covers them.
     */
    @Volatile
    var webToolsEnabled: Set<String> =
        com.musa.ai.connectors.ModelTools.ALL.map { it.name }.toSet()

    /**
     * run_phone_task gate, refreshed by MainActivity each send from
     * the phone-control switch + device-actions toggle. The model
     * decides intent; this local flag (plus PhoneTaskGuard and the
     * plan/approval/verify flow) decides permission.
     */
    @Volatile
    var phoneTaskToolEnabled: Boolean = false

    /** True when the device currently has an internet-capable network. */
    private fun isOnline(): Boolean = try {
        val cm = getApplication<Application>()
            .getSystemService(Context.CONNECTIVITY_SERVICE)
            as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps?.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET
        ) == true
    } catch (e: Exception) {
        // Unknown connectivity must not silently demote the chosen
        // cloud model: let the cloud call itself decide.
        true
    }

    /**
     * Guarded run_phone_task executor: routes into the SAME
     * plan / approval / verify flow as runCloudPlannedTask
     * (executePlannedTask -> LocalPlanExecutor, dangerous steps stop
     * for explicit approval, every step verified on screen).
     */
    private val phoneTaskHandler =
        com.musa.ai.connectors.PhoneTaskHandler { request, _ ->
            if (!phoneTaskToolEnabled) {
                return@PhoneTaskHandler com.musa.ai.connectors
                    .PhoneTaskOutcome.Blocked(
                        "التحكم في التليفون مش مفعّل. فعّله من الإعدادات الأول."
                    )
            }
            val goal = buildString {
                append(request.goal)
                if (request.targetAppHint.isNotBlank()) {
                    append("\nالتطبيق المقصود: ${request.targetAppHint}")
                }
                if (request.params.isNotBlank()) {
                    append("\nتفاصيل: ${request.params}")
                }
            }
            val bridge = com.musa.ai.ui.home
                .AccessibilityRealAgentActionBridge(getApplication<Application>())
            val text = executePlannedTask(goal, bridge, replansLeft = 1)
            if (pendingPlanSteps.isNotEmpty()) {
                com.musa.ai.connectors.PhoneTaskOutcome.AwaitingApproval(text)
            } else {
                com.musa.ai.connectors.PhoneTaskOutcome.Completed(text)
            }
        }
    private val openAiCloudClient = OpenAiCompatibleCloudClient()

    @Volatile private var pendingTurnImages: List<com.musa.ai.cloud.CloudImage> = emptyList()
    @Volatile private var pendingTurnImageUris: List<String> = emptyList()
    fun setPendingTurnImages(images: List<com.musa.ai.cloud.CloudImage>, uris: List<String>) {
        pendingTurnImages = images; pendingTurnImageUris = uris
    }

    /**
     * C-033 — pick a cloud text-chat model (from the model picker).
     * - Unknown ids and the voice-only Live model are ignored outright:
     *   they can never become the selected cloud model.
     * - The choice is persisted and never touches [ChatUiState.selectedModel]:
     *   the local model stays selected.
     * - Picking a cloud model is an explicit activation ONLY when a key
     *   is already stored (the picker shows cloud models only then).
     *   With no key, cloud stays off: [send] reports the missing key
     *   instead of silently answering on-device.
     */
    fun selectCloudModel(modelId: String) {
        if (!CloudModels.isTextChatModel(modelId)) return
        val hasKey = keyForModel(modelId).isNotBlank()
        // Persist cloud_enabled too: enabling cloud only in state
        // lost it on restart (chat showed, but send went on-device
        // with no downloaded model).
        prefs.edit().putString("selected_cloud_model", modelId)
            .apply { if (hasKey) putBoolean("cloud_enabled", true) }
            .apply()
        _ui.update {
            it.copy(
                selectedCloudModelId = modelId,
                cloudEnabled = if (hasKey) true else it.cloudEnabled
            )
        }
        // C-047 — picking a cloud model with a key turns cloud on, which
        // is entering the chat (see setCloud).
        if (hasKey) markEnteredChat()
    }

    fun setHfToken(token: String) {
        SecureKeyStore.write(getApplication<Application>(), "hf_token", token)
        _ui.update { it.copy(hfToken = token) }
    }

    fun deleteModel(model: ModelInfo) {
        val ctx = getApplication<Application>()
        if (_ui.value.selectedModel.id == model.id) viewModelScope.launch { repository.unload() }
        ModelManager.deleteModel(ctx, model)
        refreshDownloaded()
        _ui.update { it.copy(engineState = EngineState.NOT_LOADED) }
        // C-047 (ChatGPT §4) — deleting the last local model must NOT
        // force the user out of chat. The gate (MainActivity +
        // currentRoute) no longer fires once hasEnteredChat is true, so
        // the user stays here: post a notice in the conversation, keep
        // the history untouched, and offer the two ways forward. The
        // notice is UI-only (not saved to Room): if they try to send
        // on-device, sendOnDevice re-announces the missing model.
        val state = _ui.value
        if (state.downloadedIds.isEmpty() && state.hasEnteredChat) {
            val notice = if (state.cloudEnabled) {
                "ملاحظة: تم حذف النموذج المحلي «${model.displayName}». محادثتك وتاريخها محفوظان. ستستمر المحادثة على Gemini السحابي، وتقدر تحمّل نموذجاً محلياً في أي وقت من الإعدادات."
            } else {
                "ملاحظة: تم حذف النموذج المحلي «${model.displayName}». محادثتك وتاريخها محفوظان ولم يُحذف شيء منها. للمتابعة فعّل Gemini السحابي من الإعدادات أو حمّل نموذجاً آخر."
            }
            _ui.update {
                it.copy(messages = it.messages + ChatMessage(id = nextId++, role = Role.MODEL, text = notice))
            }
        }
    }

    /**
     * Correction D — a new chat mints a NEW conversation id and clears
     * only the UI. Previous conversations stay in Room (never deleted
     * here) — they are restorable via getConversationIds() and are what
     * the drawer history will list. nextId stays monotonic (seeded from
     * Room's MAX(id) at launch).
     */

    /** Open a saved conversation from the drawer history. */
    fun openConversation(id: String) {
        if (id == currentConversationId) return
        interruptGeneration()
        viewModelScope.launch {
            try {
                val rows = chatHistory.observeMessages(id).first()
                if (rows.isEmpty()) return@launch
                currentConversationId = id
                nextId = maxOf(nextId, (chatHistory.getMaxId() ?: 0L) + 1L)
                val restored = rows.map { row -> ChatMessage(id=row.id, role=if(row.role=="USER") Role.USER else Role.MODEL, text=row.text, isStreaming=false, source=if(row.source=="CLOUD") Source.CLOUD else Source.ON_DEVICE, hasVisibleContent=row.text.isNotEmpty()) }
                val ids2 = chatHistory.getConversationIds(); val titles2 = chatHistory.getConversationTitles()
                _ui.update { it.copy(messages=restored, savedConversationIds=ids2, savedConversationTitles=titles2) }
                repository.newSession()
            } catch (e: Exception) { }
        }
    }

    fun newChat() {
        // C-038 (C-033 follow-up) — leaving the conversation
        // cancels any in-flight request first: a cloud call or an
        // on-device stream must never complete into a conversation
        // the user already left. The new session itself is
        // mutex-guarded and waits for the cancelled generation to
        // release the lock.
        interruptGeneration()
        pendingPlanSteps = emptyList()
        currentConversationId = UUID.randomUUID().toString()
        viewModelScope.launch { repository.newSession() }
        _ui.update { it.copy(messages = emptyList()) }
    }

    fun downloadModel(model: ModelInfo) {
        val ctx = getApplication<Application>()
        val state = _ui.value
        if (state.downloadState is DownloadState.Downloading) return
        // Gemini emulator fix: explicit persistent errors, never a
        // silent drop. Safe-mode offline (no fixture server) and
        // insufficient storage both land on the card immediately.
        DebugFixture.safeModeOfflineError()?.let { err ->
            _ui.update {
                it.copy(
                    downloadState = DownloadState.Error(err, model.id),
                    downloadingModelId = null
                )
            }
            return
        }
        if (!DebugFixture.isFixtureMode()) {
            val freeBytes = android.os.StatFs(ctx.filesDir.absolutePath).availableBytes
            if (freeBytes < model.sizeBytes + 300L * 1024 * 1024) {
                val err = "فشل التحميل: المساحة المتاحة " +
                    "(${freeBytes / 1024 / 1024}MB) أقل من المطلوب " +
                    "(${model.sizeBytes / 1024 / 1024}MB)."
                _ui.update {
                    it.copy(
                        downloadState = DownloadState.Error(err, model.id),
                        downloadingModelId = null
                    )
                }
                return
            }
        }
        downloadJob?.cancel()
        // Gemini: immediate, synchronous DOWNLOADING state on tap so
        // «إيقاف مؤقت» appears without waiting for the coroutine
        // dispatcher (a swallowed/late state change is exactly what
        // the CI emulator kept missing). Any previous persistent
        // error is cleared by this same update.
        _ui.update {
            it.copy(
                downloadState = DownloadState.Downloading(0, model.sizeBytes),
                downloadingModelId = model.id
            )
        }
        // Last server-declared total seen (for the Cancelled state's
        // "X / Y ميجا" line); starts at the catalog size.
        var lastTotal = model.sizeBytes
        downloadJob = viewModelScope.launch {
            _ui.update {
                it.copy(
                    downloadState = DownloadState.Downloading(0, model.sizeBytes),
                    downloadingModelId = model.id
                )
            }
            try {
                // Gemini 112: progress as Flow (DownloadFlow wraps resumable ModelManager).
                // Fixture mode swaps only URL/size (DebugFixture);
                // the resumable pipeline itself is production code.
                DownloadFlow.download(ctx, DebugFixture.effectiveModel(model), _ui.value.hfToken.ifBlank { null }).collect { ev ->
                    when (ev) {
                        is DownloadEvent.Progress -> {
                            lastTotal = ev.total
                            _ui.update { it.copy(downloadState = DownloadState.Downloading(ev.downloaded, ev.total)) }
                        }
                        is DownloadEvent.Done -> {
                            refreshDownloaded(); markEnteredChat()
                            if (_ui.value.selectedModel.id == model.id) warmUpModel()
                            _ui.update { it.copy(downloadState = DownloadState.Idle, downloadingModelId = null) }
                        }
                        is DownloadEvent.Failed -> _ui.update {
                            it.copy(downloadState = DownloadState.Error(ev.message, model.id), downloadingModelId = null)
                        }
                    }
                }
            } catch (e: CancellationException) {
                // C-047 (ChatGPT Fix 4) — cancellation is NOT a failure:
                // the .part is kept and the UI offers resume. Re-honouring
                // the cancellation keeps structured concurrency honest.
                val kept = ModelManager.downloadedPartBytes(ctx, model)
                _ui.update {
                    it.copy(
                        downloadState = DownloadState.Cancelled(model.id, kept, lastTotal),
                        downloadingModelId = null
                    )
                }
                throw e
            }
        }
    }

    /**
     * C-047 — cancel the in-flight model download. The .part is kept
     * for resume (this is a pause, not a delete: delete lives in
     * [deleteModel] and removes file + .part + verified size).
     */
    fun cancelDownload() {
        downloadJob?.cancel()
    }

    /** رد مباشر داخل المحادثة (قراءة شاشة مثلًا) بلا نموذج. */
    fun sendDirectAnswer(prompt: String, answer: String) {
        if (_ui.value.isGenerating) return
        val requestId = turnOwner.begin()
        val userMsg = ChatMessage(id = nextId++, role = Role.USER, text = prompt)
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = answer,
            isStreaming = false, source = Source.ON_DEVICE, hasVisibleContent = true
        )
        _ui.update { it.copy(messages = it.messages + userMsg + modelMsg, input = "", isGenerating = false) }
        turnOwner.finish(requestId)
    }

    /** وصلة حقيقية (طقس/ويكيبيديا): رد من خدمة حية داخل المحادثة. */
    fun sendConnectorQuery(prompt: String, query: com.musa.ai.connectors.WebConnectors.Query) {
        if (_ui.value.isGenerating) return
        val requestId = turnOwner.begin()
        cloudJob = null
        val userMsg = ChatMessage(id = nextId++, role = Role.USER, text = prompt)
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "بجيب المعلومة…",
            isStreaming = true, source = Source.CLOUD
        )
        _ui.update { it.copy(messages = it.messages + userMsg + modelMsg, input = "", isGenerating = true) }
        generationJob = viewModelScope.launch {
            val result = com.musa.ai.connectors.WebConnectors.answer(query)
            val text = result.getOrElse {
                "معرفتش أجيب المعلومة دلوقتي: ${it.message ?: "خطأ في الاتصال"}. تأكد من الإنترنت وجرّب تاني."
            }
            if (turnOwner.isCurrent(requestId)) {
                _ui.update { st -> st.copy(messages = st.messages.map {
                    if (it.id == modelMsg.id) it.copy(text = text, isStreaming = false, hasVisibleContent = true) else it
                }) }
            }
            attachTurnCompletion(requestId)
        }
    }

    fun send() {
        val state = _ui.value
        val prompt = state.input.trim()
        // Phase 3.0 — do not interleave a chat send with a running benchmark.
        if (prompt.isEmpty() || state.benchmarkRunning) return
        val guard = ModelGuard.check(state.cloudEnabled, state.geminiKey.isNotBlank() || state.openRouterKey.isNotBlank() || state.groqKey.isNotBlank(), state.downloadedIds, state.selectedModel.id)
        if (guard != null && !state.isGenerating) { _ui.update { it.copy(engineError = guard) }; return }
        if (state.isGenerating) { // queue instead of dropping (dsh-go idea)
            _ui.update { it.copy(input = "", queuedMessages = it.queuedMessages + QueuedMessage(nextId++, prompt)) }
            return
        }
        val prevMessages = state.messages
        val userMsg = ChatMessage(id = nextId++, role = Role.USER, text = prompt)
        // هوية طلب لهذا الدور وحده؛ أعمال الدور السابق لا تُقرأ بالخطأ.
        val requestId = turnOwner.begin()
        cloudJob = null
        generationJob = null
        _ui.update { it.copy(messages = it.messages + userMsg, input = "", isGenerating = true) }
        // مهلة واجهة أطول دائمًا من أسوأ حالة للعميل (سحابي: محاولتان
        // × (12s اتصال + 35s قراءة) = 94s، فالمهلة 120s؛ محلي: مراقب
        // الصمت في المحرك هو الحارس، والمهلة هنا سقف أخير 240s).
        // تُفحص ضد هوية الطلب: مهلة دور قديم لا تقتل دورًا لاحقًا.
        watchdogJob?.cancel()
        watchdogJob = viewModelScope.launch {
            kotlinx.coroutines.delay(if (state.cloudEnabled) 120_000L else 240_000L)
            if (turnOwner.isCurrent(requestId)) {
                interruptGeneration()
                _ui.update { it.copy(engineError = "انتهت مهلة الانتظار دون وصول رد. أعد المحاولة.") }
            }
        }
        // Fix 9 — one diagnostic trace per turn (in-memory only).
        // C-033 note: modelId is the LOCALLY selected model (TurnTrace
        // .modelId is a val set here). For a cloud turn the model that
        // actually answers is recorded separately in
        // trace.cloudModelId by sendViaCloud — read that, not modelId,
        // when route == "CLOUD".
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
                    if (state.cloudEnabled) "CLOUD" else "ON_DEVICE"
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
            if (!turnOwner.isCurrent(requestId)) return@launch
            try {
            val intent = planner.classifyTurn(prompt)
            // Hybrid routing (2026-12-25): cloud + key + online ->
            // the MODEL decides intent/tool use (function calling),
            // keyword routing does not intercept phone tasks first.
            // Local / no key / offline -> classifyTurn fallback as
            // before. Greetings classify CHAT in both modes;
            // pending-approval yes/no is handled deterministically
            // in MainActivity before send(). In-app NAVIGATION and
            // CALCULATION stay deterministic (they are not phone
            // tasks and the local paths are exact).
            val hybridMode = com.musa.ai.agent.HybridRouter.decide(
                cloudEnabled = state.cloudEnabled,
                hasProviderKey = keyForModel(state.selectedCloudModelId)
                    .isNotBlank(),
                online = isOnline()
            )
            trace.plannerOutput = "IntentRouter: $intent; hybrid: $hybridMode"
            when {
                hybridMode ==
                    com.musa.ai.agent.HybridRouter.Mode.FUNCTION_CALLING &&
                    intent != TurnIntent.NAVIGATION &&
                    intent != TurnIntent.CALCULATION ->
                    sendViaCloud(prompt, tipsNote, trace)
                intent == TurnIntent.CHAT -> {
                    // C-033 — cloudEnabled alone decides the cloud path.
                    // A missing key is NOT a silent fallback to the local
                    // model: sendViaCloud shows the missing-key notice and
                    // the local selection stays untouched.
                    if (state.cloudEnabled) {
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
                    runAgentTask(prompt, fixedPlan = plan, tipsNote = tipsNote, trace = trace, requestId = requestId)
                }
            }
            } finally {
                // finally الدور: نهاية عمله (نجاح/خطأ/إلغاء) هي وحدها
                // ما يصفّر isGenerating، وبفحص الهوية.
                attachTurnCompletion(requestId)
            }
        }
    }


    /**
     * مهمة هاتف معقدة (2026-12-19): المخ يخطط مرة (سحابي إن كان
     * مختارًا وبمفتاح، وإلا النموذج المحلي)، والتنفيذ محلي خطوة
     * خطوة مع تحقق بعد كل خطوة، وسؤال عند النقص أو الخطر، وإعادة
     * تخطيط واحدة عند فشل التحقق. الرد عربي بسيط بلا كلام تقني.
     */
    fun runCloudPlannedTask(goal: String, bridge: RealAgentActionBridge) {
        if (_ui.value.isGenerating) return
        runPlanJob(goal) { executePlannedTask(goal, bridge, replansLeft = 1) }
    }

    /** استكمال خطة متوقفة عند خطوة خطيرة بعد موافقة صريحة. */
    fun continuePendingPlan(bridge: RealAgentActionBridge) {
        val steps = pendingPlanSteps
        if (steps.isEmpty() || _ui.value.isGenerating) return
        pendingPlanSteps = emptyList()
        runPlanJob("كمل") {
            val result = withContext(Dispatchers.IO) {
                LocalPlanExecutor(bridge, screenMap)
                    .executePlan(steps, approvedDangerous = true)
            }
            if (result.awaitingApproval) pendingPlanSteps = result.remainingSteps
            result.text
        }
    }

    /** إلغاء خطة متوقفة عند رفض المستخدم. */
    fun cancelPendingPlan() {
        pendingPlanSteps = emptyList()
    }

    private fun runPlanJob(userText: String, block: suspend () -> String) {
        val requestId = turnOwner.begin()
        cloudJob = null
        generationJob = null
        val userMsg = ChatMessage(id = nextId++, role = Role.USER, text = userText)
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "",
            isStreaming = true, source = Source.ON_DEVICE
        )
        _ui.update {
            it.copy(messages = it.messages + userMsg + modelMsg, input = "", isGenerating = true)
        }
        generationJob = viewModelScope.launch {
            try {
                val text = block()
                if (turnOwner.isCurrent(requestId)) {
                    _ui.update { s ->
                        s.copy(messages = s.messages.map {
                            if (it.id == modelMsg.id) {
                                it.copy(text = text, isStreaming = false, hasVisibleContent = true)
                            } else it
                        })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (turnOwner.isCurrent(requestId)) {
                    _ui.update { s ->
                        s.copy(messages = s.messages.map {
                            if (it.id == modelMsg.id) {
                                it.copy(
                                    text = "معرفتش أكمل المهمة. جرّب تاني أو وضحها أكتر.",
                                    isStreaming = false,
                                    hasVisibleContent = true
                                )
                            } else it
                        })
                    }
                }
            }
        }
        attachTurnCompletion(requestId)
    }

    private suspend fun executePlannedTask(
        goal: String,
        bridge: RealAgentActionBridge,
        replansLeft: Int,
        forceLocalPlan: Boolean = false
    ): String {
        val screen = withContext(Dispatchers.IO) { bridge.readScreenTexts() }
        val planText = planTaskText(goal, screen, forceLocalPlan)
        if (planText.isFailure) {
            return planText.exceptionOrNull()?.message
                ?: "مش قادر أخطط للمهمة دي دلوقتي. جرّب تاني."
        }
        val steps = CloudPlanner.parse(planText.getOrThrow())
        if (!CloudPlanner.hasRealSteps(steps)) {
            return "مش فاهم المهمة كفاية عشان أنفذها صح. وضحلي عاوز إيه بالظبط؟"
        }
        val result = withContext(Dispatchers.IO) {
            LocalPlanExecutor(bridge, screenMap).executePlan(steps)
        }
        if (result.awaitingApproval) {
            pendingPlanSteps = result.remainingSteps
            return result.text
        }
        if (result.verificationFailed && replansLeft > 0) {
            // تصحيح ذاتي مرة واحدة: خطة جديدة من الشاشة الحالية.
            val retry = executePlannedTask(
                goal + " (محاولة تانية: الخطوة اللي فاتت منجحتش، بص على الشاشة الحالية وكمل من مكانك)",
                bridge,
                replansLeft - 1,
                forceLocalPlan
            )
            return result.text + "\nحاولت بطريقة تانية:\n" + retry
        }
        return result.text
    }

    /** نص الخطة من المخ المختار فعلًا: سحابي بمفتاحه أو محلي، بلا تبديل صامت. */
    private suspend fun planTaskText(
        goal: String,
        screen: List<String>,
        forceLocalPlan: Boolean = false
    ): Result<String> {
        val state = _ui.value
        val prompt = CloudPlanner.systemPrompt() + "\n\n" + CloudPlanner.userPrompt(goal, screen)
        if (state.cloudEnabled && !forceLocalPlan) {
            val modelId = state.selectedCloudModelId
            val providerKey = when (CloudModels.byId(modelId)?.provider) {
                CloudProvider.OPENROUTER -> state.openRouterKey
                CloudProvider.GROQ -> state.groqKey
                else -> state.geminiKey
            }
            if (providerKey.isBlank()) {
                return Result.failure(
                    IllegalStateException(
                        CloudModels.missingKeyMessage(
                            CloudModels.byId(modelId)?.provider ?: CloudProvider.GEMINI
                        )
                    )
                )
            }
            val client = if (CloudModels.byId(modelId)?.provider == CloudProvider.GEMINI ||
                CloudModels.byId(modelId) == null
            ) cloudClient else openAiCloudClient
            return when (val outcome = client.generate(providerKey, modelId, prompt, emptyList())) {
                is CloudCallOutcome.Success -> Result.success(outcome.text)
                is CloudCallOutcome.Failure ->
                    Result.failure(IllegalStateException(outcome.error.userMessage))
            }
        }
        // محلي: نفس النموذج المختار يخطط، ولو مش محمّل يظهر السبب.
        return generateFullText(prompt, thinking = false)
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
        trace: TurnTrace? = null,
        requestId: Long = 0L
    ) {
        // مسار مستقل (ماكرو): دور خاص به حتى لا يعلق isGenerating.
        val ownRequestId = if (requestId == 0L) turnOwner.begin() else requestId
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
        // النصايح المحفوظة داخلية: لا تظهر أبدًا في فقاعة الرد.
        val workingMemory = WorkingMemory()
        val runner = AgentRunner(
            operator = Operator(
                navigator = { route -> navigateTo(route) },
                modelReply = { prompt -> generateFullText(prompt, agentThinking, trace) }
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
                        // تقدم الخطوات في قائمة المهام، لا في فقاعة الرد.
                    }
                    is AgentEvent.StepDone -> {
                        // Fix 9 — a finished step means the Reflector confirmed it.
                        trace?.toolResult = traceText(event.result)
                        trace?.reflectorOutput = "Confirmed"
                    }
                    is AgentEvent.StepFailed -> {
                        trace?.reflectorOutput = "Failed: ${event.error}"
                        log.append("${event.error}\n")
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
                        val finalText = result.summary
                        _ui.update { s ->
                            s.copy(
                                messages = s.messages.map {
                                    if (it.id == agentMsg.id) {
                                        it.copy(text = finalText, isStreaming = false, hasVisibleContent = finalText.isNotEmpty())
                                    } else it
                                },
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
        generationJob = viewModelScope.launch {
            runner.run(goal, startRoute, fixedPlan = effectivePlan)
        }
        if (requestId == 0L) attachTurnCompletion(ownRequestId)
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
            state.downloadedIds.isEmpty() && !state.cloudEnabled && !state.hasEnteredChat -> AppScreen.DOWNLOAD
            else -> AppScreen.CHAT
        }
    }

    /**
     * One full on-device reply, for the agent loop's Reply action.
     * [thinking] is the agent path's requested flag (multi-step → ON);
     * [shouldUseThinking] still applies the per-turn rules (capable
     * model, no Thinking for short direct questions).
     *
     * C-034 — ThinkingOverflow retry, mirroring the chat path
     * (runOnDeviceAttempts): when the attempt throws
     * ThinkingOverflowException (thinking budget / wall-clock /
     * silence watchdog tripped), the conversation is closed and
     * rebuilt (repository.newSession(), exactly as the chat path
     * does before its retry) and the generation is retried ONCE with
     * Thinking OFF. The 2048-char emergency brake (THINKING_CHAR_CAP)
     * is unchanged. The retry is recorded in the trace (thinkingWas,
     * attempt, retryReason) and in logcat; the Reply text itself is
     * machine-consumed by the agent runner, so no thinking line is
     * appended to it here (the chat path appends its measured line
     * to the user-facing bubble instead).
     */
    private suspend fun generateFullText(
        prompt: String,
        thinking: Boolean,
        trace: TurnTrace? = null
    ): Result<String> {
        val state = _ui.value
        val model = state.selectedModel
        var useThinking = shouldUseThinking(prompt, thinking, model)
        // C-034 — the FIRST attempt's thinking flag for the trace.
        trace?.thinkingWas = useThinking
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
        var attempt = 0
        while (attempt < 2) {
            var fullText = ""
            var lastStats: GenStats? = null
            try {
                // Correction B(2): the agent loop's Reply action uses the
                // AGENT conversation (agent prompt + tools); direct chat uses
                // CHAT (chat prompt, no tools).
                com.musa.ai.generation.LocalGenerationEngine(
                    repository, model, useThinking, ConversationMode.AGENT
                ).events(com.musa.ai.generation.GenerationRequest(turnOwner.currentId(), prompt))
                    .collect { update ->
                    if (update is com.musa.ai.generation.GenerationEvent.Failed) {
                        throw (update.cause ?: IllegalStateException(update.reasonAr))
                    }
                    if (update is com.musa.ai.generation.GenerationEvent.Token) fullText = update.fullText
                    // P0 fix (build61) — Done carries the final text; ignoring
                    // it meant a flow that completed with zero Token updates
                    // returned a successful EMPTY reply, which the agent path
                    // then persisted as a bare-empty completed row.
                    // Re-audit guard (same as streamOnDeviceOnce): never let a
                    // blank Done flush blank a good answer from the Tokens.
                    if (update is com.musa.ai.generation.GenerationEvent.Done) {
                        lastStats = update.stats
                        if (update.finalText.isNotBlank()) fullText = update.finalText
                    }
                }
                // Fix C — tool-call counter (re-audit): how many times the
                // library actually executed one of MusaTools' functions during
                // this generation. Read after the collect returns; also read
                // in the catch below, so a failed generation keeps its count.
                agentToolCallsTotal += MusaTools.toolCallCount
                // C-034 — counted thought for the trace (last attempt wins).
                trace?.thoughtChars = lastStats?.thoughtChars
                // C-038 — thinking-phase duration (same source).
                trace?.thinkingMs = lastStats?.thinkingMs
                trace?.retryAttempt = attempt
                // P0 fix — a generation with no visible output is a FAILURE,
                // never a successful empty string.
                if (fullText.isBlank()) {
                    return Result.failure(IllegalStateException("Empty generation (no visible output)"))
                } else {
                    return Result.success(fullText)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ThinkingOverflowException) {
                // Fix C — keep the tool-call count even for a failed generation.
                agentToolCallsTotal += MusaTools.toolCallCount
                trace?.thoughtChars = lastStats?.thoughtChars
                if (useThinking && attempt == 0) {
                    Log.w(
                        "MusaChat",
                        "Agent ThinkingOverflow: thinkingWas=$useThinking attempt=$attempt " +
                            "retrying once with Thinking OFF"
                    )
                    trace?.retryAttempt = attempt
                    trace?.retryReason = "THINKING_OVERFLOW"
                    repository.newSession()
                    useThinking = false
                    attempt++
                    continue
                }
                trace?.retryAttempt = attempt
                return Result.failure(e)
            } catch (e: Throwable) {
                // P0 fix — surface native Errors as failures, never as empty success.
                // Fix C — keep the tool-call count even for a failed generation.
                agentToolCallsTotal += MusaTools.toolCallCount
                trace?.thoughtChars = lastStats?.thoughtChars
                trace?.retryAttempt = attempt
                return Result.failure(e)
            }
        }
        return Result.failure(IllegalStateException("Agent generation failed after Thinking retry."))
    }

    /**
     * Phase 2.1 — prepend learned-tip notes to the model prompt. The
     * displayed user message keeps the original text.
     */
    private fun withTips(prompt: String, tips: List<String>, cloud: Boolean = false): String {
        // تعليمات النظام تُحقن هنا فقط، داخل مسار النموذج، ولا تدخل
        // رسالة المستخدم المعروضة/المحفوظة ولا موجّه النية.
        val persona = if (cloud) com.musa.ai.agent.MusaSystemInstructions.FULL
            else com.musa.ai.agent.MusaSystemInstructions.SHORT_LOCAL
        val head = persona + "\n\n" + AnswerContract.SYSTEM
        if (tips.isEmpty()) return head + "\n\n" + prompt
        return head + "\nملاحظات من تصحيحات سابقة (التزم بها):\n" +
            tips.joinToString("\n") { "- $it" } + "\n\n$prompt"
    }

    private fun sendViaCloud(prompt: String, tips: List<String> = emptyList(), trace: TurnTrace? = null) {
        val turnImages = pendingTurnImages
        pendingTurnImages = emptyList(); pendingTurnImageUris = emptyList()
        val state = _ui.value
        // PII gateway: minimise + redact BEFORE anything leaves the device.
        // The cloud never sees real emails, phones, IDs, cards or keys.
        // Raw prompts are never logged.
        val rawHistory = state.messages.dropLast(1)
            .takeLast(10)
            .map { (if (it.role == Role.USER) "user" else "model") to it.text }
        val history = redactor.minimiseHistory(rawHistory)
        val promptRedaction = redactor.redact(withTips(prompt, tips, cloud = true))
        val historyRedactions = history.map { (role, text) -> role to redactor.redact(text) }
        val mapping = promptRedaction.mapping +
            historyRedactions.flatMap { it.second.mapping.entries }
                .associate { it.key to it.value }
        val safeHistory = historyRedactions.map { (role, redaction) -> role to redaction.text }

        val modelId = state.selectedCloudModelId
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "",
            isStreaming = true, source = Source.CLOUD
        )
        _ui.update { it.copy(messages = it.messages + modelMsg) }
        trace?.route = "CLOUD"
        // C-033 — the model that actually answers this turn (trace
        // .modelId stays the local selection; see send()).
        trace?.cloudModelId = modelId
        trace?.thinkingEnabled = false // Cloud replies never use on-device Thinking.
        // Fix 1 — the cloud reply row is created as streaming up front.
        viewModelScope.launch {
            try {
                chatHistory.startAssistantMessage(modelMsg.id, currentConversationId, "CLOUD")
            } catch (e: Exception) {
            }
        }
        // C-038 — tracked as cloudJob so leaving the conversation
        // (newChat) or clearing the ViewModel cancels the call.
        cloudJob = viewModelScope.launch {
            // C-033 — NO silent fallback: cloud was chosen but there is
            // no key. Say so plainly, keep the local model selected, and
            // do not generate anything on-device for this turn.
            val providerKey = when (CloudModels.byId(modelId)?.provider) {
                CloudProvider.OPENROUTER -> state.openRouterKey
                CloudProvider.GROQ -> state.groqKey
                else -> state.geminiKey
            }
            if (providerKey.isBlank()) {
                val notice = CloudModels.missingKeyMessage(
                    CloudModels.byId(modelId)?.provider ?: CloudProvider.GEMINI
                )
                val done = modelMsg.copy(
                    text = notice,
                    isStreaming = false,
                    hasVisibleContent = true
                )
                _ui.update { s ->
                    s.copy(
                        messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                    )
                }
                viewModelScope.launch {
                    try {
                        chatHistory.saveAssistantCompleted(
                            modelMsg.id, currentConversationId, notice, "CLOUD"
                        )
                    } catch (e: Exception) {
                    }
                }
                trace?.displayedFinalOutput = traceText(notice)
                trace?.visibleCharCount = notice.length
                trace?.emptyFinal = false
                trace?.errorType = "MISSING_KEY"
                trace?.finishTimeMs = System.currentTimeMillis()
                trace?.finishReason = "CLOUD_KEY_MISSING"
                trace?.let { GenerationTraceLog.add(it.toTrace()) }
                return@launch
            }
            // C-033 — one-shot REST call (non-streaming): the whole reply
            // arrives in a single response; the outcome carries the
            // classified error (if any) plus model id + elapsed + attempts
            // for the trace. The key travels only in this call.
            val client = if (CloudModels.byId(modelId)?.provider == CloudProvider.GEMINI ||
                CloudModels.byId(modelId) == null
            ) cloudClient else openAiCloudClient
            // مسار المحادثة السحابي يمر بعقد التوليد الموحد (بث + صور + إيقاف).
            val engine = com.musa.ai.generation.CloudGenerationEngine(
                client, providerKey, modelId,
                streaming = if (client === openAiCloudClient) {
                    { p, h, imgs -> openAiCloudClient.generateStreaming(providerKey, modelId, p, h, imgs) }
                } else null
            )
            var streamed = false
            var outcome: CloudCallOutcome? = null
            val startedMs = System.currentTimeMillis()
            engine.events(com.musa.ai.generation.GenerationRequest(
                turnOwner.currentId(), promptRedaction.text, safeHistory, turnImages,
                webTools = webToolsEnabled,
                phoneTaskHandler = if (
                    com.musa.ai.connectors.ModelTools.RUN_PHONE_TASK in webToolsEnabled
                ) phoneTaskHandler else null
            )).collect { event ->
                when (event) {
                    is com.musa.ai.generation.GenerationEvent.Token -> {
                        streamed = true
                        if (trace?.firstTokenTimeMs == null) trace?.firstTokenTimeMs = System.currentTimeMillis()
                        val shown = redactor.inspectResponse(event.fullText, mapping)
                        _ui.update { st -> st.copy(messages = st.messages.map {
                            if (it.id == modelMsg.id) it.copy(text = shown, hasVisibleContent = shown.isNotBlank()) else it }) }
                    }
                    is com.musa.ai.generation.GenerationEvent.Done -> outcome =
                        CloudCallOutcome.Success(event.finalText, modelId,
                            event.cloudElapsedMs ?: (System.currentTimeMillis() - startedMs),
                            event.cloudAttempts ?: 1)
                    is com.musa.ai.generation.GenerationEvent.Failed -> outcome =
                        CloudCallOutcome.Failure(
                            com.musa.ai.cloud.CloudError.Custom(event.reasonAr), modelId,
                            event.cloudElapsedMs ?: (System.currentTimeMillis() - startedMs),
                            event.cloudAttempts ?: 1)
                    else -> Unit
                }
            }
            if (streamed) trace?.finishReason = "COMPLETED_SSE"
            when (val outcome = outcome ?: CloudCallOutcome.Failure(
                com.musa.ai.cloud.CloudError.Unknown, modelId,
                System.currentTimeMillis() - startedMs, 1)) {
                is CloudCallOutcome.Success -> {
                    val elapsed = outcome.elapsedMs
                    // C-038 — per-request wait measurement: the
                    // trace records this call's wait + attempts,
                    // and CloudLatencyLog keeps the multi-request
                    // median. Recorded on failure too (below), so
                    // slow failures count, not just fast successes.
                    trace?.cloudElapsedMs = outcome.elapsedMs
                    trace?.cloudAttempts = outcome.attempts
                    CloudLatencyLog.record(modelId, outcome.elapsedMs, outcome.attempts)
                    // Phase 3.0 — cloud reply latency (send → first/only reply).
                    metricsStore.recordFirstResponseLatency(elapsed)
                    // Restore placeholders locally; mask anything that still
                    // looks like a real secret.
                    val text = redactor.inspectResponse(outcome.text, mapping)
                    val done = modelMsg.copy(
                        text = text.ifBlank { "لم يصل رد من Gemini." },
                        isStreaming = false,
                        stats = GenStats(elapsed, text.length),
                        hasVisibleContent = text.isNotBlank()
                    )
                    _ui.update { s ->
                        s.copy(
                            messages = s.messages.map { if (it.id == modelMsg.id) done else it },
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
                    // Fix 9 — close the trace. One-shot cloud reply: the
                    // first (and only) text arrives with the response, so
                    // firstTokenTimeMs == finish time here.
                    trace?.firstTokenTimeMs = System.currentTimeMillis()
                    trace?.rawCharCount = text.length
                    trace?.displayedFinalOutput = traceText(done.text)
                    trace?.visibleCharCount = done.text.length
                    trace?.emptyFinal = false
                    trace?.finishTimeMs = System.currentTimeMillis()
                    if (trace?.finishReason == null) trace?.finishReason = "COMPLETED"
                    trace?.let { GenerationTraceLog.add(it.toTrace()) }
                }
                is CloudCallOutcome.Failure -> {
                    // C-038 — wait measurement on failure too (see
                    // the Success branch: a timed-out call's 35s
                    // wait is evidence, not a gap in the log).
                    trace?.cloudElapsedMs = outcome.elapsedMs
                    trace?.cloudAttempts = outcome.attempts
                    CloudLatencyLog.record(modelId, outcome.elapsedMs, outcome.attempts)
                    // Hybrid fallback (2026-12-25): 429 / offline on
                    // a phone-task message -> keyword-routed local
                    // planned execution, announced plainly (never a
                    // silent substitution). Plain questions keep the
                    // honest cloud error.
                    val fallbackText = if (
                        com.musa.ai.agent.HybridRouter
                            .shouldFallbackAfterCloudFailure(
                                rateLimitedOrOffline =
                                    outcome.error == CloudError.RateLimited ||
                                        outcome.error == CloudError.NoInternet,
                                looksLikePhoneTask =
                                    planner.classifyTurn(prompt) ==
                                        TurnIntent.ACTION,
                                phoneControlEnabled = phoneTaskToolEnabled
                            )
                    ) {
                        val bridge = com.musa.ai.ui.home
                            .AccessibilityRealAgentActionBridge(
                                getApplication<Application>()
                            )
                        "النموذج السحابي مش متاح دلوقتي، فنفذت بالطريقة المحلية:\n" +
                            executePlannedTask(
                                prompt, bridge, replansLeft = 1,
                                forceLocalPlan = true
                            )
                    } else null
                    val done = modelMsg.copy(
                        text = fallbackText ?: outcome.error.userMessage,
                        isStreaming = false,
                        hasVisibleContent = true
                    )
                    _ui.update { s ->
                        s.copy(
                            messages = s.messages.map { if (it.id == modelMsg.id) done else it },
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
                    // Stable error kind name (not free text, not the raw
                    // HTTP body): InvalidKey / RateLimited / ServerError /
                    // NoInternet / InvalidModel / Unknown.
                    trace?.errorType = outcome.error::class.simpleName
                    trace?.finishTimeMs = System.currentTimeMillis()
                    trace?.finishReason = "CLOUD_ERROR"
                    trace?.let { GenerationTraceLog.add(it.toTrace()) }
                }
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
            _ui.update { it.copy(messages = it.messages + msg) }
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
        // C-034 — working state while thinking: the cell's initial
        // text is "بيحلل…" when this turn will think. ChatScreen
        // renders message.text verbatim (and "…" for a blank cell),
        // so the cell shows "بيحلل…" until the first token replaces
        // it; while tokens flow but the parser still buffers thinking,
        // it falls back to the existing "…" placeholder + spinner.
        // Neither state ever shows thought text. No ChatScreen.kt
        // change was needed (or made) for this.
        val thinkingForCell = shouldUseThinking(prompt, state.thinkingEnabled, model)
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL,
            text = if (thinkingForCell) "بيحلل…" else "",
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
        // C-038 — tracked as generationJob so leaving the
        // conversation (newChat) cancels the stream.
        val localImageUris = pendingTurnImageUris
        pendingTurnImages = emptyList(); pendingTurnImageUris = emptyList()
        generationJob = viewModelScope.launch {
            try {
                var effectivePrompt = prompt
                if (localImageUris.isNotEmpty()) {
                    val ocrTexts = localImageUris.mapNotNull { uri ->
                        runCatching {
                            val bmp = ctx.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use {
                                android.graphics.BitmapFactory.decodeStream(it)
                            } ?: return@mapNotNull null
                            com.musa.ai.control.TesseractOcrEngine(ctx).recognize(bmp)
                                .fullText.takeIf { it.isNotBlank() }
                        }.getOrNull()
                    }
                    effectivePrompt = if (ocrTexts.isEmpty()) {
                        prompt + "\n\n[صورة مرفقة: النموذج المحلي لا يرى الصور، ولم يُقرأ نص منها. لرؤية الصورة اختر نموذجًا سحابيًا.]"
                    } else {
                        prompt + "\n\n[نص مقروء من الصورة المرفقة]\n" + ocrTexts.joinToString("\n")
                    }
                }
                runOnDeviceAttempts(effectivePrompt, tips, modelMsg, sendStartMs, trace)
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
        // C-034 — the FIRST attempt's thinking flag, kept for the
        // trace even after the retry flips thinkingForTurn to
        // false (trace?.thinkingWas is set from it below).
        // C-034 — why the retry happened, if one ran ("THINKING_OVERFLOW"
        // or "EMPTY_FINAL"); null when no retry ran.
        var retryReason: String? = null
        trace?.thinkingEnabled = thinkingForTurn
        trace?.thinkingWas = thinkingForTurn
        var attempt = 0
        while (attempt < 2) {
            val outcome = streamOnDeviceOnce(
                model, prompt, tips, thinkingForTurn, modelMsg, sendStartMs,
                recordFirstToken = attempt == 0, trace = trace
            )
            when (outcome) {
                is StreamOutcome.Ok -> {
                    val baseText = outcome.text.ifBlank {
                        "لم أستطع توليد رد واضح. جرّب إعادة المحاولة."
                    }
                    // C-038 — the post-answer thinking line is GONE
                    // from the chat bubble. The measured counters
                    // (thinking time + thoughtChars + retry flag)
                    // still exist — they are recorded in the trace
                    // below (thinkingMs / thoughtChars /
                    // retryAttempt / retryReason) and rendered by
                    // the Proof dashboard's advanced performance
                    // section via ThinkingChannelBudget.
                    // formatThinkingLine. An ordinary user sees
                    // only the answer; the counters are advanced
                    // diagnostics, not chat content. The line is
                    // still NOT a "reasons summary": no honest
                    // summary can be produced from counters alone.
                    val finalText = baseText
                    finishModelMessage(modelMsg.id, finalText, outcome.stats, isError = false)
                    trace?.displayedFinalOutput = traceText(finalText)
                    // Fix 9 — counts, not text: rawCharCount is the raw
                    // generated length (thinking included); no raw text
                    // (and no thinking text) is ever stored in a trace.
                    trace?.rawCharCount = outcome.stats.chars
                    trace?.visibleCharCount = finalText.length
                    // Fix C — tool-call counter for this generation.
                    trace?.toolCallCount = outcome.stats.toolCalls
                    // C-034 — Thinking-retry trail.
                    trace?.thoughtChars = outcome.stats.thoughtChars
                    // C-038 — thinking-phase duration, for the
                    // dashboard's advanced section (never the bubble).
                    trace?.thinkingMs = outcome.stats.thinkingMs
                    trace?.retryAttempt = attempt
                    trace?.retryReason = retryReason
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
                        retryReason = outcome.reason
                        trace?.retryAttempt = attempt
                        trace?.retryReason = outcome.reason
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
                    val fallback = if (outcome.reason == "THINKING_OVERFLOW") {
                        "النموذج المحلي مردش في الوقت المناسب فوقفناه عشان التليفون ميهنجش. جرّب تاني أو اختار نموذج أصغر أو سحابي."
                    } else {
                        "لم يصل رد واضح. جرّب إعادة المحاولة."
                    }
                    finishModelMessage(modelMsg.id, fallback, null, isError = false)
                    trace?.displayedFinalOutput = traceText(fallback)
                    // C-034 — the attempt that produced this outcome
                    // (0 = no retry ran, 1 = after one Thinking-OFF
                    // retry) + the counted thought of the last attempt.
                    trace?.retryAttempt = attempt
                    trace?.retryReason = retryReason
                    trace?.thoughtChars = outcome.stats?.thoughtChars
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
                            hasVisibleContent = text.isNotEmpty(),
                            // C-038 — a finished cell never shows
                            // the thinking indicator, on any path.
                            isThinking = false
                        )
                    } else it
                },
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
            com.musa.ai.generation.LocalGenerationEngine(repository, model, thinking)
                .events(com.musa.ai.generation.GenerationRequest(
                    turnOwner.currentId(), withTips(prompt, tips)))
                .collectLatest { update ->
                    when (update) {
                        is com.musa.ai.generation.GenerationEvent.Started -> Unit
                        is com.musa.ai.generation.GenerationEvent.Stopped -> Unit
                        is com.musa.ai.generation.GenerationEvent.Failed ->
                            throw (update.cause ?: IllegalStateException(update.reasonAr))
                        is com.musa.ai.generation.GenerationEvent.Thinking -> {
                            // C-038 — live thinking indicator: the
                            // engine drives this from the thought
                            // channel / thinking phase, so the cell
                            // shows "still thinking" while the model
                            // is thinking — including after visible
                            // content arrived, if a later chunk still
                            // carries thought — and clears it the
                            // moment pure content flows.
                            _ui.update { s ->
                                s.copy(
                                    messages = s.messages.map {
                                        if (it.id == modelMsg.id) it.copy(isThinking = update.active) else it
                                    }
                                )
                            }
                        }
                        is com.musa.ai.generation.GenerationEvent.Token -> {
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
                        is com.musa.ai.generation.GenerationEvent.Done -> {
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
        // C-038 — best-effort only: viewModelScope is cancelled
        // right after onCleared returns, so this unload may not
        // complete if a generation holds the conversation lock;
        // the engine is application-scoped, so a missed unload
        // here leaks nothing the user can observe.
        viewModelScope.launch { repository.unload() }
        super.onCleared()
    }
}
