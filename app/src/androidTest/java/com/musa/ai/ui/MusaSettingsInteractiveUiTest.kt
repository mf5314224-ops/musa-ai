package com.musa.ai.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.ui.home.AgentTaskStatus
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.InMemoryWorkspaceStore
import com.musa.ai.ui.home.ModelDownloadStatus
import com.musa.ai.ui.home.MusaHomeViewModel
import com.musa.ai.ui.home.PhoneControlLevel
import com.musa.ai.ui.settings.InMemoryLocalModelManager
import com.musa.ai.ui.settings.InMemorySettingsStore
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusaSettingsInteractiveUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun allTenSettingsSectionsOperateEndToEndWithRealPersistence() {
        val settingsStore = InMemorySettingsStore()
        val viewModel = MusaHomeViewModel(
            workspaceStore = InMemoryWorkspaceStore(),
            settingsStore = settingsStore,
            localModelManager = InMemoryLocalModelManager(),
            scope = CoroutineScope(Dispatchers.Main.immediate)
        )

        // تجهيز محادثة ومهمة وذاكرة فعلية قبل فتح الإعدادات
        viewModel.sendMessage("تذكر أن أفضّل الشرح القصير")
        viewModel.toggleAgentMode()
        viewModel.sendMessage("أرسل رسالة على واتساب")

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                MusaWiredAppRoot(viewModel = viewModel)
            }
        }

        // فتح الإعدادات من الشريط الجانبي
        composeRule.onNodeWithTag("musa-menu-btn").performClick()
        composeRule.onNodeWithTag("musa-drawer-settings-btn").performClick()
        composeRule.onNodeWithTag("musa-settings-screen").assertIsDisplayed()
        composeRule.onNodeWithText("الحاضنة", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("لون التطبيق", substring = true).assertDoesNotExist()

        // 1) النماذج المحمّلة: تحميل ثم تفعيل
        composeRule.onNodeWithTag("musa-settings-row-downloadable-models").performClick()
        composeRule.onNodeWithTag("musa-download-model-btn-offline_balanced").performClick()
        assertEquals(
            ModelDownloadStatus.DOWNLOADED,
            viewModel.homeUiState.value.downloadableModels.first { it.id == "offline_balanced" }.status
        )
        composeRule.onNodeWithTag("musa-use-model-btn-offline_balanced").performClick()
        assertEquals("offline_balanced", settingsStore.load().activeLocalModelId)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 2) النماذج السحابية
        composeRule.onNodeWithTag("musa-settings-row-cloud-models").performClick()
        composeRule.onNodeWithTag("musa-cloud-model-cloud_smart").performClick()
        assertEquals("cloud_smart", settingsStore.load().selectedCloudModelId)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 3) التحكم بالهاتف ومستوى التحكم
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-phone-control"))
        composeRule.onNodeWithTag("musa-settings-row-phone-control").performClick()
        composeRule.onNodeWithTag("musa-phone-control-level-ask_important_only").performClick()
        assertEquals(PhoneControlLevel.ASK_IMPORTANT_ONLY, settingsStore.load().phoneControlLevel)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 4) الذاكرة: حذف الذكرى المحفوظة فعليًا
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-memory-manage"))
        composeRule.onNodeWithTag("musa-settings-row-memory-manage").performClick()
        val memId = viewModel.homeUiState.value.memoryEntries.first().id
        composeRule.onNodeWithTag("musa-delete-memory-$memId").performClick()
        assertTrue(settingsStore.load().memoryEntries.isEmpty())
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 5) المهام: إيقاف المهمة المعلّقة وإلغاء بطاقة الموافقة المرتبطة بها
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-tasks"))
        composeRule.onNodeWithTag("musa-settings-row-tasks").performClick()
        val taskId = viewModel.homeUiState.value.taskEntries.first().id
        composeRule.onNodeWithTag("musa-stop-task-$taskId").performClick()
        assertEquals(AgentTaskStatus.CANCELLED, viewModel.homeUiState.value.taskEntries.first().status)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 6) الأدوات
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-tools"))
        composeRule.onNodeWithTag("musa-settings-row-tools").performClick()
        composeRule.onNodeWithTag("musa-tool-toggle-smart_summary").performClick()
        assertFalse("smart_summary" in settingsStore.load().enabledToolIds)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 7) الوصلات
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-connections"))
        composeRule.onNodeWithTag("musa-settings-row-connections").performClick()
        composeRule.onNodeWithTag("musa-connection-btn-conn_calendar").performClick()
        assertTrue("conn_calendar" in settingsStore.load().connectedConnectionIds)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 8) الإضافات
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-extensions"))
        composeRule.onNodeWithTag("musa-settings-row-extensions").performClick()
        composeRule.onNodeWithTag("musa-extension-toggle-ext_translation").performClick()
        assertTrue("ext_translation" in settingsStore.load().enabledExtensionIds)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 9) المظهر والصوت والإشعارات
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-appearance"))
        composeRule.onNodeWithTag("musa-appearance-light").performClick()
        assertEquals(AppAppearanceMode.LIGHT, settingsStore.load().appearanceMode)

        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-voice"))
        composeRule.onNodeWithTag("musa-settings-row-voice").performClick()
        assertFalse(settingsStore.load().isVoiceRepliesEnabled)

        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-notifications"))
        composeRule.onNodeWithTag("musa-settings-row-notifications").performClick()
        assertFalse(settingsStore.load().isNotificationsEnabled)

        // 10) السجل: مسح السجل بالكامل
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-history"))
        composeRule.onNodeWithTag("musa-settings-row-history").performClick()
        composeRule.onNodeWithTag("musa-clear-history-btn").performClick()
        assertTrue(viewModel.homeUiState.value.historyEntries.isEmpty())
    }
}