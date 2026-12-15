package com.musa.ai.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.MusaHomeScreen
import com.musa.ai.ui.home.MusaHomeUiState
import com.musa.ai.ui.home.SimpleChatMessage
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusaHomeScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun welcomeScreenShowsSimpleArabicAndSendsMessage() {
        var state by mutableStateOf(MusaHomeUiState())

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                MusaHomeScreen(
                    uiState = state,
                    onSendMessage = { text ->
                        state = state.copy(
                            messages = state.messages + SimpleChatMessage(
                                id = "m-${state.messages.size + 1}",
                                text = text,
                                isFromUser = true
                            )
                        )
                    },
                    onNewChat = { state = MusaHomeUiState() },
                    onApproveRequest = {},
                    onRejectRequest = {}
                )
            }
        }

        composeRule.onNodeWithTag("musa-home-screen").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-welcome-state").assertIsDisplayed()
        composeRule.onNodeWithText(SimpleArabicCopy.WELCOME_TITLE).assertIsDisplayed()
        composeRule.onNodeWithText("MIKA", substring = true, ignoreCase = true).assertDoesNotExist()

        composeRule.onNodeWithTag("musa-message-input").performTextInput("مرحبا موسى")
        composeRule.onNodeWithTag("musa-send-btn").performClick()

        composeRule.onNodeWithTag("musa-chat-list").assertIsDisplayed()
        composeRule.onNodeWithText("مرحبا موسى").assertIsDisplayed()
        assertEquals(1, state.messages.size)
    }

    @Test
    fun approvalSheetUsesPlainArabicAndTriggersCallbacks() {
        var approved = false
        val request = PendingApprovalRequest(
            requestId = "req-1",
            toolName = "accessibility_type_text",
            targetAppOrResource = "com.whatsapp",
            summaryAr = "كتابة رسالة سريعة في المحادثة",
            redactedArgsPreview = "",
            riskTier = ActionRiskTier.EXTERNAL_COMM,
            createdAtMs = 1_000L
        )

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                MusaHomeScreen(
                    uiState = MusaHomeUiState(pendingApproval = request),
                    onSendMessage = {},
                    onNewChat = {},
                    onApproveRequest = { approved = true },
                    onRejectRequest = {}
                )
            }
        }

        composeRule.onNodeWithTag("hitl-approval-sheet").assertIsDisplayed()
        composeRule.onNodeWithText(SimpleArabicCopy.APPROVAL_HEADER).assertIsDisplayed()
        composeRule.onNodeWithText("المكان: واتساب").assertIsDisplayed()
        composeRule.onNodeWithText("accessibility_type_text", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("hitl-approve-btn").performClick()
        assertTrue(approved)
    }
}
