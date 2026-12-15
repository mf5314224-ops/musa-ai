package com.musa.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.ui.benchmark.BenchmarkAppRow
import com.musa.ai.ui.benchmark.BenchmarkDashboardState
import com.musa.ai.ui.benchmark.MusaBenchmarkComparisonDashboard
import com.musa.ai.ui.components.HumanInTheLoopApprovalSheet
import com.musa.ai.ui.components.MusaFloatingCommandDock
import com.musa.ai.ui.components.MusaHudSnapshot
import com.musa.ai.ui.components.MusaOrbState
import com.musa.ai.ui.components.MusaUnifiedHudHeader
import com.musa.ai.ui.theme.LocalReducedMotion
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Batch5LiquidUiAndApprovalAndroidTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun liquidHudDockAndApprovalSheet_enforceRtl48dpTouchTargetsAndCallbacks() {
        var benchOpened = false
        var killTriggered = false
        var approved = false

        val sampleReq = PendingApprovalRequest(
            requestId = "req-1",
            toolName = "send_message",
            targetAppOrResource = "WhatsApp",
            summaryAr = "إرسال رسالة تأكيد",
            redactedArgsPreview = "to: محمود",
            riskTier = ActionRiskTier.EXTERNAL_COMM,
            createdAtMs = 1L
        )

        composeRule.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalReducedMotion provides true
            ) {
                MusaLiquidGlassTheme {
                    Column(modifier = Modifier.fillMaxSize()) {
                        MusaUnifiedHudHeader(
                            snapshot = MusaHudSnapshot(
                                orbState = MusaOrbState.EXECUTING,
                                lastLatencyMs = 18,
                                isAgentRunning = true,
                                pendingApprovalsCount = 1
                            ),
                            onOpenBenchmarkHud = { benchOpened = true },
                            onOpenSecurityAudit = {}
                        )
                        HumanInTheLoopApprovalSheet(
                            request = sampleReq,
                            onApprove = { approved = true },
                            onReject = {}
                        )
                        MusaFloatingCommandDock(
                            isListening = false,
                            isAgentRunning = true,
                            onToggleVoice = {},
                            onToggleAgentMode = {},
                            onEmergencyStop = { killTriggered = true }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("musa-unified-hud-header").assertIsDisplayed()
        composeRule.onNodeWithTag("hud-benchmark-btn").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(benchOpened)

        composeRule.onNodeWithTag("hitl-approval-sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hitl-approve-btn").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(approved)

        composeRule.onNodeWithTag("musa-floating-command-dock").assertIsDisplayed()
        composeRule.onNodeWithTag("dock-kill-switch-btn").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(killTriggered)
    }

    @Test
    fun benchmarkDashboard_rendersThreeAppsWithClearanceAndActionButtons() {
        var selfBenchClicked = false
        val state = BenchmarkDashboardState(
            deviceLabel = "Honor 600 Pro",
            androidVersion = "15",
            generatedAt = "2026-12-15T06:30:00Z",
            runsPerTask = 10,
            apps = listOf(
                BenchmarkAppRow("com.musa.ai", "Musa AI", true, 290.0, 315.0, 40.0, 12.0, 115.0, 1.2, 24.5),
                BenchmarkAppRow("com.mika.agent", "MIKA", true, 540.0, 610.0, null, null, 230.0, 5.4, 64.0),
                BenchmarkAppRow("com.dsh.go", "DSH-GO", true, 610.0, 690.0, null, null, 270.0, 7.1, 82.0)
            ),
            coldStartWinnerPkg = "com.musa.ai",
            ttfrWinnerPkg = null,
            toolWinnerPkg = null
        )

        composeRule.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalReducedMotion provides true
            ) {
                MusaLiquidGlassTheme {
                    MusaBenchmarkComparisonDashboard(
                        state = state,
                        onRunLocalSelfBenchmark = { selfBenchClicked = true },
                        onExportReport = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("musa-benchmark-dashboard").assertIsDisplayed()
        composeRule.onNodeWithTag("benchmark-app-card-com.musa.ai").assertIsDisplayed()
        composeRule.onNodeWithTag("benchmark-run-self-btn").assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(selfBenchClicked)
    }
}