package com.musa.ai.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.ChatHistoryEntry
import com.musa.ai.ui.home.DownloadableModelEntry
import com.musa.ai.ui.home.MusaDestination
import com.musa.ai.ui.home.MusaHomeOverlayHost
import com.musa.ai.ui.home.MusaHomeScreen
import com.musa.ai.ui.home.MusaHomeViewModel
import com.musa.ai.ui.home.SettingsSection
import com.musa.ai.ui.home.SimpleChatMessage
import com.musa.ai.ui.settings.MusaSettingsScreen

/**
 * جذر الواجهة الموصول: كل زر في الرئيسية والإعدادات ومجلس الوكلاء له فعل.
 *
 * عند تمرير تجاوزات خارجية (من MainActivity) تكون المحادثة والنماذج
 * والموافقة حقيقية عبر ChatViewModel وبوابة الموافقة، ويبقى
 * MusaHomeViewModel حاملًا للإعدادات المحفوظة والمجلس والصوت والمرفقات.
 * بدون تجاوزات يعمل الجذر مستقلًا كما في اختبارات الواجهة.
 */
@Composable
fun MusaWiredAppRoot(
    viewModel: MusaHomeViewModel,
    onApproveExternal: (() -> Unit)? = null,
    onRejectExternal: (() -> Unit)? = null,
    externalMessages: List<SimpleChatMessage>? = null,
    externalIsThinking: Boolean? = null,
    hasExternalPendingApproval: Boolean = false,
    externalPendingApproval: PendingApprovalRequest? = null,
    externalHistoryEntries: List<ChatHistoryEntry>? = null,
    externalDownloadableModels: List<DownloadableModelEntry>? = null,
    externalModelOptions: List<com.musa.ai.ui.home.ModelOption>? = null,
    externalCloudModels: List<com.musa.ai.ui.home.CloudModelEntry>? = null,
    onSetCloudKeyExternal: ((String, String) -> Unit)? = null,
    onSendExternal: ((String) -> Unit)? = null,
    onStopExternal: (() -> Unit)? = null,
    onNewChatExternal: (() -> Unit)? = null,
    onClearHistoryExternal: (() -> Unit)? = null,
    onDownloadModelExternal: ((String) -> Unit)? = null,
    onCancelDownloadExternal: (() -> Unit)? = null,
    onSelectModelExternal: ((String) -> Unit)? = null,
    onActivateModelExternal: ((String) -> Unit)? = null,
    onDeleteModelExternal: ((String) -> Unit)? = null,
    onSelectAppearanceExternal: ((AppAppearanceMode) -> Unit)? = null,
    forceSettings: Boolean? = null,
    onDestinationSettingsChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val rawUiState by viewModel.homeUiState.collectAsState()
    val extras by viewModel.extrasState.collectAsState()
    val requestedSettingsSection by viewModel.navigateToSettingsSection.collectAsState()

    val uiState = rawUiState.copy(
        messages = if (externalMessages == null) rawUiState.messages else externalMessages + rawUiState.messages.filter { it.isAgentTask },
        isThinking = externalIsThinking ?: rawUiState.isThinking,
        pendingApproval = externalPendingApproval ?: rawUiState.pendingApproval,
        historyEntries = externalHistoryEntries ?: rawUiState.historyEntries,
        downloadableModels = externalDownloadableModels ?: rawUiState.downloadableModels,
        availableModels = externalModelOptions ?: rawUiState.availableModels,
        cloudModels = externalCloudModels ?: rawUiState.cloudModels
    )

    var destination by rememberSaveable { mutableStateOf(MusaDestination.CHAT) }
    var settingsSection by rememberSaveable { mutableStateOf(SettingsSection.OVERVIEW) }
    var pendingAudioAction by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(requestedSettingsSection) {
        if (requestedSettingsSection != null) {
            settingsSection = requestedSettingsSection!!
            destination = MusaDestination.SETTINGS
            viewModel.consumeSettingsNavigation()
        }
    }

    LaunchedEffect(forceSettings) {
        if (forceSettings != null) {
            destination = if (forceSettings) MusaDestination.SETTINGS else MusaDestination.CHAT
        }
    }

    LaunchedEffect(destination) {
        onDestinationSettingsChange?.invoke(destination == MusaDestination.SETTINGS)
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            when (pendingAudioAction) {
                "mic" -> viewModel.onMicClick()
                "voice" -> viewModel.toggleVoiceChatMode()
            }
        } else {
            viewModel.setStatusNotice("إذن الميكروفون غير مفعّل، فلا يمكن التقاط الصوت.")
        }
        pendingAudioAction = null
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            takePersistableRead(context, uri)
            val name = resolveDisplayName(context, uri) ?: "صورة مرفقة"
            viewModel.attachPickedItem(displayName = name, uriString = uri.toString(), isImage = true)
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            takePersistableRead(context, uri)
            val name = resolveDisplayName(context, uri) ?: "ملف مرفق"
            viewModel.attachPickedItem(displayName = name, uriString = uri.toString(), isImage = false)
        }
    }

    val councilFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            // إذن دائم حتى يتذكّر التطبيق ملف المجلس بعد إعادة التشغيل.
            takePersistableRead(context, uri)
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val name = resolveDisplayName(context, uri)
            viewModel.settings.attachAgentCouncilFile(uri.toString(), name)
        }
    }

    fun runWithAudioPermission(actionKey: String, action: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            action()
        } else {
            pendingAudioAction = actionKey
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    BackHandler(enabled = destination == MusaDestination.SETTINGS) {
        destination = MusaDestination.CHAT
    }

    when (destination) {
        MusaDestination.CHAT -> {
            MusaHomeScreen(
                uiState = uiState,
                onSendMessage = { text ->
                    val handler = onSendExternal
                    if (handler != null) handler(text) else viewModel.sendMessage(text)
                },
                onToggleAgentMode = { viewModel.toggleAgentMode() },
                onSelectModel = { viewModel.selectModel(it); onSelectModelExternal?.invoke(it) },
                onSelectDrawerItem = { viewModel.onDrawerItemSelected(it) },
                onSelectHistory = { historyId -> viewModel.openConversation(historyId) },
                onRenameConversation = { id, title -> viewModel.renameConversation(id, title) },
                onDeleteConversation = { id -> viewModel.deleteConversation(id) },
                onTogglePinConversation = { id -> viewModel.togglePinConversation(id) },
                onOpenSettings = {
                    settingsSection = SettingsSection.OVERVIEW
                    destination = MusaDestination.SETTINGS
                },
                onNewChat = {
                    viewModel.startNewChat()
                    onNewChatExternal?.invoke()
                },
                onApproveRequest = {
                    viewModel.approvePendingAction()
                    onApproveExternal?.invoke()
                },
                onRejectRequest = {
                    viewModel.rejectPendingAction()
                    onRejectExternal?.invoke()
                },
                onOpenSubscription = { viewModel.openSubscriptionSheet() },
                onMicClick = { runWithAudioPermission("mic") { viewModel.onMicClick() } },
                onVoiceModeClick = {
                    if (uiState.isVoiceChatModeActive) {
                        viewModel.toggleVoiceChatMode()
                    } else {
                        runWithAudioPermission("voice") { viewModel.toggleVoiceChatMode() }
                    }
                },
                externalDraft = extras.draftText,
                onExternalDraftChange = { viewModel.updateDraft(it) },
                statusNotice = extras.statusNotice,
                activeProjectName = extras.activeProject?.name,
                pendingAttachments = extras.pendingAttachments,
                onRemoveAttachment = { viewModel.removeAttachment(it) },
                onReplaceAttachment = { id, uri, name -> viewModel.replaceAttachment(id, uri, name) },
                onStopGeneration = { onStopExternal?.invoke() },
                onAttachImageClick = { imagePickerLauncher.launch("image/*") },
                onAttachFileClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                modifier = modifier
            )

            MusaHomeOverlayHost(
                uiState = uiState,
                extras = extras,
                onDismiss = { viewModel.closeOverlay() },
                onSelectPlan = { viewModel.selectSubscriptionPlan(it) },
                onPickImageFromDevice = {
                    viewModel.closeOverlay()
                    imagePickerLauncher.launch("image/*")
                },
                onUseSavedImage = { viewModel.useSavedImageInChat(it) },
                onInsertLibraryItem = { viewModel.insertLibraryItemIntoDraft(it) },
                onSaveCustomization = { name, instructions ->
                    viewModel.saveCustomization(name, instructions)
                },
                onCreateProject = { name, instruction -> viewModel.createProject(name, instruction) },
                onSelectProject = { viewModel.selectProject(it) }
            )
        }

        MusaDestination.SETTINGS -> MusaSettingsScreen(
            historyEntries = uiState.historyEntries,
            taskEntries = uiState.taskEntries,
            toolOptions = uiState.toolOptions,
            initialSection = settingsSection,
            onSelectHistory = { historyId ->
                viewModel.openConversation(historyId)
                destination = MusaDestination.CHAT
            },
            onClearHistory = {
                val handler = onClearHistoryExternal
                if (handler != null) handler() else viewModel.settings.clearHistory()
            },
            onStopTask = { viewModel.stopTask(it) },
            onDeleteTask = { viewModel.deleteTask(it) },
            onToggleTool = { toolId, enabled -> viewModel.settings.setToolEnabled(toolId, enabled) },
            onNewChat = {
                viewModel.startNewChat()
                onNewChatExternal?.invoke()
                destination = MusaDestination.CHAT
            },
            onBack = { destination = MusaDestination.CHAT },
            profileDisplayName = uiState.profileDisplayName,
            accountPlanLabel = uiState.accountPlanLabel,
            downloadableModels = uiState.downloadableModels,
            cloudModels = uiState.cloudModels,
            selectedCloudModelId = uiState.selectedCloudModelId,
            connections = uiState.connections,
            extensions = uiState.extensions,
            memoryEntries = uiState.memoryEntries,
            isMemoryEnabled = uiState.isMemoryEnabled,
            isPhoneControlEnabled = uiState.isPhoneControlEnabled,
            phoneControlLevel = uiState.phoneControlLevel,
            appearanceMode = uiState.appearanceMode,
            isVoiceRepliesEnabled = uiState.isVoiceRepliesEnabled,
            isNotificationsEnabled = uiState.isNotificationsEnabled,
            onOpenSubscription = {
                destination = MusaDestination.CHAT
                viewModel.openSubscriptionSheet()
            },
            onDownloadModel = { modelId ->
                val handler = onDownloadModelExternal
                if (handler != null) handler(modelId) else viewModel.settings.downloadModel(modelId)
            },
            onCancelDownloadModel = { onCancelDownloadExternal?.invoke() },
            onActivateDownloadedModel = { modelId ->
                val handler = onActivateModelExternal
                if (handler != null) handler(modelId) else viewModel.settings.activateDownloadedModel(modelId)
            },
            onDeleteDownloadedModel = { modelId ->
                val handler = onDeleteModelExternal
                if (handler != null) handler(modelId) else viewModel.settings.deleteDownloadedModel(modelId)
            },
            onSelectCloudModel = { viewModel.settings.selectCloudModel(it) },
            onSetCloudKey = { id, key -> onSetCloudKeyExternal?.invoke(id, key) },
            onTogglePhoneControl = { viewModel.settings.setPhoneControlEnabled(it) },
            onSelectPhoneControlLevel = { viewModel.settings.selectPhoneControlLevel(it) },
            onToggleMemory = { viewModel.settings.setMemoryEnabled(it) },
            onDeleteMemory = { viewModel.settings.deleteMemory(it) },
            onClearMemory = { viewModel.settings.clearMemory() },
            onToggleConnection = { connectionId, connected ->
                viewModel.settings.setConnectionState(connectionId, connected)
            },
            onToggleExtension = { extensionId, enabled ->
                viewModel.settings.setExtensionEnabled(extensionId, enabled)
            },
            onSelectAppearanceMode = { mode ->
                viewModel.settings.selectAppearanceMode(mode)
                onSelectAppearanceExternal?.invoke(mode)
            },
            onToggleVoiceReplies = { viewModel.settings.setVoiceRepliesEnabled(it) },
            onToggleNotifications = { viewModel.settings.setNotificationsEnabled(it) },
            onOpenAccessibilitySettings = { viewModel.settings.openDeviceAccessibilitySettings() },
            councilMessages = uiState.councilMessages,
            isCouncilLoading = uiState.isCouncilLoading,
            councilSourceLabel = uiState.councilSourceLabel,
            councilErrorMessage = uiState.councilErrorMessage,
            onRefreshCouncil = { viewModel.settings.loadAgentCouncil() },
            onPickCouncilFile = {
                councilFilePickerLauncher.launch(arrayOf("text/*", "application/json", "*/*"))
            },
            onSendCouncilMessage = { text -> viewModel.settings.postToAgentCouncil(text) },
            modifier = modifier
        )
    }
}

private fun takePersistableRead(context: Context, uri: Uri) {
    runCatching {
        context.contentResolver.takePersistableUriPermission(
            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }
}

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
}
