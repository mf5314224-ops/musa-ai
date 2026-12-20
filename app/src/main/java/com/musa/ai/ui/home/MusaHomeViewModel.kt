package com.musa.ai.ui.home

import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.settings.AgentCouncilRepository
import com.musa.ai.ui.settings.DeviceCapabilityChecker
import com.musa.ai.ui.settings.FakeDeviceCapabilityChecker
import com.musa.ai.ui.settings.InMemoryAgentCouncilRepository
import com.musa.ai.ui.settings.InMemoryLocalModelManager
import com.musa.ai.ui.settings.InMemorySettingsStore
import com.musa.ai.ui.settings.LocalModelManager
import com.musa.ai.ui.settings.MusaSettingsController
import com.musa.ai.ui.settings.MusaSettingsStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

sealed interface HomeActiveOverlay {
    data object None : HomeActiveOverlay
    data object Subscription : HomeActiveOverlay
    data object Images : HomeActiveOverlay
    data object Library : HomeActiveOverlay
    data object Customize : HomeActiveOverlay
    data object Projects : HomeActiveOverlay
}

data class MusaInteractiveExtrasState(
    val draftText: String = "",
    val isDictating: Boolean = false,
    val statusNotice: String? = null,
    val activeOverlay: HomeActiveOverlay = HomeActiveOverlay.None,
    val customInstructions: String = "",
    val savedImages: List<SavedImageItem> = emptyList(),
    val libraryItems: List<LibrarySavedItem> = emptyList(),
    val projects: List<WorkspaceProject> = DefaultWorkspaceProjects,
    val activeProjectId: String? = null,
    val pendingAttachments: List<PendingAttachment> = emptyList()
) {
    val activeProject: WorkspaceProject?
        get() = projects.firstOrNull { it.id == activeProjectId }
}

/**
 * حامل حالة الواجهة والإعدادات والمجلس والصوت والمرفقات.
 * المحادثة الحقيقية والنماذج والموافقة تعمل عبر ChatViewModel وبوابة
 * الموافقة في MainActivity؛ sendMessage هنا مسار مستقل للاختبارات فقط
 * ولا يُستدعى في التطبيق عند وجود externalSendHandler.
 */
class MusaHomeViewModel(
    private val workspaceStore: MusaLocalWorkspaceStore,
    private val settingsStore: MusaSettingsStore = InMemorySettingsStore(),
    private val localModelManager: LocalModelManager = InMemoryLocalModelManager(),
    private val capabilityChecker: DeviceCapabilityChecker = FakeDeviceCapabilityChecker(),
    private val councilRepository: AgentCouncilRepository = InMemoryAgentCouncilRepository(emptyList()),
    private val chatBackend: ChatInferenceBackend = LocalFirstChatBackend(),
    appContext: android.content.Context? = null,
    private val agentExecutor: AgentTaskExecutor =
        GuardedAgentTaskExecutor(actionBridge = AccessibilityRealAgentActionBridge(appContext)),
    private val voiceController: VoiceInteractionController? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    // تخطيط المهمة قد ينتظر بين الخطوات، فيبقى خارج الخيط الرئيسي في
    // الإنتاج؛ حقنه يجعل الاختبارات حتمية بدل سباق مع خيط IO حقيقي.
    private val agentDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val initialPrefs = workspaceStore.loadPreferences()
    private val initialConversations = workspaceStore.loadConversations()

    private val _homeUiState = MutableStateFlow(
        MusaHomeUiState(
            selectedModelId = initialPrefs.selectedModelId,
            selectedCloudModelId = initialPrefs.selectedCloudModelId,
            profileDisplayName = initialPrefs.profileDisplayName,
            accountPlanLabel = initialPrefs.accountPlanLabel,
            isMemoryEnabled = initialPrefs.isMemoryEnabled,
            isPhoneControlEnabled = initialPrefs.isPhoneControlEnabled,
            phoneControlLevel = initialPrefs.phoneControlLevel,
            appearanceMode = initialPrefs.appearanceMode,
            historyEntries = initialConversations.map { it.entry },
            taskEntries = workspaceStore.loadTasks()
        )
    )
    val homeUiState: StateFlow<MusaHomeUiState> = _homeUiState.asStateFlow()

    private val _extrasState = MutableStateFlow(
        MusaInteractiveExtrasState(
            customInstructions = initialPrefs.customInstructions,
            savedImages = workspaceStore.loadSavedImages(),
            libraryItems = workspaceStore.loadLibraryItems(),
            projects = workspaceStore.loadProjects()
        )
    )
    val extrasState: StateFlow<MusaInteractiveExtrasState> = _extrasState.asStateFlow()

    private val _navigateToSettingsSection = MutableStateFlow<SettingsSection?>(null)
    val navigateToSettingsSection: StateFlow<SettingsSection?> = _navigateToSettingsSection.asStateFlow()

    private val pendingTaskByApprovalId = mutableMapOf<String, String>()

    /** إرسال حقيقي من MainActivity (ChatViewModel). عند وجوده لا يُستخدم مسار الاختبارات. */
    var externalSendHandler: ((String) -> Unit)? = null

    val settings: MusaSettingsController = MusaSettingsController(
        settingsStore = settingsStore,
        modelManager = localModelManager,
        capabilityChecker = capabilityChecker,
        councilRepository = councilRepository,
        homeStateFlow = _homeUiState,
        onClearHistoryRequested = { clearHistory() },
        onCancelPendingApprovalForTask = { taskId -> cancelApprovalLinkedToTask(taskId) },
        onStatusNotice = { notice -> _extrasState.update { it.copy(statusNotice = notice) } },
        scope = scope
    )

    init {
        settings.hydrateInitialState()
    }

    private fun cancelApprovalLinkedToTask(taskId: String) {
        val currentApproval = _homeUiState.value.pendingApproval ?: return
        if (pendingTaskByApprovalId[currentApproval.requestId] == taskId) {
            pendingTaskByApprovalId.remove(currentApproval.requestId)
            _homeUiState.update { it.copy(pendingApproval = null) }
        }
    }

    fun setStatusNotice(notice: String?) {
        _extrasState.update { it.copy(statusNotice = notice) }
    }

    fun clearAttachments() {
        _extrasState.update { it.copy(pendingAttachments = emptyList()) }
    }

    private var lastSpokenMessageId: String? = null

    /** نطق رد المساعد الحقيقي عند تفعيل الدردشة الصوتية والردود الصوتية. */
    fun speakReplyIfVoiceActive(messageId: String, replyText: String) {
        if (messageId == lastSpokenMessageId || replyText.isBlank()) return
        val state = _homeUiState.value
        if (!state.isVoiceChatModeActive || !state.isVoiceRepliesEnabled) return
        lastSpokenMessageId = messageId
        voiceController?.speakReply(replyText)
    }

    /* --- 1. أزرار الشاشة الرئيسية --- */

    fun updateDraft(newValue: String) {
        _extrasState.update { it.copy(draftText = newValue, statusNotice = null) }
    }

    fun dismissNotice() {
        _extrasState.update { it.copy(statusNotice = null) }
    }

    fun toggleAgentMode() {
        _homeUiState.update { current ->
            current.copy(isAgentModeEnabled = !current.isAgentModeEnabled)
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return

        val stateSnapshot = _homeUiState.value
        if (stateSnapshot.isMemoryEnabled) {
            val memoryPrefix = listOf("تذكر أن ", "تذكر ان ", "احفظ في الذاكرة ")
                .firstOrNull { text.startsWith(it) }
            if (memoryPrefix != null) {
                settings.addMemory(text.removePrefix(memoryPrefix).trim())
            } else {
                // تعلّم تلقائي من المحادثة: تفضيلات ومعلومات شخصية
                val learnMarkers = listOf(
                    "أنا بحب", "انا بحب", "بحب ", "أحب ", "احب ", "بفضل ", "أفضل ", "افضل ",
                    "ما بحبش", "مابحبش", "بكره ", "اسمي ", "أنا من ", "انا من ",
                    "شغلي ", "بشتغل ", "عندي محل", "تليفوني ", "عاوزك دايما", "عايزك دايما"
                )
                if (learnMarkers.any { text.contains(it) } && text.length in 4..200) {
                    settings.addMemory(text)
                }
            }
        }
        val extrasSnapshot = _extrasState.value
        val conversationId = stateSnapshot.activeConversationId ?: "conv-${UUID.randomUUID().toString().take(8)}"

        val userMessage = SimpleChatMessage(
            id = "u-${UUID.randomUUID().toString().take(8)}",
            text = text,
            isFromUser = true,
            isAgentTask = stateSnapshot.isAgentModeEnabled
        )
        val updatedMessages = stateSnapshot.messages + userMessage
        val usedAttachments = extrasSnapshot.pendingAttachments

        _extrasState.update {
            it.copy(
                draftText = "",
                pendingAttachments = emptyList(),
                statusNotice = null
            )
        }
        _homeUiState.update {
            it.copy(
                activeConversationId = conversationId,
                messages = updatedMessages,
                // مؤشر الانتظار يعمل للمهمة أيضًا حتى يظهر زر الإيقاف.
                isThinking = true
            )
        }
        persistCurrentConversation(
            conversationId = conversationId,
            messages = updatedMessages,
            projectId = extrasSnapshot.activeProjectId
        )

        if (stateSnapshot.isAgentModeEnabled) {
            handleAgentTaskSubmission(
                conversationId = conversationId,
                commandText = text
            )
        } else {
            scope.launch {
                val reply = chatBackend.generateReply(
                    prompt = text,
                    model = stateSnapshot.selectedModel,
                    customInstructions = extrasSnapshot.customInstructions,
                    projectContext = extrasSnapshot.activeProject,
                    memoryNotes = if (stateSnapshot.isMemoryEnabled) stateSnapshot.memoryEntries else emptyList(),
                    attachments = usedAttachments
                )
                appendAssistantReply(
                    conversationId = conversationId,
                    replyText = reply,
                    isAgentTask = false,
                    speakIfVoiceActive = _homeUiState.value.isVoiceChatModeActive
                )
            }
        }
    }

    private fun handleAgentTaskSubmission(
        conversationId: String,
        commandText: String
    ) {
        val taskId = "task-${UUID.randomUUID().toString().take(8)}"
        val current = _homeUiState.value
        val deviceActionsToolEnabled = current.toolOptions
            .firstOrNull { it.id == "device_actions" }?.isEnabled ?: true
        // التنفيذ على خيط خلفي: فيه انتظار بين الخطوات، وكان يجمّد
        // الواجهة كلها لو عمل على الخيط الرئيسي.
        scope.launch {
            val outcome = withContext(agentDispatcher) {
                agentExecutor.planTask(
                    taskId = taskId,
                    commandText = commandText,
                    isPhoneControlEnabled = current.isPhoneControlEnabled && deviceActionsToolEnabled,
                    controlLevel = current.phoneControlLevel
                )
            }
            applyAgentOutcome(conversationId, taskId, commandText, outcome)
        }
    }

    private fun applyAgentOutcome(
        conversationId: String,
        taskId: String,
        commandText: String,
        outcome: AgentExecutionOutcome
    ) {

        when (outcome) {
            is AgentExecutionOutcome.BlockedByControlSetting -> {
                val entry = AgentTaskEntry(
                    id = taskId,
                    title = SimpleArabicCopy.cleanUserSummary(commandText),
                    status = AgentTaskStatus.CANCELLED,
                    timeLabel = "الآن"
                )
                _homeUiState.update { it.copy(taskEntries = listOf(entry) + it.taskEntries) }
                appendAssistantReply(conversationId, outcome.replyText, isAgentTask = true, speakIfVoiceActive = false)
                persistTasks()
            }

            is AgentExecutionOutcome.FailedImmediately -> {
                val entry = AgentTaskEntry(
                    id = taskId,
                    title = SimpleArabicCopy.cleanUserSummary(commandText),
                    status = AgentTaskStatus.CANCELLED,
                    timeLabel = "الآن"
                )
                _homeUiState.update { it.copy(taskEntries = listOf(entry) + it.taskEntries) }
                appendAssistantReply(conversationId, outcome.replyText, isAgentTask = true, speakIfVoiceActive = false)
                persistTasks()
            }

            is AgentExecutionOutcome.CompletedImmediately -> {
                val entry = AgentTaskEntry(
                    id = taskId,
                    title = SimpleArabicCopy.cleanUserSummary(commandText),
                    status = AgentTaskStatus.COMPLETED,
                    timeLabel = "الآن"
                )
                _homeUiState.update { it.copy(taskEntries = listOf(entry) + it.taskEntries) }
                appendAssistantReply(conversationId, outcome.replyText, isAgentTask = true, speakIfVoiceActive = false)
                persistTasks()
            }

            is AgentExecutionOutcome.RequiresApproval -> {
                val entry = AgentTaskEntry(
                    id = taskId,
                    title = SimpleArabicCopy.cleanUserSummary(commandText),
                    status = AgentTaskStatus.WAITING_APPROVAL,
                    timeLabel = "الآن"
                )
                pendingTaskByApprovalId[outcome.request.requestId] = taskId
                _homeUiState.update {
                    it.copy(
                        taskEntries = listOf(entry) + it.taskEntries,
                        pendingApproval = outcome.request
                    )
                }
                appendAssistantReply(conversationId, outcome.waitingReplyText, isAgentTask = true, speakIfVoiceActive = false)
                persistTasks()
            }
        }
    }

    fun approvePendingAction() {
        val pending = _homeUiState.value.pendingApproval ?: return
        val taskId = pendingTaskByApprovalId.remove(pending.requestId)
        val resultText = agentExecutor.executeApproved(pending)

        _homeUiState.update { current ->
            current.copy(
                pendingApproval = null,
                taskEntries = current.taskEntries.map { task ->
                    if (task.id == taskId) task.copy(status = AgentTaskStatus.COMPLETED) else task
                }
            )
        }
        val activeConvId = _homeUiState.value.activeConversationId ?: return
        persistTasks()
        appendAssistantReply(activeConvId, resultText, isAgentTask = true, speakIfVoiceActive = false)
    }

    fun rejectPendingAction() {
        val pending = _homeUiState.value.pendingApproval ?: return
        val taskId = pendingTaskByApprovalId.remove(pending.requestId)

        _homeUiState.update { current ->
            current.copy(
                pendingApproval = null,
                taskEntries = current.taskEntries.map { task ->
                    if (task.id == taskId) task.copy(status = AgentTaskStatus.CANCELLED) else task
                }
            )
        }
        val activeConvId = _homeUiState.value.activeConversationId ?: return
        appendAssistantReply(
            activeConvId,
            "تم إلغاء الخطوة بناءً على اختيارك ولم يتم تنفيذ أي إجراء.",
            isAgentTask = true,
            speakIfVoiceActive = false
        )
        persistTasks()
    }

    /* --- 2. الميكروفون ووضع الدردشة الصوتية --- */

    fun onMicClick() {
        if (_extrasState.value.isDictating) {
            voiceController?.stopDictation()
            _extrasState.update { it.copy(isDictating = false) }
            return
        }

        if (voiceController == null) {
            _extrasState.update { it.copy(statusNotice = "التقاط الصوت غير متصل بعد.") }
            return
        }

        _extrasState.update { it.copy(isDictating = true, statusNotice = "جارٍ الاستماع لصوتك...") }
        voiceController.startDictation(
            onResult = { spoken ->
                _extrasState.update { current ->
                    val merged = if (current.draftText.isBlank()) spoken else "${current.draftText.trim()} $spoken"
                    current.copy(
                        draftText = merged,
                        isDictating = false,
                        statusNotice = null
                    )
                }
            },
            onError = { message ->
                _extrasState.update { it.copy(isDictating = false, statusNotice = message) }
            }
        )
    }

    fun toggleVoiceChatMode() {
        val currentlyActive = _homeUiState.value.isVoiceChatModeActive
        if (currentlyActive) {
            voiceController?.stopVoiceChat()
            _homeUiState.update { it.copy(isVoiceChatModeActive = false) }
            _extrasState.update { it.copy(statusNotice = null) }
        } else {
            _homeUiState.update { it.copy(isVoiceChatModeActive = true) }
            voiceController?.startVoiceChat(
                onUserUtterance = { spoken ->
                    val handler = externalSendHandler
                    if (handler != null) handler(spoken) else sendMessage(spoken)
                },
                onError = { message ->
                    _extrasState.update { it.copy(statusNotice = message) }
                }
            )
        }
    }

    /* --- 3. قائمة الزائد (+) واختيار النموذج والمرفقات --- */

    fun selectModel(modelId: String) {
        if (_homeUiState.value.availableModels.none { it.id == modelId }) return
        _homeUiState.update { it.copy(selectedModelId = modelId) }
        savePreferencesSnapshot()
    }

    fun attachPickedItem(displayName: String, uriString: String, isImage: Boolean) {
        val cleanName = displayName.trim().ifEmpty { if (isImage) "صورة مرفقة" else "ملف مرفق" }
        val attachment = PendingAttachment(
            id = "att-${UUID.randomUUID().toString().take(8)}",
            displayName = cleanName,
            uriString = uriString,
            isImage = isImage
        )
        _extrasState.update { current ->
            val updatedImages = if (isImage) {
                listOf(
                    SavedImageItem(
                        id = attachment.id,
                        title = cleanName,
                        uriString = uriString,
                        timeLabel = "الآن"
                    )
                ) + current.savedImages
            } else {
                current.savedImages
            }
            if (isImage) workspaceStore.saveImages(updatedImages)
            current.copy(
                pendingAttachments = current.pendingAttachments + attachment,
                savedImages = updatedImages,
                statusNotice = "تمت إضافة: $cleanName"
            )
        }
    }

    fun replaceAttachment(attachmentId: String, uriString: String, displayName: String) {
        _extrasState.update { current ->
            current.copy(
                pendingAttachments = current.pendingAttachments.map {
                    if (it.id == attachmentId) it.copy(uriString = uriString, displayName = displayName) else it
                },
                statusNotice = "تم قص الصورة المرفقة"
            )
        }
    }

    fun removeAttachment(attachmentId: String) {
        _extrasState.update { current ->
            current.copy(pendingAttachments = current.pendingAttachments.filterNot { it.id == attachmentId })
        }
    }

    /* --- 4. زر الاشتراك والشريط الجانبي (الصور، المكتبة، تخصيص، المشروعات، الأدوات، المحادثات، محادثة جديدة) --- */

    fun openSubscriptionSheet() {
        _extrasState.update { it.copy(activeOverlay = HomeActiveOverlay.Subscription) }
    }

    fun selectSubscriptionPlan(planLabel: String) {
        // لا ترقية وهمية: الباقة المدفوعة غير مفعّلة بعد ولا يُخصم أي مبلغ.
        _extrasState.update {
            it.copy(
                activeOverlay = HomeActiveOverlay.None,
                statusNotice = if (planLabel == SimpleArabicCopy.ACCOUNT_PLAN_FREE) {
                    "باقتك الحالية: ${SimpleArabicCopy.ACCOUNT_PLAN_FREE}."
                } else {
                    "الباقة المتقدمة غير مفعّلة بعد، وباقتك الحالية مجانية دون أي خصم."
                }
            )
        }
    }

    fun onDrawerItemSelected(item: DrawerNavItem) {
        _homeUiState.update { it.copy(activeDrawerItem = item) }
        when (item) {
            DrawerNavItem.IMAGES -> _extrasState.update { it.copy(activeOverlay = HomeActiveOverlay.Images) }
            DrawerNavItem.LIBRARY -> _extrasState.update { it.copy(activeOverlay = HomeActiveOverlay.Library) }
            DrawerNavItem.CUSTOMIZE -> _extrasState.update { it.copy(activeOverlay = HomeActiveOverlay.Customize) }
            DrawerNavItem.PROJECTS -> _extrasState.update { it.copy(activeOverlay = HomeActiveOverlay.Projects) }
            DrawerNavItem.TOOLS -> _navigateToSettingsSection.value = SettingsSection.TOOLS
        }
    }

    fun consumeSettingsNavigation() {
        _navigateToSettingsSection.value = null
    }

    fun openSettingsSection(section: SettingsSection) {
        _navigateToSettingsSection.value = section
    }

    fun closeOverlay() {
        _extrasState.update { it.copy(activeOverlay = HomeActiveOverlay.None) }
    }

    fun saveCustomization(displayName: String, customInstructions: String) {
        val cleanName = displayName.trim().ifEmpty { "محمود" }
        val cleanInstructions = customInstructions.trim()
        _homeUiState.update { it.copy(profileDisplayName = cleanName) }
        _extrasState.update {
            it.copy(
                customInstructions = cleanInstructions,
                activeOverlay = HomeActiveOverlay.None,
                statusNotice = "تم حفظ تفضيلات التخصيص."
            )
        }
        savePreferencesSnapshot()
    }

    fun createProject(name: String, instruction: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val newProject = WorkspaceProject(
            id = "proj-${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            instruction = instruction.trim().ifEmpty { "ساعدني في هذا المشروع بوضوح." }
        )
        val updated = listOf(newProject) + _extrasState.value.projects
        workspaceStore.saveProjects(updated)
        _extrasState.update {
            it.copy(
                projects = updated,
                activeProjectId = newProject.id,
                activeOverlay = HomeActiveOverlay.None,
                statusNotice = "تم تفعيل مشروع: $cleanName"
            )
        }
    }

    fun selectProject(projectId: String?) {
        _extrasState.update { current ->
            val projectTitle = current.projects.firstOrNull { it.id == projectId }?.name
            current.copy(
                activeProjectId = projectId,
                activeOverlay = HomeActiveOverlay.None,
                statusNotice = if (projectTitle != null) "المشروع النشط: $projectTitle" else "العودة للمحادثة العامة"
            )
        }
    }

    fun saveMessageToLibrary(title: String, content: String) {
        val item = LibrarySavedItem(
            id = "lib-${UUID.randomUUID().toString().take(8)}",
            title = title.trim().ifEmpty { "عنصر محفوظ" },
            content = content.trim(),
            timeLabel = "الآن"
        )
        val updated = listOf(item) + _extrasState.value.libraryItems
        workspaceStore.saveLibraryItems(updated)
        _extrasState.update { it.copy(libraryItems = updated, statusNotice = "تم الحفظ في المكتبة.") }
    }

    fun insertLibraryItemIntoDraft(itemId: String) {
        val item = _extrasState.value.libraryItems.firstOrNull { it.id == itemId } ?: return
        _extrasState.update {
            it.copy(
                draftText = item.content,
                activeOverlay = HomeActiveOverlay.None
            )
        }
    }

    fun useSavedImageInChat(imageId: String) {
        val image = _extrasState.value.savedImages.firstOrNull { it.id == imageId } ?: return
        _extrasState.update { current ->
            current.copy(
                pendingAttachments = current.pendingAttachments + PendingAttachment(
                    id = "att-${UUID.randomUUID().toString().take(8)}",
                    displayName = image.title,
                    uriString = image.uriString,
                    isImage = true
                ),
                activeOverlay = HomeActiveOverlay.None,
                statusNotice = "تمت إضافة: ${image.title}"
            )
        }
    }

    fun openConversation(historyId: String) {
        val stored = workspaceStore.loadConversations().firstOrNull { it.entry.id == historyId } ?: return
        voiceController?.stopVoiceChat()
        _homeUiState.update {
            it.copy(
                activeConversationId = stored.entry.id,
                messages = stored.messages,
                isThinking = false,
                isVoiceChatModeActive = false,
                activeDrawerItem = null
            )
        }
        _extrasState.update { it.copy(activeProjectId = stored.projectId, statusNotice = null) }
    }

    fun startNewChat() {
        voiceController?.stopVoiceChat()
        _homeUiState.update {
            it.copy(
                activeConversationId = null,
                messages = emptyList(),
                isThinking = false,
                isVoiceChatModeActive = false,
                activeDrawerItem = null
            )
        }
        _extrasState.update {
            it.copy(
                draftText = "",
                pendingAttachments = emptyList(),
                statusNotice = null
            )
        }
    }

    fun clearHistory() {
        workspaceStore.clearConversations()
        _homeUiState.update {
            it.copy(
                historyEntries = emptyList(),
                activeConversationId = null,
                messages = emptyList()
            )
        }
    }

    fun stopTask(taskId: String) {
        _homeUiState.update { current ->
            current.copy(
                taskEntries = current.taskEntries.map { task ->
                    if (task.id == taskId) task.copy(status = AgentTaskStatus.CANCELLED) else task
                }
            )
        }
        persistTasks()
    }

    fun deleteTask(taskId: String) {
        cancelApprovalLinkedToTask(taskId)
        _homeUiState.update { current ->
            current.copy(taskEntries = current.taskEntries.filterNot { it.id == taskId })
        }
        workspaceStore.saveTasks(_homeUiState.value.taskEntries)
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        val title = newTitle.trim()
        if (title.isBlank()) return
        val stored = workspaceStore.loadConversations()
            .firstOrNull { it.entry.id == conversationId } ?: return
        workspaceStore.saveConversation(
            stored.copy(entry = stored.entry.copy(title = title))
        )
        _homeUiState.update { current ->
            current.copy(
                historyEntries = current.historyEntries.map {
                    if (it.id == conversationId) it.copy(title = title) else it
                }
            )
        }
    }

    fun togglePinConversation(conversationId: String) {
        val stored = workspaceStore.loadConversations()
            .firstOrNull { it.entry.id == conversationId } ?: return
        val updated = stored.copy(entry = stored.entry.copy(isPinned = !stored.entry.isPinned))
        workspaceStore.saveConversation(updated)
        _homeUiState.update { current ->
            current.copy(historyEntries = workspaceStore.loadConversations().map { it.entry })
        }
    }

    fun deleteConversation(conversationId: String) {
        workspaceStore.deleteConversation(conversationId)
        val remaining = workspaceStore.loadConversations()
        val wasActive = _homeUiState.value.activeConversationId == conversationId
        _homeUiState.update { current ->
            current.copy(
                historyEntries = remaining.map { it.entry },
                activeConversationId = if (wasActive) null else current.activeConversationId,
                messages = if (wasActive) emptyList() else current.messages
            )
        }
    }

    private fun persistTasks() {
        workspaceStore.saveTasks(_homeUiState.value.taskEntries)
    }

    fun setToolEnabled(toolId: String, enabled: Boolean) {
        _homeUiState.update { current ->
            current.copy(
                toolOptions = current.toolOptions.map { tool ->
                    if (tool.id == toolId) tool.copy(isEnabled = enabled) else tool
                }
            )
        }
    }

    fun onCleared() {
        settings.cancelAllDownloads()
        voiceController?.release()
        scope.cancel()
    }

    /* --- دوال داخلية --- */

    private fun appendAssistantReply(
        conversationId: String,
        replyText: String,
        isAgentTask: Boolean,
        speakIfVoiceActive: Boolean
    ) {
        val assistantMsg = SimpleChatMessage(
            id = "a-${UUID.randomUUID().toString().take(8)}",
            text = replyText,
            isFromUser = false,
            isAgentTask = isAgentTask
        )
        var updatedList: List<SimpleChatMessage> = emptyList()
        _homeUiState.update { current ->
            updatedList = current.messages + assistantMsg
            current.copy(
                messages = updatedList,
                isThinking = false
            )
        }
        persistCurrentConversation(
            conversationId = conversationId,
            messages = updatedList,
            projectId = _extrasState.value.activeProjectId
        )

        // حفظ تلقائي للردود المفيدة في المكتبة عند وجود أكثر من سطر
        if (replyText.length >= 24) {
            val title = updatedList.firstOrNull { it.isFromUser }?.text?.take(36) ?: "ملخص محادثة"
            val autoItem = LibrarySavedItem(
                id = "lib-${assistantMsg.id}",
                title = title,
                content = replyText,
                timeLabel = "الآن"
            )
            val updatedLibrary = (listOf(autoItem) + _extrasState.value.libraryItems).distinctBy { it.id }.take(30)
            workspaceStore.saveLibraryItems(updatedLibrary)
            _extrasState.update { it.copy(libraryItems = updatedLibrary) }
        }

        if (speakIfVoiceActive && _homeUiState.value.isVoiceRepliesEnabled) {
            voiceController?.speakReply(replyText)
        }
    }

    private fun persistCurrentConversation(
        conversationId: String,
        messages: List<SimpleChatMessage>,
        projectId: String?
    ) {
        if (messages.isEmpty()) return
        val firstUserText = messages.firstOrNull { it.isFromUser }?.text ?: SimpleArabicCopy.APP_NAME
        val lastText = messages.last().text
        val entry = ChatHistoryEntry(
            id = conversationId,
            title = firstUserText.take(40),
            lastMessagePreview = lastText.take(80),
            timeLabel = "الآن"
        )
        workspaceStore.saveConversation(
            StoredConversation(
                entry = entry,
                messages = messages,
                projectId = projectId
            )
        )
        val refreshed = workspaceStore.loadConversations().map { it.entry }
        _homeUiState.update { it.copy(historyEntries = refreshed) }
    }

    private fun savePreferencesSnapshot() {
        val state = _homeUiState.value
        val extras = _extrasState.value
        workspaceStore.savePreferences(
            MusaUserPreferencesSnapshot(
                selectedModelId = state.selectedModelId,
                selectedCloudModelId = state.selectedCloudModelId,
                profileDisplayName = state.profileDisplayName,
                customInstructions = extras.customInstructions,
                accountPlanLabel = state.accountPlanLabel,
                isMemoryEnabled = state.isMemoryEnabled,
                isPhoneControlEnabled = state.isPhoneControlEnabled,
                phoneControlLevel = state.phoneControlLevel,
                appearanceMode = state.appearanceMode
            )
        )
    }
}