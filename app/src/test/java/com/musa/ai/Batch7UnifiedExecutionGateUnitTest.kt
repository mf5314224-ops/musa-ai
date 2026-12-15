package com.musa.ai

import com.musa.ai.accessibility.AccessibilityDriver
import com.musa.ai.accessibility.GuardedAccessibilityExecutor
import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.AgentToolInvocation
import com.musa.ai.agent.ApprovalOutcome
import com.musa.ai.agent.DeviceControlAction
import com.musa.ai.agent.GuardedAgentRunnerBridge
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedExecutionResult
import com.musa.ai.agent.RunnerStepCommand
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
import java.util.concurrent.atomic.AtomicInteger

private class FakeAccessibilityDriver(
    var connected: Boolean = true,
    var foregroundPkg: String = "com.android.settings"
) : AccessibilityDriver {
    val readCount = AtomicInteger(0)
    val mutatingCount = AtomicInteger(0)
    val executedLog = mutableListOf<String>()

    override fun isConnected(): Boolean = connected
    override fun currentForegroundPackage(): String = foregroundPkg

    override suspend fun readScreenHierarchy(includeInvisible: Boolean): String {
        readCount.incrementAndGet()
        executedLog.add("READ_SCREEN")
        return "<screen pkg=\"$foregroundPkg\"/>"
    }

    override suspend fun inspectNode(nodeIdOrText: String): String {
        readCount.incrementAndGet()
        executedLog.add("INSPECT:$nodeIdOrText")
        return "node:$nodeIdOrText"
    }

    override suspend fun tapNodeOrPoint(labelOrId: String, x: Int?, y: Int?): Boolean {
        mutatingCount.incrementAndGet()
        executedLog.add("TAP:$labelOrId")
        return true
    }

    override suspend fun longClickNode(labelOrId: String): Boolean {
        mutatingCount.incrementAndGet()
        executedLog.add("LONG_CLICK:$labelOrId")
        return true
    }

    override suspend fun typeTextIntoField(targetFieldLabel: String, text: String): Boolean {
        mutatingCount.incrementAndGet()
        executedLog.add("TYPE:$targetFieldLabel")
        return true
    }

    override suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long): Boolean {
        mutatingCount.incrementAndGet()
        executedLog.add("SWIPE")
        return true
    }

    override suspend fun performGlobal(actionName: String): Boolean {
        mutatingCount.incrementAndGet()
        executedLog.add("GLOBAL:$actionName")
        return true
    }

    override suspend fun launchPackage(packageName: String): Boolean {
        mutatingCount.incrementAndGet()
        executedLog.add("LAUNCH:$packageName")
        return true
    }

    override suspend fun modifySetting(key: String, value: String): Boolean {
        mutatingCount.incrementAndGet()
        executedLog.add("SETTING:$key=$value")
        return true
    }

    override suspend fun executeShell(command: String): String {
        mutatingCount.incrementAndGet()
        executedLog.add("SHELL:$command")
        return "SHELL_OK"
    }
}

class Batch7UnifiedExecutionGateUnitTest {

    @Test
    fun accessibilityReadOnlyActionsBypassApprovalWithZeroFriction() = runBlocking {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val logger = FairBenchmarkLogger(enabled = true, sink = { _, _ -> })
        val toolExecutor = GuardedAgentToolExecutor(coordinator, benchmarkLogger = logger)
        val driver = FakeAccessibilityDriver(foregroundPkg = "com.whatsapp")
        val accessibility = GuardedAccessibilityExecutor(toolExecutor) { driver }
        val runnerBridge = GuardedAgentRunnerBridge(toolExecutor, accessibility)

        val readRes = runnerBridge.executeStep(
            RunnerStepCommand.DeviceStep(
                taskId = "ro-1",
                action = DeviceControlAction.ReadScreen()
            )
        )
        val windowRes = runnerBridge.executeStep(
            RunnerStepCommand.DeviceStep(
                taskId = "ro-2",
                action = DeviceControlAction.GetActiveWindow()
            )
        )
        val inspectRes = runnerBridge.executeStep(
            RunnerStepCommand.DeviceStep(
                taskId = "ro-3",
                action = DeviceControlAction.InspectNode("search_box")
            )
        )

        assertTrue(readRes.succeeded)
        assertFalse(readRes.requiredApproval)
        assertEquals(ActionRiskTier.READ_ONLY, readRes.riskTier)

        assertTrue(windowRes.succeeded)
        assertFalse(windowRes.requiredApproval)
        assertEquals("com.whatsapp", windowRes.outputOrReason)

        assertTrue(inspectRes.succeeded)
        assertFalse(inspectRes.requiredApproval)

        assertNull("يجب ألا تفتح بطاقة الموافقة لقراءات READ_ONLY", coordinator.pendingRequest.value)
        assertEquals(2, driver.readCount.get())
        assertEquals(0, driver.mutatingCount.get())
    }

    @Test
    fun whatsappTapEscalatesToExternalCommRedactsSecretsAndBlocksUntilApproved() = runBlocking {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val toolExecutor = GuardedAgentToolExecutor(coordinator)
        val driver = FakeAccessibilityDriver(foregroundPkg = "com.whatsapp")
        val accessibility = GuardedAccessibilityExecutor(toolExecutor) { driver }

        val secretKey = "sk-proj-DummySecretKey1234567890abcd"
        val job = async {
            accessibility.typeText(
                taskId = "wa-sk-1",
                targetFieldLabel = "حقل الرسالة",
                text = "هذا المفتاح $secretKey لا ترسله لأحد"
            )
        }

        while (coordinator.pendingRequest.value == null) delay(5)
        val pending = coordinator.pendingRequest.value!!

        // 1) التصنيف يجب أن يبقى EXTERNAL_COMM رغم وجود مفتاح sk-
        assertEquals(ActionRiskTier.EXTERNAL_COMM, pending.riskTier)

        // 2) المعاينة يجب ألا تحتوي على المفتاح أو بادئته
        assertFalse(
            "ممنوع تسريب مفتاح sk- في معاينة بطاقة الموافقة",
            pending.redactedArgsPreview.contains("sk-")
        )
        assertFalse(
            "ممنوع تسريب قيمة المفتاح في المعاينة",
            pending.redactedArgsPreview.contains("DummySecretKey")
        )

        // 3) لا توجد أي كتابة قبل موافقة المستخدم
        assertEquals(0, driver.mutatingCount.get())

        // 4) التنفيذ بعد approveCurrent يُرجع TYPE_OK
        val approval = coordinator.approveCurrent() as ApprovalOutcome.Approved
        val res = job.await() as GuardedExecutionResult.Executed
        assertEquals(ActionRiskTier.EXTERNAL_COMM, res.riskTier)
        assertTrue(res.requiredApproval)
        assertEquals("TYPE_OK", res.output)
        assertEquals(1, driver.mutatingCount.get())

        // 5) منع إعادة استخدام الرمز أحادي الاستخدام
        assertFalse(
            coordinator.consumeOneTimeToken(
                encryptedToken = approval.encryptedToken,
                expectedRequestId = approval.requestId,
                expectedToolName = "accessibility_type_text"
            )
        )
    }
    @Test
    fun destructiveDeviceActionsAreBlockedOnRejectAndHaltAgentRunnerLoop() = runBlocking {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val toolExecutor = GuardedAgentToolExecutor(coordinator, approvalTimeoutMs = 150L)
        val driver = FakeAccessibilityDriver(foregroundPkg = "com.android.settings")
        val accessibility = GuardedAccessibilityExecutor(toolExecutor) { driver }
        val runnerBridge = GuardedAgentRunnerBridge(toolExecutor, accessibility)

        // 1) نقر زر إلغاء التثبيت -> DESTRUCTIVE -> رفض -> إيقاف الحلقة فورًا
        val tapUninstallJob = async {
            runnerBridge.executeStep(
                RunnerStepCommand.DeviceStep(
                    taskId = "runner-1",
                    action = DeviceControlAction.TapNode(
                        labelOrId = "إلغاء التثبيت",
                        foregroundPackage = "com.android.settings"
                    )
                )
            )
        }

        while (coordinator.pendingRequest.value == null) delay(5)
        assertEquals(ActionRiskTier.DESTRUCTIVE, coordinator.pendingRequest.value!!.riskTier)
        assertEquals(0, driver.mutatingCount.get())

        coordinator.rejectCurrent("المستخدم رفض إلغاء التثبيت")
        val uninstallOutcome = tapUninstallJob.await()
        assertFalse(uninstallOutcome.succeeded)
        assertTrue("يجب إيقاف حلقة AgentRunner فور الرفض", uninstallOutcome.shouldHaltLoop)
        assertEquals(ActionRiskTier.DESTRUCTIVE, uninstallOutcome.riskTier)
        assertEquals(0, driver.mutatingCount.get())

        // 2) أمر Shell خطير بدون رد بشري -> انتهاء المهلة -> رفض تلقائي بدون تنفيذ
        val shellOutcome = runnerBridge.executeStep(
            RunnerStepCommand.DeviceStep(
                taskId = "runner-2",
                action = DeviceControlAction.ExecuteDeviceShell("rm -rf /sdcard/Downloads")
            )
        )
        assertFalse(shellOutcome.succeeded)
        assertTrue(shellOutcome.shouldHaltLoop)
        assertEquals(ActionRiskTier.DESTRUCTIVE, shellOutcome.riskTier)
        assertNull(coordinator.pendingRequest.value)
        assertEquals(0, driver.mutatingCount.get())
    }

    @Test
    fun mutatingPhoneControlAndRunnerToolsBothShareSingleApprovalGate() = runBlocking {
        val coordinator = AgentApprovalCoordinator(JvmAesGcmApprovalTokenCipher())
        val toolExecutor = GuardedAgentToolExecutor(coordinator)
        val driver = FakeAccessibilityDriver(foregroundPkg = "com.musa.ai")
        val accessibility = GuardedAccessibilityExecutor(toolExecutor) { driver }
        val runnerBridge = GuardedAgentRunnerBridge(toolExecutor, accessibility)

        // خطوة 1: فتح تطبيق (MUTATING) عبر DeviceStep
        val launchJob = async {
            runnerBridge.executeStep(
                RunnerStepCommand.DeviceStep(
                    taskId = "mix-1",
                    action = DeviceControlAction.LaunchApp("com.android.calculator2", "الحاسبة")
                )
            )
        }
        while (coordinator.pendingRequest.value == null) delay(5)
        assertEquals(ActionRiskTier.MUTATING, coordinator.pendingRequest.value!!.riskTier)
        coordinator.approveCurrent()
        val launchOutcome = launchJob.await()
        assertTrue(launchOutcome.succeeded)
        assertEquals("LAUNCH_OK", launchOutcome.outputOrReason)

        // خطوة 2: استدعاء أداة تعديل عبر ToolStep داخل نفس AgentRunner
        val toolCount = AtomicInteger(0)
        val toolJob = async {
            runnerBridge.executeStep(
                RunnerStepCommand.ToolStep(
                    invocation = AgentToolInvocation(
                        taskId = "mix-2",
                        toolName = "save_note",
                        targetAppOrResource = "الملاحظات",
                        summaryAr = "حفظ ملاحظة جديدة",
                        args = mapOf("title" to "خطة اليوم")
                    ),
                    rawInvoker = {
                        toolCount.incrementAndGet()
                        "SAVED"
                    }
                )
            )
        }
        while (coordinator.pendingRequest.value == null) delay(5)
        assertEquals(ActionRiskTier.MUTATING, coordinator.pendingRequest.value!!.riskTier)
        assertEquals(0, toolCount.get())
        coordinator.approveCurrent()
        val toolOutcome = toolJob.await()
        assertTrue(toolOutcome.succeeded)
        assertEquals(1, toolCount.get())
        assertEquals(1, driver.mutatingCount.get())
    }
}