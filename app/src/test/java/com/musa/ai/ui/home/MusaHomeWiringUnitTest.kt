package com.musa.ai.ui.home

import com.musa.ai.ui.copy.SimpleArabicCopy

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
class MusaHomeWiringUnitTest {

    private class FakeVoiceController : VoiceInteractionController {
        var dictationStarted = 0
        var voiceChatStarted = 0
        var voiceChatStopped = 0
        val spokenReplies = mutableListOf<String>()
        var lastDictationCallback: ((String) -> Unit)? = null
        var lastVoiceUtteranceCallback: ((String) -> Unit)? = null

        override fun startDictation(onResult: (String) -> Unit, onError: (String) -> Unit) {
            dictationStarted++
            lastDictationCallback = onResult
        }

        override fun stopDictation() = Unit

        override fun startVoiceChat(onUserUtterance: (String) -> Unit, onError: (String) -> Unit) {
            voiceChatStarted++
            lastVoiceUtteranceCallback = onUserUtterance
        }

        override fun speakReply(text: String) {
            spokenReplies += text
        }

        override fun stopVoiceChat() {
            voiceChatStopped++
        }

        override fun release() = Unit
    }

    private fun createVm(
        store: InMemoryWorkspaceStore = InMemoryWorkspaceStore(),
        voice: FakeVoiceController = FakeVoiceController()
    ): Triple<MusaHomeViewModel, InMemoryWorkspaceStore, FakeVoiceController> {
        val testDispatcher = UnconfinedTestDispatcher()
        val vm = MusaHomeViewModel(
            workspaceStore = store,
            chatBackend = LocalFirstChatBackend(),
            agentExecutor = GuardedAgentTaskExecutor(),
            voiceController = voice,
            scope = CoroutineScope(testDispatcher),
            agentDispatcher = testDispatcher
        )
        return Triple(vm, store, voice)
    }

    @Test
    fun sendingChatPersistsConversationHistoryAndSwitchesModel() = runTest {
        val (vm, store, _) = createVm()

        vm.selectModel("local:qwen3.5-4b")
        assertEquals("local:qwen3.5-4b", vm.homeUiState.value.selectedModelId)
        assertEquals("local:qwen3.5-4b", store.loadPreferences().selectedModelId)

        vm.sendMessage("رتب لي يومي")
        assertEquals(2, vm.homeUiState.value.messages.size)
        assertEquals(1, vm.homeUiState.value.historyEntries.size)
        assertTrue(vm.extrasState.value.libraryItems.isNotEmpty())

        val savedId = vm.homeUiState.value.historyEntries.first().id
        vm.startNewChat()
        assertTrue(vm.homeUiState.value.messages.isEmpty())

        vm.openConversation(savedId)
        assertEquals(2, vm.homeUiState.value.messages.size)
        assertEquals(savedId, vm.homeUiState.value.activeConversationId)
    }

    @Test
    fun agentModeRequiresApprovalForWhatsAppAndUpdatesTaskOnApproveAndReject() = runTest {
        val (vm, _, _) = createVm()

        vm.toggleAgentMode()
        assertTrue(vm.homeUiState.value.isAgentModeEnabled)

        // إرسال مهمة تتطلب موافقة (واتساب)
        vm.sendMessage("أرسل رسالة على واتساب لأحمد")
        assertNotNull(vm.homeUiState.value.pendingApproval)
        assertEquals(AgentTaskStatus.WAITING_APPROVAL, vm.homeUiState.value.taskEntries.first().status)

        // موافقة فعلية تنفّذ المهمة وتحدّث حالتها إلى مكتملة
        vm.approvePendingAction()
        assertNull(vm.homeUiState.value.pendingApproval)
        assertEquals(AgentTaskStatus.COMPLETED, vm.homeUiState.value.taskEntries.first().status)

        // مهمة ثانية يتم رفضها فتتحول إلى متوقفة
        vm.sendMessage("احذف آخر ملف")
        assertNotNull(vm.homeUiState.value.pendingApproval)
        vm.rejectPendingAction()
        assertNull(vm.homeUiState.value.pendingApproval)
        assertEquals(AgentTaskStatus.CANCELLED, vm.homeUiState.value.taskEntries.first().status)
    }

    @Test
    fun micDictationAndVoiceChatModeWorkEndToEnd() = runTest {
        val (vm, _, voice) = createVm()

        // الميكروفون يكتب الكلام في مسودة الرسالة
        vm.onMicClick()
        assertEquals(1, voice.dictationStarted)
        assertTrue(vm.extrasState.value.isDictating)
        voice.lastDictationCallback?.invoke("صباح الخير يا موسى")
        assertFalse(vm.extrasState.value.isDictating)
        assertEquals("صباح الخير يا موسى", vm.extrasState.value.draftText)

        // وضع الدردشة الصوتية يستقبل جملة ويرد عليها صوتيًا ثم ينغلق بنظافة
        vm.toggleVoiceChatMode()
        assertTrue(vm.homeUiState.value.isVoiceChatModeActive)
        assertEquals(1, voice.voiceChatStarted)

        voice.lastVoiceUtteranceCallback?.invoke("ما هي خطة اليوم؟")
        assertTrue(voice.spokenReplies.isNotEmpty())

        vm.toggleVoiceChatMode()
        assertFalse(vm.homeUiState.value.isVoiceChatModeActive)
        assertEquals(1, voice.voiceChatStopped)
    }

    @Test
    fun allDrawerItemsAndSubscriptionAndPlusAttachmentsExecuteRealLogic() = runTest {
        val (vm, store, _) = createVm()

        // 1) الاشتراك
        vm.openSubscriptionSheet()
        assertEquals(HomeActiveOverlay.Subscription, vm.extrasState.value.activeOverlay)
        vm.selectSubscriptionPlan("الباقة المتقدمة")
        // لا ترقية وهمية: الباقة تبقى مجانية مع تنبيه صادق.
        assertEquals(SimpleArabicCopy.ACCOUNT_PLAN_FREE, vm.homeUiState.value.accountPlanLabel)
        assertTrue(vm.extrasState.value.statusNotice.orEmpty().contains("غير مفعّلة"))

        // 2) الصور + إرفاق من زر +
        vm.onDrawerItemSelected(DrawerNavItem.IMAGES)
        assertEquals(HomeActiveOverlay.Images, vm.extrasState.value.activeOverlay)
        vm.attachPickedItem("صورة_الفاتورة.jpg", "content://images/1", isImage = true)
        assertEquals(1, vm.extrasState.value.savedImages.size)
        assertEquals(1, vm.extrasState.value.pendingAttachments.size)

        // 3) المكتبة وإدراج نص محفوظ في المسودة
        vm.saveMessageToLibrary("ملاحظة", "اجتماع الساعة الخامسة")
        vm.onDrawerItemSelected(DrawerNavItem.LIBRARY)
        assertEquals(HomeActiveOverlay.Library, vm.extrasState.value.activeOverlay)
        val libId = vm.extrasState.value.libraryItems.first().id
        vm.insertLibraryItemIntoDraft(libId)
        assertEquals("اجتماع الساعة الخامسة", vm.extrasState.value.draftText)

        // 4) التخصيص وحفظه
        vm.onDrawerItemSelected(DrawerNavItem.CUSTOMIZE)
        assertEquals(HomeActiveOverlay.Customize, vm.extrasState.value.activeOverlay)
        vm.saveCustomization("محمود", "إجابات قصيرة ومباشرة")
        assertEquals("محمود", vm.homeUiState.value.profileDisplayName)
        assertEquals("إجابات قصيرة ومباشرة", store.loadPreferences().customInstructions)

        // 5) المشروعات وإنشاء مشروع وتفعيله
        vm.onDrawerItemSelected(DrawerNavItem.PROJECTS)
        assertEquals(HomeActiveOverlay.Projects, vm.extrasState.value.activeOverlay)
        vm.createProject("إطلاق التطبيق", "خطوات سريعة ومركّزة")
        assertEquals("إطلاق التطبيق", vm.extrasState.value.activeProject?.name)

        // 6) الأدوات توجه مباشرة لقسم الأدوات في الإعدادات
        vm.onDrawerItemSelected(DrawerNavItem.TOOLS)
        assertEquals(SettingsSection.TOOLS, vm.navigateToSettingsSection.value)
    }
}