package com.musa.ai.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.InMemoryWorkspaceStore
import com.musa.ai.ui.home.MusaHomeViewModel
import com.musa.ai.ui.settings.InMemoryAgentCouncilRepository
import com.musa.ai.ui.settings.InMemoryLocalModelManager
import com.musa.ai.ui.settings.InMemorySettingsStore
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentCouncilSettingsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun agentsCouncilSectionOpensFromSettingsDisplaysChatFiltersAndPostsDirectives() {
        val councilRepo = InMemoryAgentCouncilRepository()
        val viewModel = MusaHomeViewModel(
            workspaceStore = InMemoryWorkspaceStore(),
            settingsStore = InMemorySettingsStore(),
            localModelManager = InMemoryLocalModelManager(),
            councilRepository = councilRepo,
            scope = CoroutineScope(Dispatchers.Main.immediate)
        )

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                MusaWiredAppRoot(viewModel = viewModel)
            }
        }

        // فتح الإعدادات من الشريط الجانبي
        composeRule.onNodeWithTag("musa-menu-btn").performClick()
        composeRule.onNodeWithTag("musa-drawer-settings-btn").performClick()
        composeRule.onNodeWithTag("musa-settings-overview-list").assertIsDisplayed()

        // التمرير إلى «مجلس الوكلاء» وفتحه
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-agents-council"))
        composeRule.onNodeWithText(SimpleArabicCopy.SETTINGS_COUNCIL_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag("musa-settings-row-agents-council").performClick()

        // التحقق من عرض دردشة الوكلاء الموجودة في الهاتف
        composeRule.onNodeWithTag("musa-council-screen").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-council-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-council-msg-c-1").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-council-msg-c-3").assertIsDisplayed()
        composeRule.onNodeWithText("الحاضنة", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("لون التطبيق", substring = true).assertDoesNotExist()

        // التحديث اليدوي لقراءة أحدث الرسائل
        val beforeRefresh = councilRepo.refreshCallCount
        composeRule.onNodeWithTag("musa-council-refresh-btn").performClick()
        assertTrue(councilRepo.refreshCallCount > beforeRefresh)

        // تصفية رسائل المجلس عبر شريط البحث السفلي
        composeRule.onNodeWithTag("musa-settings-search-input").performTextInput("حارس الأمان")
        composeRule.onNodeWithTag("musa-council-msg-c-3").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-council-msg-c-1").assertDoesNotExist()
        composeRule.onNodeWithTag("musa-settings-search-clear").performClick()

        // إرسال توجيه جديد داخل مجلس الوكلاء
        composeRule.onNodeWithTag("musa-council-input").performTextInput("اعرضوا ملخص المهام الآن")
        composeRule.onNodeWithTag("musa-council-send-btn").performClick()
        composeRule.onNodeWithText("اعرضوا ملخص المهام الآن").assertIsDisplayed()

        // الرجوع يعيد لقائمة الإعدادات الموحدة
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()
        composeRule.onNodeWithTag("musa-settings-overview-list").assertIsDisplayed()
    }
}