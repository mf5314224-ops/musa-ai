package com.musa.ai

import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.AgentToolInvocation
import com.musa.ai.agent.ApprovalOutcome
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedExecutionResult
import com.musa.ai.core.security.JvmAesGcmApprovalTokenCipher
import com.musa.ai.core.telemetry.FairBenchmarkLogger
import com.musa.ai.ui.benchmark.BenchmarkDashboardStore
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class Batch6WiringAndSecurityGateUnitTest {

    @Test
    fun guardedExecutor_bypassesApprovalForReadOnlyAndLogsToolLatency() = runBlocking {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val logger = FairBenchmarkLogger(enabled = true, sink = { _, _ -> })
        val executor = GuardedAgentToolExecutor(coordinator, benchmarkLogger = logger)
        val invokeCount = AtomicInteger(0)

        val result = executor.execute(
            AgentToolInvocation(
                taskId = "t-read",
                toolName = "read_screen",
                targetAppOrResource = "الشاشة الحالية",
                summaryAr = "قراءة عناصر الشاشة"
            )
        ) {
            invokeCount.incrementAndGet()
            "SCREEN_OK"
        }

        assertTrue(result is GuardedExecutionResult.Executed)
        val executed = result as GuardedExecutionResult.Executed
        assertEquals(ActionRiskTier.READ_ONLY, executed.riskTier)
        assertFalse(executed.requiredApproval)
        assertEquals(1, invokeCount.get())
        assertEquals(1, logger.snapshotAsAppMetrics().toolExecutionSamplesMs.size)
    }

    @Test
    fun guardedExecutor_blocksMutatingExternalAndDestructiveUntilApprovedAndConsumesTokenOnce() = runBlocking {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val executor = GuardedAgentToolExecutor(coordinator)

        val guardedCases = listOf(
            Triple("tap_element", mapOf("label" to "حفظ الإعدادات"), ActionRiskTier.MUTATING),
            Triple("send_message", mapOf("app" to "WhatsApp", "body" to "تم"), ActionRiskTier.EXTERNAL_COMM),
            Triple("file_ops", mapOf("action" to "delete", "path" to "/tmp/x"), ActionRiskTier.DESTRUCTIVE)
        )

        for ((tool, args, expectedTier) in guardedCases) {
            val invokeCount = AtomicInteger(0)
            val deferredExec = async {
                executor.execute(
                    AgentToolInvocation(
                        taskId = "task-$tool",
                        toolName = tool,
                        targetAppOrResource = "target",
                        summaryAr = "تنفيذ $tool",
                        args = args
                    )
                ) {
                    invokeCount.incrementAndGet()
                    "DONE_$tool"
                }
            }

            // انتظر ظهور الطلب المعلّق وتأكد أن الأداة لم تُنفَّذ قبل الموافقة
            var waited = 0
            while (coordinator.pendingRequest.value == null && waited < 50) {
                delay(10)
                waited++
            }
            val pending = coordinator.pendingRequest.value
            assertNotNull("يجب تعليق $tool بانتظار الموافقة", pending)
            assertEquals(expectedTier, pending!!.riskTier)
            assertEquals("ممنوع تنفيذ $tool قبل الضغط على موافقة", 0, invokeCount.get())

            val approval = coordinator.approveCurrent() as ApprovalOutcome.Approved
            val execResult = deferredExec.await() as GuardedExecutionResult.Executed

            assertTrue(execResult.requiredApproval)
            assertEquals(expectedTier, execResult.riskTier)
            assertEquals(1, invokeCount.get())

            // محاولة إعادة استخدام نفس الرمز المشفّر (Replay) يجب أن تفشل فورًا
            assertFalse(
                "ممنوع قبول رمز الموافقة المشفّر مرة ثانية",
                coordinator.consumeOneTimeToken(approval.encryptedToken, approval.requestId, tool)
            )
        }
    }

    @Test
    fun guardedExecutor_neverInvokesToolOnRejectOrTimeout() = runBlocking {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val executor = GuardedAgentToolExecutor(coordinator, approvalTimeoutMs = 120L)
        val invokeCount = AtomicInteger(0)

        // 1) مسار الرفض الصريح
        val rejectedJob = async {
            executor.execute(
                AgentToolInvocation(
                    taskId = "t-reject",
                    toolName = "send_message",
                    targetAppOrResource = "Telegram",
                    summaryAr = "إرسال رسالة",
                    args = mapOf("app" to "telegram")
                )
            ) {
                invokeCount.incrementAndGet()
                "SHOULD_NOT_RUN"
            }
        }
        while (coordinator.pendingRequest.value == null) delay(5)
        coordinator.rejectCurrent("رفض صريح")
        val rejRes = rejectedJob.await()
        assertTrue(rejRes is GuardedExecutionResult.Denied)
        assertEquals(0, invokeCount.get())

        // 2) مسار انتهاء المهلة بدون رد بشري
        val timeoutRes = executor.execute(
            AgentToolInvocation(
                taskId = "t-timeout",
                toolName = "file_ops",
                targetAppOrResource = "Downloads",
                summaryAr = "حذف ملف",
                args = mapOf("action" to "delete")
            )
        ) {
            invokeCount.incrementAndGet()
            "SHOULD_NOT_RUN"
        }
        assertTrue(timeoutRes is GuardedExecutionResult.Denied)
        assertNull("يجب إغلاق البطاقة بعد انتهاء المهلة", coordinator.pendingRequest.value)
        assertEquals(0, invokeCount.get())
    }

    @Test
    fun benchmarkStore_loadsLatestFromDirImportsStreamRunsSelfCheckAndExportsJson() {
        val tempDir = Files.createTempDirectory("musa_bench_store_test").toFile()
        try {
            val validReportJson = """
                {
                  "schema": "musa.fair_benchmark.v2",
                  "generated_at": "2026-12-15T07:00:00Z",
                  "device": { "label": "Honor 600 Pro", "android_version": "15" },
                  "runs_per_task": 10,
                  "apps": [
                    { "package": "com.musa.ai", "display_name": "Musa AI", "installed": true, "cold_start": { "p50_ms": 285.0, "p95_ms": 310.0 }, "ttfr": { "p50_ms": 39.0, "p95_ms": 46.0 }, "tool_execution": { "p50_ms": 11.0, "p95_ms": 21.0 }, "idle_pss_mb": 114.0, "janky_frame_percent": 1.1, "apk_size_mb": 24.4 },
                    { "package": "com.mika.agent", "display_name": "MIKA", "installed": true, "cold_start": { "p50_ms": 530.0, "p95_ms": 605.0 }, "ttfr": null, "tool_execution": null, "idle_pss_mb": 228.0, "janky_frame_percent": 5.2, "apk_size_mb": 64.0 },
                    { "package": "com.dsh.go", "display_name": "DSH-GO", "installed": true, "cold_start": { "p50_ms": 595.0, "p95_ms": 670.0 }, "ttfr": null, "tool_execution": null, "idle_pss_mb": 265.0, "janky_frame_percent": 6.9, "apk_size_mb": 81.0 }
                  ],
                  "fair_comparison": {
                    "cold_start_p50_winner": { "package": "com.musa.ai", "p50_ms": 285.0, "compared_apps_count": 3 },
                    "ttfr_p50_winner": null,
                    "tool_exec_p50_winner": null
                  }
                }
            """.trimIndent()

            tempDir.resolve("fair_benchmark_20261215_070000.json").writeText(validReportJson, Charsets.UTF_8)

            val store = BenchmarkDashboardStore(defaultReportsDir = tempDir)
            assertTrue(store.loadLatestFromDefaultDirectory())
            assertEquals(3, store.uiState.value.dashboardState?.apps?.size)
            assertEquals("com.musa.ai", store.uiState.value.dashboardState?.coldStartWinnerPkg)

            // رفض JSON تالف أو بمخطط خاطئ دون كراش
            val badStream = ByteArrayInputStream("""{"schema":"wrong.v0"}""".toByteArray(Charsets.UTF_8))
            assertFalse(store.importFromInputStream(badStream, "تالف.json"))
            assertNotNull(store.uiState.value.errorMessageAr)

            // فحص ذاتي محلي يولّد تقريرًا صادقًا لموسى AI فقط بدون فبركة منافسين
            val generated = store.runLocalSelfBenchmark(deviceLabel = "Honor 600 Pro", androidVersion = "15", iterations = 3)
            assertTrue(generated.contains("musa.fair_benchmark.v2"))
            assertEquals(1, store.uiState.value.dashboardState?.apps?.size)

            // التصدير إلى OutputStream
            val out = ByteArrayOutputStream()
            assertTrue(store.exportCurrentJson(out))
            assertTrue(out.toString(Charsets.UTF_8.name()).contains("com.musa.ai"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}