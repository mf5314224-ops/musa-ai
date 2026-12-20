package com.musa.ai

import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.AgentToolInvocation
import com.musa.ai.agent.ApprovalOutcome
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedExecutionResult
import com.musa.ai.core.security.JvmAesGcmApprovalTokenCipher
import com.musa.ai.core.telemetry.FairBenchmarkLogger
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

}