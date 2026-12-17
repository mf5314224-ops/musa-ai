package com.musa.ai.ui.settings

import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.AgentTaskStatus
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.DefaultCloudModels
import com.musa.ai.ui.home.DefaultConnections
import com.musa.ai.ui.home.DefaultExtensions
import com.musa.ai.ui.home.DefaultToolOptions
import com.musa.ai.ui.home.MemoryNoteEntry
import com.musa.ai.ui.home.ModelDownloadStatus
import com.musa.ai.ui.home.MusaHomeUiState
import com.musa.ai.ui.home.PhoneControlLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

class MusaSettingsController(
    private val settingsStore: MusaSettingsStore,
    private val modelManager: LocalModelManager,
    private val councilRepository: AgentCouncilRepository =
        InMemoryAgentCouncilRepository(emptyList()),
    private val capabilityChecker: DeviceCapabilityChecker,
    private val homeStateFlow: MutableStateFlow<MusaHomeUiState>,
    private val onClearHistoryRequested: () -> Unit,
    private val onCancelPendingApprovalForTask: (taskId: String) -> Unit,
    private val onStatusNotice: (String) -> Unit,
    private val scope: CoroutineScope
) {
    private val activeDownloadJobs = mutableMapOf<String, Job>()
    private val progressByModelId = mutableMapOf<String, Int>()
    private var activeLocalModelId: String? = null

    /**
     * استعادة كل الإعدادات المحفوظة ومزامنة النماذج الموجودة فعليًا على الجهاز عند بدء التطبيق.
     */
    fun hydrateInitialState() {
        val saved = settingsStore.load()
        val installedIds = modelManager.listInstalledModelIds()
        activeLocalModelId = saved.activeLocalModelId?.takeIf { it in installedIds }
            ?: installedIds.firstOrNull()

        homeStateFlow.update { current ->
            current.copy(
                downloadableModels = buildDownloadableModelsState(
                    installedIds = installedIds,
                    activeLocalModelId = activeLocalModelId
                ),
                cloudModels = DefaultCloudModels,
                selectedCloudModelId = saved.selectedCloudModelId
                    .takeIf { id -> DefaultCloudModels.any { it.id == id } }
                    ?: DefaultCloudModels.first().id,
                isPhoneControlEnabled = saved.isPhoneControlEnabled,
                phoneControlLevel = saved.phoneControlLevel,
                isMemoryEnabled = saved.isMemoryEnabled,
                memoryEntries = saved.memoryEntries,
                connections = DefaultConnections.map { item ->
                    item.copy(isConnected = item.id in saved.connectedConnectionIds)
                },
                extensions = DefaultExtensions.map { item ->
                    item.copy(isEnabled = item.id in saved.enabledExtensionIds)
                },
                toolOptions = DefaultToolOptions.map { item ->
                    item.copy(isEnabled = item.id in saved.enabledToolIds)
                },
                appearanceMode = saved.appearanceMode,
                isVoiceRepliesEnabled = saved.isVoiceRepliesEnabled,
                isNotificationsEnabled = saved.isNotificationsEnabled
            )
        }
    }

    /* --- 1. النماذج المحمّلة على الجهاز --- */

    fun downloadModel(modelId: String) {
        if (activeDownloadJobs[modelId]?.isActive == true) return
        val targetModel = homeStateFlow.value.downloadableModels.firstOrNull { it.id == modelId } ?: return
        if (targetModel.status == ModelDownloadStatus.DOWNLOADED) {
            activateDownloadedModel(modelId)
            return
        }

        if (!modelManager.hasEnoughStorageFor(modelId)) {
            onStatusNotice("المساحة المتوفرة على الهاتف غير كافية لتحميل ${targetModel.title}.")
            return
        }

        if (capabilityChecker.isMeteredConnection()) {
            onStatusNotice("يتم التحميل عبر بيانات الهاتف، راقب استهلاك الباقة.")
        }

        progressByModelId[modelId] = 5
        refreshDownloadableModels()

        activeDownloadJobs[modelId] = scope.launch {
            val result = modelManager.downloadModel(modelId) { percent ->
                progressByModelId[modelId] = percent.coerceIn(0, 100)
                refreshDownloadableModels()
            }
            progressByModelId.remove(modelId)
            activeDownloadJobs.remove(modelId)

            when (result) {
                ModelDownloadResult.Success -> {
                    if (activeLocalModelId == null) {
                        activeLocalModelId = modelId
                    }
                    refreshDownloadableModels()
                    persistSnapshot()
                    onStatusNotice("تم تحميل «${targetModel.title}» بنجاح.")
                }

                is ModelDownloadResult.Failed -> {
                    refreshDownloadableModels()
                    onStatusNotice(result.reasonArabic)
                }
            }
        }
    }

    fun activateDownloadedModel(modelId: String) {
        val installed = modelManager.listInstalledModelIds()
        if (modelId !in installed) {
            onStatusNotice("قم بتحميل النموذج أولًا قبل استخدامه.")
            return
        }
        activeLocalModelId = modelId
        refreshDownloadableModels()
        persistSnapshot()
        val title = homeStateFlow.value.downloadableModels.firstOrNull { it.id == modelId }?.title ?: ""
        onStatusNotice("تم تفعيل النموذج المحلي: $title")
    }

    fun deleteDownloadedModel(modelId: String) {
        activeDownloadJobs.remove(modelId)?.cancel()
        progressByModelId.remove(modelId)

        val deleted = modelManager.deleteModel(modelId)
        if (!deleted) {
            onStatusNotice("تعذّر حذف ملف النموذج حاليًا.")
            return
        }
        if (activeLocalModelId == modelId) {
            activeLocalModelId = modelManager.listInstalledModelIds().firstOrNull()
        }
        refreshDownloadableModels()
        persistSnapshot()
        onStatusNotice("تم حذف النموذج وتفريغ مساحته.")
    }

    /* --- 2. النماذج السحابية --- */

    fun selectCloudModel(modelId: String) {
        val chosen = homeStateFlow.value.cloudModels.firstOrNull { it.id == modelId } ?: return
        homeStateFlow.update { it.copy(selectedCloudModelId = chosen.id) }
        persistSnapshot()
        onStatusNotice("تم اختيار النموذج السحابي: ${chosen.title}")
    }

    /* --- 3. التحكم بالهاتف ومستوى التحكم --- */

    fun setPhoneControlEnabled(enabled: Boolean) {
        homeStateFlow.update { it.copy(isPhoneControlEnabled = enabled) }
        persistSnapshot()
        onStatusNotice(
            if (enabled) "فعّل خدمة موسى من إعدادات إمكانية الوصول ليتحكم بالهاتف."
            else "تم إيقاف التحكم بالهاتف مؤقتًا."
        )
        if (enabled) capabilityChecker.openAccessibilitySettings()
    }

    fun selectPhoneControlLevel(level: PhoneControlLevel) {
        homeStateFlow.update {
            it.copy(
                isPhoneControlEnabled = true,
                phoneControlLevel = level
            )
        }
        persistSnapshot()
        onStatusNotice("مستوى التحكم: ${SimpleArabicCopy.phoneControlLevelTitle(level)}")
    }

    fun openDeviceAccessibilitySettings(): Boolean = capabilityChecker.openAccessibilitySettings()

    /* --- 4. الذاكرة --- */

    fun setMemoryEnabled(enabled: Boolean) {
        homeStateFlow.update { it.copy(isMemoryEnabled = enabled) }
        persistSnapshot()
    }

    fun addMemory(rawContent: String, timeLabel: String = "الآن"): Boolean {
        val state = homeStateFlow.value
        val cleaned = SimpleArabicCopy.cleanUserSummary(rawContent)
        if (!state.isMemoryEnabled || cleaned.isBlank()) return false
        if (state.memoryEntries.any { it.content.equals(cleaned, ignoreCase = true) }) return false

        val newEntry = MemoryNoteEntry(
            id = "mem-${UUID.randomUUID().toString().take(8)}",
            content = cleaned,
            timeLabel = timeLabel
        )
        homeStateFlow.update { current ->
            current.copy(memoryEntries = listOf(newEntry) + current.memoryEntries)
        }
        persistSnapshot()
        return true
    }

    fun deleteMemory(memoryId: String) {
        homeStateFlow.update { current ->
            current.copy(memoryEntries = current.memoryEntries.filterNot { it.id == memoryId })
        }
        persistSnapshot()
    }

    fun clearMemory() {
        homeStateFlow.update { it.copy(memoryEntries = emptyList()) }
        persistSnapshot()
        onStatusNotice("تم مسح الذكريات المحفوظة.")
    }

    /* --- 5. الوصلات --- */

    fun setConnectionState(connectionId: String, connected: Boolean) {
        if (connected && !capabilityChecker.isConnectionSupported(connectionId)) {
            onStatusNotice("هذه الوصلة غير متاحة على الجهاز حاليًا.")
            return
        }
        homeStateFlow.update { current ->
            current.copy(
                connections = current.connections.map { item ->
                    if (item.id == connectionId) item.copy(isConnected = connected) else item
                }
            )
        }
        persistSnapshot()
    }

    /* --- 6. الإضافات --- */

    fun setExtensionEnabled(extensionId: String, enabled: Boolean) {
        homeStateFlow.update { current ->
            current.copy(
                extensions = current.extensions.map { item ->
                    if (item.id == extensionId) item.copy(isEnabled = enabled) else item
                }
            )
        }
        persistSnapshot()
    }

    /* --- 7. مظهر التطبيق (داكن / فاتح / حسب الجهاز) --- */

    fun selectAppearanceMode(mode: AppAppearanceMode) {
        homeStateFlow.update { it.copy(appearanceMode = mode) }
        persistSnapshot()
    }

    /* --- 8. السجل والمهام والأدوات --- */

    fun clearHistory() {
        onClearHistoryRequested()
        onStatusNotice("تم مسح سجل المحادثات.")
    }

    fun stopTask(taskId: String) {
        onCancelPendingApprovalForTask(taskId)
        homeStateFlow.update { current ->
            current.copy(
                taskEntries = current.taskEntries.map { task ->
                    if (task.id == taskId) task.copy(status = AgentTaskStatus.CANCELLED) else task
                }
            )
        }
        onStatusNotice("تم إيقاف المهمة.")
    }

    fun setToolEnabled(toolId: String, enabled: Boolean) {
        homeStateFlow.update { current ->
            current.copy(
                toolOptions = current.toolOptions.map { tool ->
                    if (tool.id == toolId) tool.copy(isEnabled = enabled) else tool
                }
            )
        }
        persistSnapshot()
    }

    /* --- 9. تفضيلات الصوت والإشعارات --- */

    fun setVoiceRepliesEnabled(enabled: Boolean) {
        homeStateFlow.update { it.copy(isVoiceRepliesEnabled = enabled) }
        persistSnapshot()
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        homeStateFlow.update { it.copy(isNotificationsEnabled = enabled) }
        persistSnapshot()
    }


/* --- 10. مجلس الوكلاء (قراءة عند الطلب من الهاتف بدون تشغيل خلفي) --- */

    fun loadAgentCouncil() {
        homeStateFlow.update { it.copy(isCouncilLoading = true, councilErrorMessage = null) }
        scope.launch {
            val snapshot = councilRepository.loadMessages()
            homeStateFlow.update {
                it.copy(
                    councilMessages = snapshot.messages,
                    councilSourceLabel = snapshot.sourceLabel,
                    councilErrorMessage = snapshot.errorMessage,
                    isCouncilLoading = false
                )
            }
        }
    }

    fun attachAgentCouncilFile(uriString: String, displayName: String?) {
        homeStateFlow.update { it.copy(isCouncilLoading = true, councilErrorMessage = null) }
        scope.launch {
            val snapshot = councilRepository.attachChatFileUri(uriString, displayName)
            homeStateFlow.update {
                it.copy(
                    councilMessages = snapshot.messages,
                    councilSourceLabel = snapshot.sourceLabel,
                    councilErrorMessage = snapshot.errorMessage,
                    isCouncilLoading = false
                )
            }
            onStatusNotice("تم ربط ملف مجلس الوكلاء.")
        }
    }

    fun postToAgentCouncil(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            val snapshot = councilRepository.postUserMessage(
                senderName = SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL,
                text = trimmed
            )
            homeStateFlow.update {
                it.copy(
                    councilMessages = snapshot.messages,
                    councilSourceLabel = snapshot.sourceLabel,
                    councilErrorMessage = snapshot.errorMessage
                )
            }
        }
    }

    fun cancelAllDownloads() {
        activeDownloadJobs.values.forEach { it.cancel() }
        activeDownloadJobs.clear()
        progressByModelId.clear()
    }

    /* --- دوال داخلية --- */

    private fun refreshDownloadableModels() {
        val installed = modelManager.listInstalledModelIds()
        homeStateFlow.update { current ->
            current.copy(
                downloadableModels = buildDownloadableModelsState(
                    installedIds = installed,
                    activeLocalModelId = activeLocalModelId,
                    downloadingProgress = progressByModelId.toMap()
                )
            )
        }
    }

    private fun persistSnapshot() {
        val state = homeStateFlow.value
        settingsStore.save(
            PersistedSettingsSnapshot(
                activeLocalModelId = activeLocalModelId,
                selectedCloudModelId = state.selectedCloudModelId,
                isPhoneControlEnabled = state.isPhoneControlEnabled,
                phoneControlLevel = state.phoneControlLevel,
                isMemoryEnabled = state.isMemoryEnabled,
                memoryEntries = state.memoryEntries,
                connectedConnectionIds = state.connections.filter { it.isConnected }.map { it.id }.toSet(),
                enabledExtensionIds = state.extensions.filter { it.isEnabled }.map { it.id }.toSet(),
                enabledToolIds = state.toolOptions.filter { it.isEnabled }.map { it.id }.toSet(),
                appearanceMode = state.appearanceMode,
                isVoiceRepliesEnabled = state.isVoiceRepliesEnabled,
                isNotificationsEnabled = state.isNotificationsEnabled
            )
        )
    }
}