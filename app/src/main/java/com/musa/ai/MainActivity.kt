package com.musa.ai

import android.content.Context
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musa.ai.pip.MusaPipCompactOverlay
import com.musa.ai.pip.MusaPipController
import com.musa.ai.runtime.PipActionCommand
import com.musa.ai.runtime.PipModeController
import com.musa.ai.ui.pip.MusaPipSurface
import com.musa.ai.ui.chat.MusaChatScreen
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedAgentRunnerBridge
import com.musa.ai.accessibility.GuardedAccessibilityExecutor
import com.musa.ai.accessibility.MusaAccessibilityDriverAdapter
import com.musa.ai.ui.benchmark.BenchmarkDashboardStore
import com.musa.ai.ui.benchmark.MusaBenchmarkRoute
import com.musa.ai.core.security.KeystoreApprovalTokenCipher
import com.musa.ai.ui.components.HumanInTheLoopApprovalSheet
import com.musa.ai.ui.components.LocalEmulatorSafeMode
import com.musa.ai.ui.components.MusaFloatingCommandDock
import com.musa.ai.ui.components.MusaHudSnapshot
import com.musa.ai.ui.components.MusaOrbState
import com.musa.ai.ui.components.MusaUnifiedHudHeader
import com.musa.ai.ui.theme.MusaTheme
import com.musa.ai.voice.VoiceScreen

// Linux wiring (final-wire stage): base is THIS file — the PiP
// MainActivity already in final-wire/ (CI #213 lineage: PipStopReceiver,
// showPlugins ViewModel flag, PipLiveCard), which is NEWER than
// nav-batch2/MainActivity.kt (195 lines) and contains everything in it
// plus PiP + plugins. Basing on nav-batch2 would have REGRESSED PiP.
// This edit only adds the ui.showLinux -> LinuxScreen route, BackHandler
// and swipe-back entries. The chat/drawer ENTRY (onOpenLinux /
// onOpenPlugins) IS now passed here (step 8, 2026-12-12): the callbacks
// exist in MusaChatScreen.kt and ChatDrawer.kt, backed by
// ChatViewModel.showLinux/toggleLinux and showPlugins/togglePlugins.

val MusaBackground = Color(0xFF050B11) // blueprint navy
val MusaCard = Color(0xFF0A141F) // blueprint glass
val MusaPrimary = Color(0xFFF8FAFC)
val MusaAccent = Color(0xFF00DEFF) // blueprint cyan
val MusaOnDeviceGreen = Color(0xFF10B981)
val MusaUserBubble = Color(0xFF0B3B3A) // blueprint teal bubble
val MusaModelBubble = Color(0xFF0A141F)

class MainActivity : ComponentActivity() {
    // PiP wiring (LiveWindowPip.kt, staged CI #213):
    // PipStopReceiver is registered dynamically here (NOT_EXPORTED on
    // API 33+). The manifest also declares it non-exported; either
    // registration alone is enough, both together are harmless because
    // the STOP write is idempotent — see INTEGRATION_NOTES_PIP.md §1.
    private val pipStopReceiver = PipStopReceiver()

    // Gemini Batch4b: full PiP controller (RemoteActions, AppOps check,
    // auto-enter params). Complements Batch4a MusaPipController entry;
    // STOP still goes through the existing PipStopReceiver kill-switch.
    lateinit var pipController: PipModeController
        private set

    /** True while the system has put this activity in PiP mode. */
    var inPip by mutableStateOf(false)
        private set

    /** True while the live-window screen is the visible route. Gates PiP entry. */
    var liveWindowOpen by mutableStateOf(false)
        private set

    /** Called from MusaApp only, to mirror ui.showLiveWindow into [liveWindowOpen]. */
    fun updateLiveWindowOpen(open: Boolean) {
        liveWindowOpen = open
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pipController = PipModeController(applicationContext) { cmd ->
            when (cmd) {
                PipActionCommand.TOGGLE_PAUSE -> Unit // pause state lives in controller
                PipActionCommand.STOP_AGENT ->
                    sendBroadcast(android.content.Intent(PIP_ACTION_STOP).setPackage(packageName))
            }
            pipController.syncActivityPipParams(
                activity = this,
                isPipEnabledByUser = liveWindowOpen,
                hasActiveSession = liveWindowOpen,
            )
        }
        pipController.registerControlReceiver()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                pipStopReceiver,
                IntentFilter(PIP_ACTION_STOP),
                Context.RECEIVER_NOT_EXPORTED,
            )
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(pipStopReceiver, IntentFilter(PIP_ACTION_STOP))
        }
        // Emulator safe mode (Gemini hard batch 1): explicit extra
        // from the smoke script wins; otherwise strong emulator
        // signals only. Real phones always get full Liquid Glass.
        val safeMode = EmulatorSafeMode.current(
            if (intent.hasExtra(EmulatorSafeMode.EXTRA))
                intent.getBooleanExtra(EmulatorSafeMode.EXTRA, false)
            else null
        )
        // Gemini emulator fix (2026-12-15): debug fixture download URL
        // from the CI smoke script. Loopback/emulator-host prefix only
        // (validated again in DebugFixture); anything else is ignored,
        // so this extra can never redirect a download to the internet.
        DebugFixture.setEmulatorSafeMode(safeMode)
        val fixtureUrl = intent.getStringExtra(DebugFixture.EXTRA_URL).orEmpty()
        if (fixtureUrl.startsWith("http://10.0.2.2:") ||
            fixtureUrl.startsWith("http://127.0.0.1:")
        ) {
            DebugFixture.setDebugFixtureDownloadUrl(fixtureUrl)
        }
        setContent {
            // Gemini: testTags must be visible to uiautomator as
            // resource-id, or the smoke script cannot find
            // download-qwen3.5-4b / pause- / resume- / download-error-.
            @OptIn(ExperimentalComposeUiApi::class)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics { testTagsAsResourceId = true }
            ) {
                CompositionLocalProvider(LocalEmulatorSafeMode provides safeMode) {
                    MusaApp()
                }
            }
        }
    }

    // Home button while the live window is open -> shrink to PiP.
    // Never auto-enters PiP from any other screen (no setAutoEnterEnabled).
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Batch4: single PiP entry point; honest false keeps full UI.
        if (!inPip) MusaPipController.onUserLeaveHint(this, optedIn = liveWindowOpen)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !inPip) {
            pipController.enterPipIfEligible(
                activity = this,
                isPipEnabledByUser = liveWindowOpen,
                hasActiveSession = liveWindowOpen,
            )
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (::pipController.isInitialized) pipController.onPipModeChanged(isInPictureInPictureMode)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipStopReceiver) }
        if (::pipController.isInitialized) runCatching { pipController.unregisterControlReceiver() }
        super.onDestroy()
    }
}

@Composable
fun MusaApp() {
    val vm: ChatViewModel = viewModel()
    val ui by vm.ui.collectAsState()
    // Batch3: five-tools proof + security/accessibility audit state.
    val fiveToolsProof by vm.fiveToolsProof.collectAsState()
    // Batch5+6: human-in-the-loop approval gate. No AppContainer exists
    // in this repo, so the shared instances live here (remember):
    // coordinator -> sheet below; guarded executor -> ChatViewModel's
    // real ToolExecutorPort (five-tools proof entry), so MUTATING/
    // EXTERNAL_COMM/DESTRUCTIVE tools suspend on the sheet and consume
    // the one-time token before executing. Benchmark store reads the
    // app-private benchmark_results dir (fair-benchmark JSON reports).
    val appContext = LocalContext.current.applicationContext
    val approvalCoordinator = remember {
        AgentApprovalCoordinator(KeystoreApprovalTokenCipher())
    }
    val guardedToolExecutor = remember(approvalCoordinator) {
        GuardedAgentToolExecutor(approvalCoordinator)
    }
    // Batch7: unified gate — Accessibility/device actions and runner
    // steps share the same approval sheet + one-time token. No
    // AppContainer exists, so shared instances live here (remember);
    // the driver adapts the existing control.MusaAccessibilityService.
    val guardedAccessibilityExecutor = remember(guardedToolExecutor) {
        GuardedAccessibilityExecutor(guardedToolExecutor) {
            MusaAccessibilityDriverAdapter()
        }
    }
    val guardedAgentRunnerBridge = remember(guardedToolExecutor, guardedAccessibilityExecutor) {
        GuardedAgentRunnerBridge(guardedToolExecutor, guardedAccessibilityExecutor)
    }
    val benchmarkDashboardStore = remember {
        BenchmarkDashboardStore(
            defaultReportsDir = java.io.File(
                appContext.getExternalFilesDir(null) ?: appContext.filesDir,
                "benchmark_results"
            )
        )
    }
    var showBenchmarkRoute by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(vm, guardedToolExecutor, guardedAgentRunnerBridge) {
        vm.attachGuardedToolExecutor(guardedToolExecutor)
        vm.attachGuardedAgentRunnerBridge(guardedAgentRunnerBridge)
    }
    val pendingApproval by approvalCoordinator.pendingRequest.collectAsState()
    val securityAudit by vm.securityAudit.collectAsState()
    // PiP state lives on the activity (onUserLeaveHint /
    // onPictureInPictureModeChanged cannot read composable state).
    val activity = LocalContext.current as? MainActivity
    SideEffect { activity?.updateLiveWindowOpen(ui.showLiveWindow) }
    val inPip = activity?.inPip == true
    // Plugin route — now a ChatViewModel flag (showPlugins /
    // togglePlugins, step 4), opened from the drawer via
    // MusaChatScreen onOpenPlugins.
    // Fix 5 — system Back from a sub-screen (Settings / Memory / Voice /
    // Dashboard) returns to chat instead of leaving the app. Back from
    // the chat itself keeps the default behavior (exits the app).
    val showingSubScreen = showBenchmarkRoute || ui.showSettings || ui.showMemory || ui.showVoice || ui.showDashboard || ui.showAgents || ui.showDebate || ui.showLiveWindow || ui.showPlugins || ui.showLinux
    BackHandler(enabled = showingSubScreen) {
        showBenchmarkRoute = false
        vm.toggleSettings(false)
        vm.toggleMemory(false)
        vm.toggleVoice(false)
        vm.toggleDashboard(false)
        vm.toggleAgents(false)
        vm.toggleDebate(false)
        vm.toggleLiveWindow(false)
        vm.toggleLinux(false)
        vm.togglePlugins(false)
    }
    // Fix 4 — dark mode: SYSTEM follows the system, LIGHT / DARK force it.
    val darkTheme = true // blueprint dark-only
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        // Musa Conversational UI prototype (2026-12-06): MusaTheme replaces
        // the inline lightColorScheme. The old ChatScreen.kt stays intact —
        // revert by switching the else branch below back to ChatScreen(...).
        MusaTheme(darkTheme = darkTheme, seed = ui.themePreset.seed) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
              if (inPip) {
                // PiP window: compact still-frame card only. The full
                // navigation is restored automatically when PiP exits
                // (onPictureInPictureModeChanged sets inPip = false).
                // Honest label inside the card: still image, not video.
                val pipState = activity?.pipController?.state?.collectAsState()?.value
                if (pipState != null) MusaPipSurface(pipState = pipState)
                else MusaPipCompactOverlay()
              } else {
              // Nav batch2 #181-#200: swipe back from anywhere on a
              // sub-screen returns to chat (same as system Back above).
              Column(Modifier.fillMaxSize()) {
              // Batch5 Liquid Glass HUD: chat route only, so sub-screens,
              // the download gate and the emulator smoke flow keep their
              // exact previous layout. Batch6: benchmark button opens
              // MusaBenchmarkRoute (comparison dashboard + JSON import);
              // security button opens Settings (security audit there).
              // ProofDashboard stays reachable via chat/dashboard nav.
              val onChatRoute = !showingSubScreen && !showBenchmarkRoute &&
                  !(ui.downloadedIds.isEmpty() && !ui.cloudEnabled && !ui.hasEnteredChat)
              if (onChatRoute) {
                MusaUnifiedHudHeader(
                    snapshot = MusaHudSnapshot(
                        orbState = if (ui.isGenerating) MusaOrbState.THINKING else MusaOrbState.IDLE,
                        isAgentRunning = ui.isGenerating,
                        pendingApprovalsCount = if (pendingApproval != null) 1 else 0
                    ),
                    onOpenBenchmarkHud = { showBenchmarkRoute = true },
                    onOpenSecurityAudit = { vm.toggleSettings(true) },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
              }
              Box(
                modifier = Modifier.weight(1f).swipeBackAnywhere(
                    enabled = showingSubScreen
                ) {
                    showBenchmarkRoute = false
                    vm.toggleSettings(false); vm.toggleMemory(false)
                    vm.toggleVoice(false); vm.toggleDashboard(false)
                    vm.toggleAgents(false); vm.toggleDebate(false)
                    vm.toggleLiveWindow(false); vm.toggleLinux(false); vm.togglePlugins(false)
                }
              ) {
                when {
                    // Batch6: fair-benchmark comparison route (HUD entry).
                    showBenchmarkRoute -> MusaBenchmarkRoute(
                        store = benchmarkDashboardStore,
                        onNavigateBack = { showBenchmarkRoute = false }
                    )
                    // Phase 3.0 — voice first, then dashboard: both stay
                    // visible even while a benchmark nav task toggles
                    // showSettings underneath (navigateTo never clears them).
                    ui.showVoice -> VoiceScreen(
                        apiKey = ui.geminiKey,
                        onBack = { vm.toggleVoice(false) },
                        onOpenSettings = {
                            vm.toggleVoice(false)
                            vm.toggleSettings(true)
                        }
                    )
                    ui.showDashboard -> ProofDashboardScreen(
                        snapshot = ui.metricsSnapshot,
                        benchmarkResults = ui.benchmarkResults,
                        benchmarkRunning = ui.benchmarkRunning,
                        onBack = { vm.toggleDashboard(false) },
                        onRunBenchmark = { vm.runBenchmark() },
                        // C-038 — advanced performance section input.
                        recentTraces = ui.recentTraces,
                        fiveToolsProof = fiveToolsProof,
                        onRunFiveToolsE2eProof = { vm.onRunFiveToolsE2eProof() }
                    )
                    ui.showAgents -> AgentsScreen(
                        onBack = { vm.toggleAgents(false) }
                    )
                    ui.showDebate -> DebateScreen(
                        onBack = { vm.toggleDebate(false) }
                    )
                    ui.showLiveWindow -> LiveWindowScreen(
                        onBack = { vm.toggleLiveWindow(false) },
                        onMinimise = { activity?.let { enterLiveWindowPictureInPicture(it) } },
                    )
                    ui.showLinux -> LinuxScreen(
                        onBack = { vm.toggleLinux(false) }
                    )
                    ui.showPlugins -> PluginCardsScreen(
                        onBack = { vm.togglePlugins(false) }
                    )
                    ui.showMemory -> MemoryScreen(
                        state = ui,
                        onBack = { vm.toggleMemory(false) },
                        onDeleteTip = { vm.deleteTip(it) },
                        onAddTip = { trigger, wrong, correct ->
                            vm.addTip(trigger, wrong, correct)
                        },
                        onDeleteMacro = { vm.deleteMacro(it) },
                        onRunMacro = { vm.runMacro(it) },
                        onSaveLastRunAsMacro = { vm.saveLastRunAsMacro(it) },
                        onSearchMemory = { vm.searchMemory(it) }
                    )
                    ui.showSettings -> SettingsScreen(
                        state = ui,
                        onBack = { vm.toggleSettings(false) },
                        onSelectModel = { vm.selectModel(it) },
                        onDownloadModel = { vm.downloadModel(it) },
                        onDeleteModel = { vm.deleteModel(it) },
                        onCancelDownload = { vm.cancelDownload() },
                        onBackendChange = { vm.setBackend(it) },
                        onThinkingChange = { vm.setThinking(it) },
                        onCloudChange = { enabled, key -> vm.setCloud(enabled, key) },
                        onProviderKeyChange = { provider, key ->
                            vm.setProviderKey(provider, key)
                        },
                        onHfTokenChange = { vm.setHfToken(it) },
                        onDarkModeChange = { vm.setDarkMode(it) },
                        onThemePresetChange = { vm.setThemePreset(it) },
                        onControlTierChange = { vm.setControlTier(it) },
                        securityAudit = securityAudit,
                        onRunSecurityAndAccessibilityAudit = {
                            vm.onRunSecurityAndAccessibilityAudit()
                        }
                    )
                    // C-047 (ChatGPT §4) — the third leg: once the user
                    // has entered the chat, a deleted last model must
                    // NOT yank them back to the download screen (the
                    // history stays, with a notice posted by
                    // ChatViewModel.deleteModel). Same condition as
                    // ChatViewModel.currentRoute().
                    ui.downloadedIds.isEmpty() && !ui.cloudEnabled && !ui.hasEnteredChat -> DownloadScreen(
                        models = ModelCatalog.ALL,
                        downloadedIds = ui.downloadedIds,
                        downloadState = ui.downloadState,
                        downloadingModelId = ui.downloadingModelId,
                        // C-047 — the kept-part bytes for the "تم الاحتفاظ
                        // بـ X ميجا" resume line, and the cancel action.
                        resumedBytes = ui.resumedBytes,
                        onDownload = { vm.downloadModel(it) },
                        onCancelDownload = { vm.cancelDownload() },
                        onOpenSettings = { vm.toggleSettings(true) }
                    )
                    // Musa Conversational UI prototype (2026-12-06) — the new
                    // screen consumes the SAME ChatViewModel/state/functions
                    // as the old ChatScreen. Revert: switch this branch back
                    // to ChatScreen(...) (file kept intact).
                    else -> MusaChatScreen(
                        state = ui,
                        onInputChange = { vm.setInput(it) },
                        onSend = { vm.send() },
                        onNewChat = { vm.newChat() },
                        onOpenConversation = { vm.openConversation(it) },
                        onOpenSettings = { vm.toggleSettings(true) },
                        onOpenMemory = { vm.toggleMemory(true) },
                        onOpenVoice = { vm.toggleVoice(true) },
                        onOpenDashboard = { vm.toggleDashboard(true) },
                        onOpenAgents = { vm.toggleAgents(true) },
                        onOpenDebate = { vm.toggleDebate(true) },
                        onOpenLiveWindow = { vm.toggleLiveWindow(true) },
                        onOpenLinux = { vm.toggleLinux(true) },
                        onOpenPlugins = { vm.togglePlugins(true) },
                        onCorrect = { id, text -> vm.recordCorrection(id, text) },
                        onSelectModel = { vm.selectModel(it) },
                        onSelectCloudModel = { vm.selectCloudModel(it) },
                        onThinkingChange = { vm.setThinking(it) },
                        onSuggestion = { prompt -> vm.setInput(prompt); vm.send() },
                        onSendQueuedNow = { vm.sendQueuedNow(it) },
                        onRemoveQueued = { vm.removeQueued(it) },
                        onInterrupt = { vm.interruptGeneration() }
                    )
                }
              }
              if (onChatRoute) {
                MusaFloatingCommandDock(
                    isListening = false,
                    isAgentRunning = ui.isGenerating,
                    onToggleVoice = { vm.toggleVoice(true) },
                    onToggleAgentMode = { vm.toggleAgents(true) },
                    onEmergencyStop = {
                        vm.interruptGeneration()
                        activity?.sendBroadcast(
                            android.content.Intent(PIP_ACTION_STOP)
                                .setPackage(activity.packageName)
                        )
                    }
                )
              }
              DestinationBar(
                current = when {
                    ui.showMemory -> Destination.HISTORY
                    ui.showAgents || ui.showDashboard || ui.showDebate || ui.showLiveWindow || ui.showLinux || ui.showPlugins -> Destination.TASKS
                    ui.showSettings -> Destination.SETTINGS
                    else -> Destination.CHAT
                },
                onSelect = { d ->
                    vm.toggleSettings(d == Destination.SETTINGS)
                    vm.toggleMemory(d == Destination.HISTORY)
                    vm.toggleAgents(d == Destination.TASKS)
                    if (d != Destination.TASKS) { vm.toggleDashboard(false); vm.toggleDebate(false); vm.toggleLiveWindow(false); vm.toggleLinux(false); vm.togglePlugins(false) }
                    vm.toggleVoice(false)
                }
              )
              }
              }
              // Batch5: approval sheet overlays everything (except PiP)
              // while a request is pending; approve issues the encrypted
              // one-time token via the coordinator, reject audits + closes.
              if (!inPip) pendingApproval?.let { req ->
                Box(
                    modifier = Modifier.fillMaxSize().padding(12.dp),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    HumanInTheLoopApprovalSheet(
                        request = req,
                        onApprove = { approvalCoordinator.approveCurrent() },
                        onReject = { approvalCoordinator.rejectCurrent() }
                    )
                }
              }
            }
        }
    }
}
