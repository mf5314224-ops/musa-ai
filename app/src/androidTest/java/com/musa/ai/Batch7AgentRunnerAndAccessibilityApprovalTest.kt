package com.musa.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.accessibility.AccessibilityDriver
import com.musa.ai.accessibility.GuardedAccessibilityExecutor
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.DeviceControlAction
import com.musa.ai.agent.GuardedAgentRunnerBridge
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.RunnerStepCommand
import com.musa.ai.agent.RunnerStepOutcome
import com.musa.ai.core.security.JvmAesGcmApprovalTokenCipher
import com.musa.ai.ui.components.HumanInTheLoopApprovalSheet
import com.musa.ai.ui.theme.LocalReducedMotion
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class Batch7AgentRunnerAndAccessibilityApprovalTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun runnerAccessibilityTapShowsApprovalSheetAndExecutesOnlyAfterApproveClick() {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val toolExecutor = GuardedAgentToolExecutor(coordinator)
        val rawTapCalls = AtomicInteger(0)

        val stubDriver = object : AccessibilityDriver {
            override fun isConnected() = true
            override fun currentForegroundPackage() = "com.whatsapp"
            override suspend fun readScreenHierarchy(includeInvisible: Boolean) = "<ok/>"
            override suspend fun inspectNode(nodeIdOrText: String) = "node"
            override suspend fun tapNodeOrPoint(labelOrId: String, x: Int?, y: Int?): Boolean {
                rawTapCalls.incrementAndGet()
                return true
            }
            override suspend fun longClickNode(labelOrId: String) = true
            override suspend fun typeTextIntoField(targetFieldLabel: String, text: String) = true
            override suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long) = true
            override suspend fun performGlobal(actionName: String) = true
            override suspend fun launchPackage(packageName: String) = true
            override suspend fun modifySetting(key: String, value: String) = true
            override suspend fun executeShell(command: String) = "OK"
        }

        val accessibility = GuardedAccessibilityExecutor(toolExecutor) { stubDriver }
        val runnerBridge = GuardedAgentRunnerBridge(toolExecutor, accessibility)

        val latch = CountDownLatch(1)
        val outcomeRef = AtomicReference<RunnerStepOutcome>()

        composeRule.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalReducedMotion provides true
            ) {
                MusaLiquidGlassTheme {
                    val pending by coordinator.pendingRequest.collectAsState()
                    Box(modifier = Modifier.fillMaxSize()) {
                        pending?.let { req ->
                            Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                                HumanInTheLoopApprovalSheet(
                                    request = req,
                                    onApprove = { coordinator.approveCurrent() },
                                    onReject = { coordinator.rejectCurrent() }
                                )
                            }
                        }
                    }
                }
            }
        }

        CoroutineScope(Dispatchers.Default).launch {
            val outcome = runnerBridge.executeStep(
                RunnerStepCommand.DeviceStep(
                    taskId = "ui-a11y-1",
                    action = DeviceControlAction.TapNode(
                        labelOrId = "إرسال",
                        foregroundPackage = "com.whatsapp"
                    )
                )
            )
            outcomeRef.set(outcome)
            latch.countDown()
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            coordinator.pendingRequest.value != null
        }

        // قبل الضغط على موافقة: صفر استدعاءات لـ Accessibility
        assertEquals(0, rawTapCalls.get())
        composeRule.onNodeWithTag("hitl-approval-sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hitl-approve-btn").performClick()

        assertTrue(latch.await(3, TimeUnit.SECONDS))
        assertTrue(outcomeRef.get().succeeded)
        assertEquals(1, rawTapCalls.get())
    }
}