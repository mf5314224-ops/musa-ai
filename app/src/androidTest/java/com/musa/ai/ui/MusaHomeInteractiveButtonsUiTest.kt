package com.musa.ai.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.ui.home.InMemoryWorkspaceStore
import com.musa.ai.ui.home.MusaHomeViewModel
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusaHomeInteractiveButtonsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun everyHomeDrawerAndPlusButtonPerformsRealAction() {
        val viewModel = MusaHomeViewModel(
            workspaceStore = InMemoryWorkspaceStore(),
            scope = CoroutineScope(Dispatchers.Main.immediate)
        )

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                MusaWiredAppRoot(viewModel = viewModel)
            }
        }

        // 1) زر الاشتراك يعمل ويحدّث الباقة
        composeRule.onNodeWithTag("musa-subscription-btn").performClick()
        composeRule.onNodeWithTag("musa-subscription-dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-plan-option-1").performClick()
        // لا ترقية وهمية من زر الاشتراك.
        assertEquals("الباقة المجانية", viewModel.homeUiState.value.accountPlanLabel)
        assertEquals(true, viewModel.extrasState.value.statusNotice.orEmpty().contains("غير مفعّلة"))

        // 2) زر + السفلي يفتح قائمة النماذج ويبدّل النموذج فعليًا
        composeRule.onNodeWithTag("musa-model-picker-btn").performClick()
        composeRule.onNodeWithTag("musa-model-picker-dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-model-option-deep").performClick()
        assertEquals("deep", viewModel.homeUiState.value.selectedModelId)

        // 3) إرسال رسالة من الاقتراح ينشئ محادثة وردًا حقيقيًا ويحفظها في السجل
        composeRule.onNodeWithTag("musa-suggestion-0").performClick()
        composeRule.onNodeWithTag("musa-chat-list").assertIsDisplayed()
        assertEquals(2, viewModel.homeUiState.value.messages.size)

        // 4) الشريط الجانبي: التخصيص والمشروعات والأدوات وزر الدردشة الأزرق
        composeRule.onNodeWithTag("musa-menu-btn").performClick()
        composeRule.onNodeWithTag("musa-drawer-item-customize").performClick()
        composeRule.onNodeWithTag("musa-customize-dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-customize-instructions-input").performTextInput("ردود مختصرة")
        composeRule.onNodeWithTag("musa-customize-save-btn").performClick()
        assertEquals("ردود مختصرة", viewModel.extrasState.value.customInstructions)

        composeRule.onNodeWithTag("musa-menu-btn").performClick()
        composeRule.onNodeWithTag("musa-drawer-item-projects").performClick()
        composeRule.onNodeWithTag("musa-projects-dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-new-project-name-input").performTextInput("مشروع موسى")
        composeRule.onNodeWithTag("musa-create-project-btn").performClick()
        assertEquals("مشروع موسى", viewModel.extrasState.value.activeProject?.name)

        // زر الأدوات في الشريط الجانبي يفتح قسم الأدوات داخل الإعدادات ثم العودة
        composeRule.onNodeWithTag("musa-menu-btn").performClick()
        composeRule.onNodeWithTag("musa-drawer-item-tools").performClick()
        composeRule.onNodeWithTag("musa-tools-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 5) وضع الوكيل يطلب الموافقة الفعلية وينفّذ عند الضغط على موافق
        composeRule.onNodeWithTag("musa-agent-mode-btn").performClick()
        composeRule.onNodeWithTag("musa-message-input").performTextInput("أرسل رسالة واتساب")
        composeRule.onNodeWithTag("musa-send-btn").performClick()
        composeRule.onNodeWithTag("hitl-approval-sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hitl-approve-btn").performClick()
        composeRule.onNodeWithTag("hitl-approval-sheet").assertDoesNotExist()
        composeRule.onNodeWithText("الحاضنة", substring = true).assertDoesNotExist()
    }
}