package com.musa.ai.ui.settings

import com.musa.ai.ui.home.AgentTaskStatus
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.GuardedAgentTaskExecutor
import com.musa.ai.ui.home.InMemoryWorkspaceStore
import com.musa.ai.ui.home.LocalFirstChatBackend
import com.musa.ai.ui.home.ModelDownloadStatus
import com.musa.ai.ui.home.MusaHomeViewModel
import com.musa.ai.ui.home.PhoneControlLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MusaSettingsWiringUnitTest {

    private fun createEnv(
        settingsStore: InMemorySettingsStore = InMemorySettingsStore(),
        modelManager: InMemoryLocalModelManager = InMemoryLocalModelManager(),
        workspaceStore: InMemoryWorkspaceStore = InMemoryWorkspaceStore(),
        capabilityChecker: FakeDeviceCapabilityChecker = FakeDeviceCapabilityChecker()
    ): MusaHomeViewModel {
        val testDispatcher = UnconfinedTestDispatcher()
        return MusaHomeViewModel(
            workspaceStore = workspaceStore,
            settingsStore = settingsStore,
            localModelManager = modelManager,
            capabilityChecker = capabilityChecker,
            chatBackend = LocalFirstChatBackend(),
            agentExecutor = GuardedAgentTaskExecutor(),
            scope = CoroutineScope(testDispatcher),
            agentDispatcher = testDispatcher
        )
    }

    @Test
    fun downloadableModelsDownloadActivateDeleteAndRespectLowStorage() = runTest {
        val store = InMemorySettingsStore()
        val manager = InMemoryLocalModelManager(initialInstalledIds = setOf("qwen3.5-4b"))
        val vm = createEnv(settingsStore = store, modelManager = manager)

        // منع التحميل عند نقص المساحة
        manager.simulateLowStorage = true
        vm.settings.downloadModel("qwen3.5-9b")
        assertEquals(
            ModelDownloadStatus.NOT_DOWNLOADED,
            vm.homeUiState.value.downloadableModels.first { it.id == "qwen3.5-9b" }.status
        )

        // تحميل فعلي وتفعيل وحفظ ثم حذف
        manager.simulateLowStorage = false
        vm.settings.downloadModel("qwen3.5-9b")
        assertEquals(
            ModelDownloadStatus.DOWNLOADED,
            vm.homeUiState.value.downloadableModels.first { it.id == "qwen3.5-9b" }.status
        )

        vm.settings.activateDownloadedModel("qwen3.5-9b")
        assertTrue(vm.homeUiState.value.downloadableModels.first { it.id == "qwen3.5-9b" }.isActive)
        assertEquals("qwen3.5-9b", store.load().activeLocalModelId)

        vm.settings.deleteDownloadedModel("qwen3.5-9b")
        assertEquals(
            ModelDownloadStatus.NOT_DOWNLOADED,
            vm.homeUiState.value.downloadableModels.first { it.id == "qwen3.5-9b" }.status
        )
        assertTrue(vm.homeUiState.value.downloadableModels.first { it.id == "qwen3.5-4b" }.isActive)
    }

    @Test
    fun cloudModelsAppearanceConnectionsExtensionsToolsVoiceAndNotificationsPersistAcrossRestarts() = runTest {
        val store = InMemorySettingsStore()
        val vm1 = createEnv(settingsStore = store)

        vm1.settings.selectCloudModel("gemini-2.5-flash")
        vm1.settings.selectAppearanceMode(AppAppearanceMode.LIGHT)
        vm1.settings.setConnectionState("conn_calendar", true)
        vm1.settings.setExtensionEnabled("ext_translation", true)
        vm1.settings.setToolEnabled("quick_search", false)
        vm1.settings.setVoiceRepliesEnabled(false)
        vm1.settings.setNotificationsEnabled(false)

        // محاكاة إعادة تشغيل التطبيق من نفس المخزن
        val vm2 = createEnv(settingsStore = store)
        val restored = vm2.homeUiState.value

        assertEquals("gemini-2.5-flash", restored.selectedCloudModelId)
        assertEquals(AppAppearanceMode.LIGHT, restored.appearanceMode)
        assertTrue(restored.connections.first { it.id == "conn_calendar" }.isConnected)
        assertTrue(restored.extensions.first { it.id == "ext_translation" }.isEnabled)
        assertFalse(restored.toolOptions.first { it.id == "quick_search" }.isEnabled)
        assertFalse(restored.isVoiceRepliesEnabled)
        assertFalse(restored.isNotificationsEnabled)
    }

    @Test
    fun memoryToggleAddDeleteClearAndSerializationWorkProperly() = runTest {
        val store = InMemorySettingsStore()
        val vm = createEnv(settingsStore = store)

        // حفظ تلقائي من المحادثة عند تفعيل الذاكرة
        vm.sendMessage("تذكر أن أفضّل الإجابات المختصرة")
        assertEquals(1, vm.homeUiState.value.memoryEntries.size)
        val firstId = vm.homeUiState.value.memoryEntries.first().id

        // إضافة يدوية وحذف عنصر ثم مسح الكل
        assertTrue(vm.settings.addMemory("أعمل بنظام أندرويد يوميًا"))
        assertEquals(2, vm.homeUiState.value.memoryEntries.size)

        vm.settings.deleteMemory(firstId)
        assertEquals(1, vm.homeUiState.value.memoryEntries.size)

        // التحقق من التسلسل النقي ذهابًا وإيابًا
        val encoded = SharedPrefsSettingsStore.encodeMemories(vm.homeUiState.value.memoryEntries)
        val decoded = SharedPrefsSettingsStore.decodeMemories(encoded)
        assertEquals(vm.homeUiState.value.memoryEntries, decoded)

        vm.settings.setMemoryEnabled(false)
        assertFalse(vm.settings.addMemory("لن يُحفظ أثناء الإيقاف"))

        vm.settings.clearMemory()
        assertTrue(vm.homeUiState.value.memoryEntries.isEmpty())
    }

    @Test
    fun phoneControlLevelsAndDeviceToolDirectlyGovernAgentExecutionAndTaskStopping() = runTest {
        val store = InMemorySettingsStore()
        val vm = createEnv(settingsStore = store)

        vm.toggleAgentMode()

        // 1) مستوى الاطّلاع فقط: لا يطلب موافقة ولا يلمس الجهاز
        vm.settings.selectPhoneControlLevel(PhoneControlLevel.OBSERVE_ONLY)
        vm.sendMessage("افتح واتساب وأرسل رسالة")
        assertNull(vm.homeUiState.value.pendingApproval)
        assertEquals(AgentTaskStatus.COMPLETED, vm.homeUiState.value.taskEntries.first().status)

        // 2) مستوى سؤال قبل كل خطوة: يطلب موافقة، وإيقاف المهمة من الإعدادات يلغي الموافقة المعلّقة
        vm.settings.selectPhoneControlLevel(PhoneControlLevel.ASK_EVERY_STEP)
        vm.sendMessage("أرسل رسالة على واتساب")
        assertNotNull(vm.homeUiState.value.pendingApproval)
        val waitingTaskId = vm.homeUiState.value.taskEntries.first().id
        assertEquals(AgentTaskStatus.WAITING_APPROVAL, vm.homeUiState.value.taskEntries.first().status)

        vm.settings.stopTask(waitingTaskId)
        assertNull(vm.homeUiState.value.pendingApproval)
        assertEquals(AgentTaskStatus.CANCELLED, vm.homeUiState.value.taskEntries.first().status)

        // 3) إيقاف التحكم بالهاتف يمنع التنفيذ فورًا
        vm.settings.setPhoneControlEnabled(false)
        vm.sendMessage("افتح الإعدادات")
        assertNull(vm.homeUiState.value.pendingApproval)
        assertEquals(AgentTaskStatus.CANCELLED, vm.homeUiState.value.taskEntries.first().status)

        // 4) مسح السجل يمسح المحادثات من المخزن والواجهة
        vm.settings.clearHistory()
        assertTrue(vm.homeUiState.value.historyEntries.isEmpty())
        assertTrue(vm.homeUiState.value.messages.isEmpty())
    }
}