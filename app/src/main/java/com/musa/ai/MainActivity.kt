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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musa.ai.pip.MusaPipCompactOverlay
import com.musa.ai.pip.MusaPipController
import com.musa.ai.runtime.PipActionCommand
import com.musa.ai.runtime.PipModeController
import com.musa.ai.ui.pip.MusaPipSurface
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedAgentRunnerBridge
import com.musa.ai.accessibility.GuardedAccessibilityExecutor
import com.musa.ai.accessibility.MusaAccessibilityDriverAdapter
import com.musa.ai.core.security.KeystoreApprovalTokenCipher
import com.musa.ai.ui.components.LocalEmulatorSafeMode
import com.musa.ai.ui.details.SimpleDetailsScreen
import com.musa.ai.ui.home.*
import com.musa.ai.ui.settings.MusaSettingsScreen
import com.musa.ai.ui.home.MusaHomeUiState
import com.musa.ai.ui.home.SimpleChatMessage
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import com.musa.ai.ui.theme.MusaSimpleDarkColors
import com.musa.ai.ui.theme.MusaSimpleTypography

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
    // Approval gate wiring stays exactly as Batch5/6/7: shared
    // instances live here (no AppContainer in this repo), guarded
    // executors are injected into ChatViewModel, and the sheet is
    // shown by MusaHomeScreen from pendingRequest.
    val approvalCoordinator = remember {
        AgentApprovalCoordinator(KeystoreApprovalTokenCipher())
    }
    val guardedToolExecutor = remember(approvalCoordinator) {
        GuardedAgentToolExecutor(approvalCoordinator)
    }
    val guardedAccessibilityExecutor = remember(guardedToolExecutor) {
        GuardedAccessibilityExecutor(guardedToolExecutor) {
            MusaAccessibilityDriverAdapter()
        }
    }
    val guardedAgentRunnerBridge = remember(guardedToolExecutor, guardedAccessibilityExecutor) {
        GuardedAgentRunnerBridge(guardedToolExecutor, guardedAccessibilityExecutor)
    }
    LaunchedEffect(vm, guardedToolExecutor, guardedAgentRunnerBridge) {
        vm.attachGuardedToolExecutor(guardedToolExecutor)
        vm.attachGuardedAgentRunnerBridge(guardedAgentRunnerBridge)
    }
    val pendingApproval by approvalCoordinator.pendingRequest.collectAsState()
    val securityAudit by vm.securityAudit.collectAsState()
    val activity = LocalContext.current as? MainActivity
    SideEffect { activity?.updateLiveWindowOpen(ui.showLiveWindow) }
    val inPip = activity?.inPip == true
    // Radical simple redesign (Mahmoud, 2026-12-15): one simple
    // home screen, plain Arabic, small font, no technical words and
    // no comparison screens in the main UI. Internal details live
    // behind the small "تفاصيل" button; settings are reached from
    // there. The old HUD/dock/destination bar/benchmark route are
    // no longer composed here.
    var agentMode by rememberSaveable { mutableStateOf(false) }
    var voiceMode by rememberSaveable { mutableStateOf(false) }
    var appearance by rememberSaveable { mutableStateOf(AppAppearanceMode.DARK) }
    var phoneControl by rememberSaveable { mutableStateOf(true) }
    var phoneLevel by rememberSaveable { mutableStateOf(PhoneControlLevel.ASK_EVERY_STEP) }
    var selectedModel by rememberSaveable { mutableStateOf(DefaultModelOptions.first().id) }
    var tools by remember { mutableStateOf(DefaultToolOptions) }
    BackHandler(enabled = ui.showSettings) { vm.toggleSettings(false) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MusaLiquidGlassTheme {
            MaterialTheme(colorScheme = MusaSimpleDarkColors, typography = MusaSimpleTypography) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when {
                        inPip -> {
                            val pipState = activity?.pipController?.state?.collectAsState()?.value
                            if (pipState != null) MusaPipSurface(pipState = pipState) else MusaPipCompactOverlay()
                        }
                        ui.showSettings -> MusaSettingsScreen(
                            historyEntries = if (ui.messages.isEmpty()) emptyList() else listOf(ChatHistoryEntry("current","المحادثة الحالية",ui.messages.last().text.take(60),"الآن")),
                            taskEntries = emptyList(), toolOptions = tools,
                            onSelectHistory = { vm.toggleSettings(false) }, onClearHistory = { vm.newChat() },
                            onStopTask = {}, onToggleTool = { id,on -> tools = tools.map { if(it.id==id) it.copy(isEnabled=on) else it } },
                            onNewChat = { vm.newChat(); vm.toggleSettings(false) },
                            onBack = { vm.toggleSettings(false) },
                            downloadableModels = ModelCatalog.ALL.map { m -> DownloadableModelEntry(m.id, m.displayName, "نموذج يعمل على هاتفك", "", if (m.id in ui.downloadedIds) ModelDownloadStatus.DOWNLOADED else if (m.id==ui.downloadingModelId) ModelDownloadStatus.DOWNLOADING else ModelDownloadStatus.NOT_DOWNLOADED) },
                            isPhoneControlEnabled = phoneControl, phoneControlLevel = phoneLevel,
                            appearanceMode = appearance,
                            onDownloadModel = { id -> ModelCatalog.ALL.firstOrNull { it.id == id }?.let { vm.downloadModel(it) } }, onActivateDownloadedModel = { id -> ModelCatalog.ALL.firstOrNull { it.id == id }?.let { vm.selectModel(it) } },
                            onDeleteDownloadedModel = { id -> ModelCatalog.ALL.firstOrNull { it.id == id }?.let { vm.deleteModel(it) } },
                            onTogglePhoneControl = { phoneControl = it },
                            onSelectPhoneControlLevel = { phoneLevel = it },
                            onSelectAppearanceMode = { appearance = it; vm.setDarkMode(if (it == AppAppearanceMode.DARK) DarkModePreference.DARK else DarkModePreference.LIGHT) }
                        )
                        ui.downloadedIds.isEmpty() && !ui.cloudEnabled && !ui.hasEnteredChat ->
                            DownloadScreen(models = ModelCatalog.ALL, downloadedIds = ui.downloadedIds, downloadState = ui.downloadState, downloadingModelId = ui.downloadingModelId, resumedBytes = ui.resumedBytes, onDownload = { vm.downloadModel(it) }, onCancelDownload = { vm.cancelDownload() }, onOpenSettings = { vm.toggleSettings(true) })
                        else -> MusaHomeScreen(
                            uiState = MusaHomeUiState(
                                messages = ui.messages.filter { it.text.isNotBlank() }.map { SimpleChatMessage(it.id.toString(), it.text, it.role == Role.USER, agentMode) },
                                isThinking = ui.isGenerating, isAgentModeEnabled = agentMode,
                                isVoiceChatModeActive = voiceMode, selectedModelId = selectedModel,
                                historyEntries = if (ui.messages.isEmpty()) emptyList() else listOf(ChatHistoryEntry("current","المحادثة الحالية",ui.messages.last().text.take(60),"الآن")),
                                toolOptions = tools, appearanceMode = appearance,
                                isPhoneControlEnabled = phoneControl, phoneControlLevel = phoneLevel,
                                pendingApproval = pendingApproval
                            ),
                            onSendMessage = { vm.setInput(it); vm.send() },
                            onToggleAgentMode = { agentMode = !agentMode },
                            onSelectModel = { selectedModel = it },
                            onSelectDrawerItem = { vm.toggleSettings(true) },
                            onSelectHistory = {}, onOpenSettings = { vm.toggleSettings(true) },
                            onNewChat = { vm.newChat() },
                            onApproveRequest = { approvalCoordinator.approveCurrent() },
                            onRejectRequest = { approvalCoordinator.rejectCurrent() },
                            onVoiceModeClick = { voiceMode = !voiceMode }
                        )
                    }
                }
            }
        }
    }
}
