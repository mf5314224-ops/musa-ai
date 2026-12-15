package com.musa.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.AgentToolInvocation
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedExecutionResult
import com.musa.ai.core.security.JvmAesGcmApprovalTokenCipher
import com.musa.ai.ui.benchmark.BenchmarkDashboardStore
import com.musa.ai.ui.benchmark.MusaBenchmarkRoute
import com.musa.ai.ui.components.HumanInTheLoopApprovalSheet
import com.musa.ai.ui.components.MusaHudSnapshot
import com.musa.ai.ui.components.MusaUnifiedHudHeader
import com.musa.ai.ui.theme.LocalReducedMotion
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class Batch6HudToBenchmarkAndApprovalRouteTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hudButtonOpensBenchmarkRouteReadsImportedJsonAndReturnsCleanly() {
        val store = BenchmarkDashboardStore()
        store.importFromJsonString(
            rawJson = """
                {
                  "schema": "musa.fair_benchmark.v2",
                  "generated_at": "2026-12-15T07:15:00Z",
                  "device": { "label": "Honor 600 Pro", "android_version": "15" },
                  "runs_per_task": 5,
                  "apps": [
                    { "package": "com.musa.ai", "display_name": "Musa AI", "installed": true, "cold_start": { "p50_ms": 290.0, "p95_ms": 310.0 } },
                    { "package": "com.mika.agent", "display_name": "MIKA", "installed": true, "cold_start": { "p50_ms": 540.0, "p95_ms": 600.0 } }
                  ],
                  "fair_comparison": {
                    "cold_start_p50_winner": { "package": "com.musa.ai", "p50_ms": 290.0, "compared_apps_count": 2 }
                  }
                }
            """.trimIndent(),
            sourceLabelAr = "تقرير جهاز حقيقي"
        )

        composeRule.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalReducedMotion provides true
            ) {
                MusaLiquidGlassTheme {
                    var onBenchmarkScreen by remember { mutableStateOf(false) }
                    if (onBenchmarkScreen) {
                        MusaBenchmarkRoute(
                            store = store,
                            onNavigateBack = { onBenchmarkScreen = false }
                        )
                    } else {
                        MusaUnifiedHudHeader(
                            snapshot = MusaHudSnapshot(lastLatencyMs = 14),
                            onOpenBenchmarkHud = { onBenchmarkScreen = true },
                            onOpenSecurityAudit = { onBenchmarkScreen = false }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("hud-benchmark-btn").performClick()
        composeRule.onNodeWithTag("musa-benchmark-route").assertIsDisplayed()
        composeRule.onNodeWithTag("benchmark-app-card-com.musa.ai").assertIsDisplayed()
        composeRule.onNodeWithTag("benchmark-app-card-com.mika.agent").assertIsDisplayed()

        composeRule.onNodeWithTag("benchmark-back-btn").performClick()
        composeRule.onNodeWithTag("musa-unified-hud-header").assertIsDisplayed()
    }

    @Test
    fun approvalSheetTapUnblocksGuardedToolExecutorAndConsumesOneTimeToken() {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val executor = GuardedAgentToolExecutor(coordinator)
        val latch = CountDownLatch(1)
        val outcomeRef = AtomicReference<GuardedExecutionResult>()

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
            val res = executor.execute(
                AgentToolInvocation(
                    taskId = "ui-hitl-1",
                    toolName = "send_message",
                    targetAppOrResource = "WhatsApp",
                    summaryAr = "إرسال رسالة تجريبية",
                    args = mapOf("app" to "WhatsApp")
                )
            ) { "SENT_OK" }
            outcomeRef.set(res)
            latch.countDown()
        }

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            coordinator.pendingRequest.value != null
        }
        composeRule.onNodeWithTag("hitl-approval-sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hitl-approve-btn").performClick()

        assertTrue("لم يكتمل التنفيذ بعد الضغط على موافقة", latch.await(3, TimeUnit.SECONDS))
        assertTrue(outcomeRef.get() is GuardedExecutionResult.Executed)
    }
}