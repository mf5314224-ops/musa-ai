package com.musa.ai

import android.content.Context
import com.musa.ai.cloud.CloudModels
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.musa.ai.ui.MusaWiredAppRoot
import com.musa.ai.ui.settings.AndroidDeviceCapabilityChecker
import com.musa.ai.ui.settings.DeviceAgentCouncilRepository
import com.musa.ai.ui.settings.InMemoryLocalModelManager
import com.musa.ai.ui.settings.SharedPrefsSettingsStore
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
    // Stage 2 shadow trial: suggestion only, Mahmoud approves each
    // step, local text model (not Sico-GUI vision), no screenshots.
    val shadowAppContext = LocalContext.current.applicationContext
    val shadowTrialController = remember(guardedAccessibilityExecutor) {
        val repository = (shadowAppContext as? MusaApplication)?.llmRepository
            ?: LlmEngineRepository(shadowAppContext)
        com.musa.ai.shadow.ShadowTrialController(
            com.musa.ai.shadow.AccessibilityShadowScreenSource(),
            com.musa.ai.shadow.LocalCatalogShadowClient(shadowAppContext, repository),
            com.musa.ai.shadow.GuardedShadowStepExecutor(
                guardedAccessibilityExecutor,
                displaySizeProvider = {
                    val metrics = shadowAppContext.resources.displayMetrics
                    metrics.widthPixels to metrics.heightPixels
                },
                foregroundPackageProvider = {
                    com.musa.ai.control.MusaAccessibilityService
                        .instance?.currentPackage() ?: "unknown"
                }
            )
        )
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
    val systemDark = isSystemInDarkTheme()
    val appContext = LocalContext.current.applicationContext

    // حالة الواجهة والإعدادات المحفوظة ومجلس الوكلاء والصوت والمرفقات.
    // المحادثة والنماذج والموافقة حقيقية عبر ChatViewModel أعلاه.
    val homeViewModel = remember {
        MusaHomeViewModel(
            workspaceStore = SharedPrefsWorkspaceStore(appContext),
            settingsStore = SharedPrefsSettingsStore(appContext),
            // تحميل النماذج الحقيقي عبر ChatViewModel؛ لا ملفات نموذج وهمية.
            localModelManager = InMemoryLocalModelManager(emptySet()),
            capabilityChecker = AndroidDeviceCapabilityChecker(appContext),
            councilRepository = DeviceAgentCouncilRepository(appContext),
            voiceController = AndroidVoiceInteractionController(appContext),
            appContext = appContext
        )
    }
    DisposableEffect(homeViewModel) {
        onDispose { homeViewModel.onCleared() }
    }

    // مزامنة المظهر المحفوظ مع تفضيل الوضع الداكن الحقيقي عند البدء.
    LaunchedEffect(homeViewModel) {
        val mode = homeViewModel.homeUiState.value.appearanceMode
        vm.setDarkMode(
            if (mode == AppAppearanceMode.DARK || (mode == AppAppearanceMode.SYSTEM && systemDark)) {
                DarkModePreference.DARK
            } else {
                DarkModePreference.LIGHT
            }
        )
    }

    val sendReal: (String) -> Unit = remember(vm, homeViewModel) {
        send@{ raw ->
            val text = raw.trim()
            if (text.isNotEmpty()) {
                val state = homeViewModel.homeUiState.value
                val deviceToolEnabled = state.toolOptions
                    .firstOrNull { it.id == "device_actions" }?.isEnabled ?: true
                val actionWords = listOf(
                    "افتح", "شغل", "شغّل", "ابحث", "دور", "اكتب", "ابعت", "ارسل", "أرسل",
                    "اتصل", "شوف", "اعرض", "صور", "صوّر", "احذف", "امسح", "ثبت", "حمّل", "حمل",
                    "شغل لي", "افتح لي", "ابحث لي", "روح", "ادخل", "اضغط", "دوس", "مرر", "اسحب"
                )
                if (text in listOf("اقرأ الشاشة", "اقرا الشاشة", "ايه اللي على الشاشة", "إيه اللي على الشاشة", "شوف الشاشة")) {
                    val texts = AccessibilityRealAgentActionBridge(appContext).readScreenTexts()
                        .map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(40)
                    vm.sendDirectAnswer(text, if (texts.isEmpty()) {
                        "مش قادر أقرأ الشاشة دلوقتي. فعّل خدمة إمكانية الوصول لموسى من الإعدادات، وبعدين جرّب تاني."
                    } else {
                        "اللي ظاهر على الشاشة دلوقتي:\n" + texts.joinToString("\n") { "• $it" }
                    })
                    return@send
                }
                // Model-driven tools: with a CLOUD model selected the
                // model itself decides when to call get_weather /
                // search_wikipedia, in ANY phrasing — no regex
                // pre-routing (Mahmoud, 2026-12-25: programmed fixed
                // answers fail on differently-phrased questions).
                // The regex below is ONLY the local-model fallback,
                // because small on-device models cannot tool-call
                // reliably; it never runs on the cloud path.
                // run_phone_task is gated by phone control + the
                // device-actions toggle; web tools by their extensions.
                vm.phoneTaskToolEnabled =
                    state.isPhoneControlEnabled && deviceToolEnabled
                vm.webToolsEnabled = com.musa.ai.connectors.ModelTools.enabled { extId ->
                    if (extId == "device_actions") vm.phoneTaskToolEnabled
                    else state.extensions.firstOrNull { it.id == extId }
                        ?.isEnabled ?: true
                }
                // Hybrid routing: cloud + key -> the model decides
                // intent/tool use; actionWords below must NOT
                // intercept the message first. Offline/local/no-key
                // keeps the keyword fallback exactly as before.
                val cloudUi = vm.ui.value
                val cloudKey = when (
                    CloudModels.byId(cloudUi.selectedCloudModelId)?.provider
                ) {
                    com.musa.ai.cloud.CloudProvider.OPENROUTER ->
                        cloudUi.openRouterKey
                    com.musa.ai.cloud.CloudProvider.GROQ -> cloudUi.groqKey
                    else -> cloudUi.geminiKey
                }
                val cloudDecides = cloudUi.cloudEnabled &&
                    cloudKey.isNotBlank()
                val connectorQuery = if (vm.ui.value.cloudEnabled) null
                    else com.musa.ai.connectors.WebConnectors.parseQuery(text)
                if (connectorQuery != null) {
                    val extId = when (connectorQuery) {
                        is com.musa.ai.connectors.WebConnectors.Query.Weather -> "ext_weather"
                        is com.musa.ai.connectors.WebConnectors.Query.Wikipedia -> "ext_wikipedia"
                    }
                    val extEnabled = state.extensions.firstOrNull { it.id == extId }?.isEnabled ?: true
                    if (extEnabled) {
                        vm.sendConnectorQuery(text, connectorQuery)
                        return@send
                    }
                }
                val looksLikePhoneTask = actionWords.any { text.startsWith(it) || text.contains(" " + it + " ") }
                // خطة متوقفة عند خطوة خطيرة: موافقة/رفض صريحان أولًا.
                if (vm.hasPendingPlanApproval()) {
                    val affirm = listOf("كمل", "ايوه", "أيوه", "ايوا", "نعم", "موافق", "تمام كمل", "أكمل", "اكمل")
                    val refuse = listOf("لا", "لأ", "وقف", "الغي", "إلغاء", "مش موافق")
                    when {
                        affirm.any { text == it || text.startsWith(it + " ") } -> {
                            vm.continuePendingPlan(AccessibilityRealAgentActionBridge(appContext))
                            return@send
                        }
                        refuse.any { text == it || text.startsWith(it + " ") } -> {
                            vm.cancelPendingPlan()
                            homeViewModel.setStatusNotice("تمام، لغيت الخطوة ومتنفذتش.")
                            return@send
                        }
                    }
                }
                // مهمة معقدة متعددة الخطوات: خطة من المخ المختار وتنفيذ
                // محلي خطوة خطوة مع تحقق، لا كتابة الجملة كلها في بحث.
                val complexMarkers = listOf(" ثم ", "وبعدين", "وبعد كده", "بعدين ")
                val actionVerbCount = actionWords.count { text.contains(it) }
                val isComplexTask = looksLikePhoneTask &&
                    (complexMarkers.any { text.contains(it) } || actionVerbCount >= 3)
                if (!cloudDecides && isComplexTask && state.isPhoneControlEnabled && deviceToolEnabled) {
                    vm.runCloudPlannedTask(text, AccessibilityRealAgentActionBridge(appContext))
                } else if (!cloudDecides && looksLikePhoneTask && state.isPhoneControlEnabled && deviceToolEnabled) {
                    if (!state.isAgentModeEnabled) homeViewModel.toggleAgentMode()
                    homeViewModel.sendMessage(text)
                } else {
                    if (state.isMemoryEnabled) {
                        val memoryPrefix = listOf("تذكر أن ", "تذكر ان ", "احفظ في الذاكرة ")
                            .firstOrNull { text.startsWith(it) }
                        if (memoryPrefix != null) {
                            homeViewModel.settings.addMemory(
                                text.removePrefix(memoryPrefix).trim()
                            )
                        }
                    }
                    // تعليمات النظام لا تُلصق أبدًا في رسالة المستخدم:
                    // لصقها كان يلوّث موجّه النية (كلمة «الوقت» فيها
                    // حوّلت «اهلا» لمهمة وقت) ويظهر في التاريخ.
                    // ChatViewModel يحقنها داخل مسار النموذج فقط.
                    val attachments = homeViewModel.extrasState.value.pendingAttachments
                    val composed = if (attachments.isEmpty()) {
                        text
                    } else {
                        val sections = attachments.map { att ->
                            if (att.isImage) {
                                "[صورة مرفقة: ${att.displayName}]"
                            } else {
                                val content = runCatching {
                                    appContext.contentResolver.openInputStream(
                                        android.net.Uri.parse(att.uriString)
                                    )?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                                }.getOrNull()
                                if (!content.isNullOrBlank()) {
                                    "[محتوى الملف: ${att.displayName}]\n" + content.take(12_000)
                                } else {
                                    "[ملف مرفق: ${att.displayName} — تعذّر قراءة نص الملف أو الملف فارغ]"
                                }
                            }
                        }
                        text + "\n\n" + sections.joinToString("\n\n")
                    }
                    // الصور تصل للنموذج فعلًا: سحابيًا كصورة، ومحليًا OCR.
                    val imageAtts = attachments.filter { it.isImage }
                    if (imageAtts.isNotEmpty()) {
                        val cloudImages = imageAtts.mapNotNull { att ->
                            runCatching {
                                val uri = android.net.Uri.parse(att.uriString)
                                val mime = appContext.contentResolver.getType(uri) ?: "image/jpeg"
                                val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                    ?: return@mapNotNull null
                                val finalBytes: ByteArray
                                val finalMime: String
                                if (bytes.size > 3_500_000) {
                                    val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                        ?: return@mapNotNull null
                                    val scale = 1600f / maxOf(bmp.width, bmp.height).coerceAtLeast(1)
                                    val scaled = if (scale < 1f) android.graphics.Bitmap.createScaledBitmap(
                                        bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
                                        (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
                                    val out = java.io.ByteArrayOutputStream()
                                    scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                                    finalBytes = out.toByteArray(); finalMime = "image/jpeg"
                                } else { finalBytes = bytes; finalMime = mime }
                                com.musa.ai.cloud.CloudImage(
                                    finalMime,
                                    android.util.Base64.encodeToString(finalBytes, android.util.Base64.NO_WRAP)
                                )
                            }.getOrNull()
                        }
                        vm.setPendingTurnImages(cloudImages, imageAtts.map { it.uriString })
                    }
                    homeViewModel.clearAttachments()
                    val sel = state.selectedModelId
                    if (sel.startsWith("local:") && sel.removePrefix("local:") !in vm.ui.value.downloadedIds && !vm.ui.value.cloudEnabled) {
                        homeViewModel.setStatusNotice(
                            "النموذج المحلي غير محمّل. حمّله من الإعدادات ← النماذج المحمّلة، أو اختر نموذجًا سحابيًا مجانيًا."
                        )
                    } else {
                        runCatching {
                            vm.setInput(composed)
                            vm.send()
                        }.onFailure {
                            homeViewModel.setStatusNotice("تعذّر إرسال الرسالة. حاول مرة أخرى.")
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(homeViewModel, sendReal) {
        homeViewModel.externalSendHandler = sendReal
    }

    // نطق رد المساعد الحقيقي في وضع الدردشة الصوتية.
    val lastMessage = ui.messages.lastOrNull()
    LaunchedEffect(lastMessage?.id, ui.isGenerating) {
        if (!ui.isGenerating && lastMessage != null && lastMessage.role != Role.USER) {
            homeViewModel.speakReplyIfVoiceActive(lastMessage.id.toString(), lastMessage.text)
        }
    }

    val realMessages = ui.messages.filter { it.text.isNotBlank() }
        .map {
            val shown = if (it.role == Role.USER && it.text.startsWith("[")) {
                it.text.substringAfter("]\n\n", it.text)
            } else it.text
            SimpleChatMessage(it.id.toString(), shown, it.role == Role.USER, false)
        }
    val homeStateForHistory by homeViewModel.homeUiState.collectAsState()
    val realHistory = buildList {
        if (ui.messages.isNotEmpty()) {
            add(
                ChatHistoryEntry(
                    "current", "المحادثة الحالية",
                    ui.messages.last().text.take(60), "الآن"
                )
            )
        }
        addAll(homeStateForHistory.historyEntries)
    }
    val realDownloadableModels = ModelCatalog.ALL.map { m ->
        val resumed = ui.resumedBytes[m.id] ?: 0L
        val dl = ui.downloadState as? DownloadState.Downloading
        DownloadableModelEntry(
            m.id, m.displayName, "نموذج يعمل على هاتفك", m.sizeLabel,
            if (m.id in ui.downloadedIds) {
                ModelDownloadStatus.DOWNLOADED
            } else if (m.id == ui.downloadingModelId) {
                ModelDownloadStatus.DOWNLOADING
            } else if (resumed > 0L) {
                ModelDownloadStatus.PAUSED
            } else {
                ModelDownloadStatus.NOT_DOWNLOADED
            },
            downloadProgressPercent = when {
                m.id == ui.downloadingModelId && dl != null && dl.totalBytes > 0 ->
                    ((dl.downloadedBytes * 100) / dl.totalBytes).toInt().coerceIn(0, 100)
                resumed > 0L && m.sizeBytes > 0 ->
                    ((resumed * 100) / m.sizeBytes).toInt().coerceIn(0, 100)
                else -> 0
            },
            isActive = m.id in ui.downloadedIds,
            resumedBytes = resumed
        )
    }
    val realModelOptions = ModelCatalog.ALL.map { m ->
        com.musa.ai.ui.home.ModelOption(
            id = "local:" + m.id, title = m.displayName,
            description = "محلي على الهاتف • " + m.sizeLabel,
            isDownloaded = m.id in ui.downloadedIds
        )
    } + CloudModels.TEXT_CHAT_MODELS.map {
        com.musa.ai.ui.home.ModelOption(
            id = "cloud:" + it.id, title = it.displayName,
            description = "سحابي مجاني • " + it.provider.displayName
        )
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MusaLiquidGlassTheme {
            MaterialTheme(colorScheme = MusaSimpleDarkColors, typography = MusaSimpleTypography) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when {
                        inPip -> {
                            val pipState = activity?.pipController?.state?.collectAsState()?.value
                            if (pipState != null) MusaPipSurface(pipState = pipState) else MusaPipCompactOverlay()
                        }
                        !ui.showSettings && ui.downloadedIds.isEmpty() && !ui.cloudEnabled && !ui.hasEnteredChat ->
                            DownloadScreen(models = ModelCatalog.ALL, downloadedIds = ui.downloadedIds, downloadState = ui.downloadState, downloadingModelId = ui.downloadingModelId, resumedBytes = ui.resumedBytes, onDownload = { vm.downloadModel(it) }, onCancelDownload = { vm.cancelDownload() }, onOpenSettings = { vm.toggleSettings(true) })
                        else -> MusaWiredAppRoot(
                            viewModel = homeViewModel,
                            onApproveExternal = { approvalCoordinator.approveCurrent() },
                            onRejectExternal = { approvalCoordinator.rejectCurrent() },
                            externalMessages = realMessages,
                            externalIsThinking = ui.isGenerating,
                            hasExternalPendingApproval = true,
                            externalPendingApproval = pendingApproval,
                            externalHistoryEntries = realHistory,
                            externalDownloadableModels = realDownloadableModels,
                            externalModelOptions = realModelOptions,
                            externalCloudModels = CloudModels.TEXT_CHAT_MODELS.map { cm ->
                                val key = when (cm.provider) {
                                    com.musa.ai.cloud.CloudProvider.OPENROUTER -> ui.openRouterKey
                                    com.musa.ai.cloud.CloudProvider.GROQ -> ui.groqKey
                                    else -> ui.geminiKey
                                }
                                com.musa.ai.ui.home.CloudModelEntry(
                                    id = cm.id, title = cm.displayName,
                                    description = cm.description,
                                    speedLabel = cm.provider.displayName,
                                    hasKey = key.isNotBlank(),
                                    maskedKey = if (key.length > 4) "••••" + key.takeLast(4) else ""
                                )
                            },
                            onSetCloudKeyExternal = { id, key ->
                                CloudModels.byId(id)?.provider?.let { vm.setProviderKey(it, key, id) }
                            },
                            onCancelDownloadExternal = { vm.cancelDownload() },
                            onSelectModelExternal = { id ->
                                if (id.startsWith("local:")) {
                                    val localId = id.removePrefix("local:")
                                    if (localId !in ui.downloadedIds) {
                                        homeViewModel.openSettingsSection(
                                            com.musa.ai.ui.home.SettingsSection.DOWNLOADABLE_MODELS
                                        )
                                    } else {
                                        ModelCatalog.ALL.firstOrNull { it.id == localId }
                                            ?.let { vm.selectModel(it) }
                                    }
                                } else if (id.startsWith("cloud:")) {
                                    val cm = CloudModels.byId(id.removePrefix("cloud:"))
                                    val key = when (cm?.provider) {
                                        com.musa.ai.cloud.CloudProvider.OPENROUTER -> ui.openRouterKey
                                        com.musa.ai.cloud.CloudProvider.GROQ -> ui.groqKey
                                        else -> ui.geminiKey
                                    }
                                    if (key.isBlank()) {
                                        homeViewModel.openSettingsSection(
                                            com.musa.ai.ui.home.SettingsSection.CLOUD_MODELS
                                        )
                                    } else {
                                        vm.selectCloudModel(id.removePrefix("cloud:"))
                                    }
                                }
                            },
                            onSendExternal = sendReal,
                            onStopExternal = { vm.interruptGeneration() },
                            onNewChatExternal = { vm.newChat() },
                            onClearHistoryExternal = {
                                homeViewModel.clearHistory()
                                vm.newChat()
                            },
                            onDownloadModelExternal = { id ->
                                ModelCatalog.ALL.firstOrNull { it.id == id }?.let { vm.downloadModel(it) }
                            },
                            onActivateModelExternal = { id ->
                                ModelCatalog.ALL.firstOrNull { it.id == id }?.let { vm.selectModel(it) }
                            },
                            onDeleteModelExternal = { id ->
                                ModelCatalog.ALL.firstOrNull { it.id == id }?.let { vm.deleteModel(it) }
                            },
                            onSelectAppearanceExternal = { mode ->
                                vm.setDarkMode(
                                    if (mode == AppAppearanceMode.DARK ||
                                        (mode == AppAppearanceMode.SYSTEM && systemDark)
                                    ) {
                                        DarkModePreference.DARK
                                    } else {
                                        DarkModePreference.LIGHT
                                    }
                                )
                            },
                            forceSettings = ui.showSettings,
                            onDestinationSettingsChange = { vm.toggleSettings(it) }
                        )
                    }
                    if (ui.showSettings) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            com.musa.ai.shadow.ShadowTrialCard(
                                controller = shadowTrialController,
                                modifier = Modifier
                                    .heightIn(max = 420.dp)
                                    .verticalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            }
        }
    }
}
