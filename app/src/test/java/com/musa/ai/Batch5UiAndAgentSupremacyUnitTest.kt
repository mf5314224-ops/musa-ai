package com.musa.ai

import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.ApprovalOutcome
import com.musa.ai.core.security.ApprovalTokenCipher
import com.musa.ai.core.security.JvmAesGcmApprovalTokenCipher
import com.musa.ai.core.security.SecurityAndDiagnosticsAuditor
import com.musa.ai.ui.theme.MusaLiquidDesignTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch5UiAndAgentSupremacyUnitTest {

    @Test
    fun liquidGlassTokens_guaranteeWcagAaContrastOnAllPanels() {
        val p = MusaLiquidDesignTokens.Palette
        val primaryOnBase = SecurityAndDiagnosticsAuditor.contrastRatio(p.textPrimaryArgb, p.panelBaseArgb)
        val secondaryOnBase = SecurityAndDiagnosticsAuditor.contrastRatio(p.textSecondaryArgb, p.panelBaseArgb)
        val primaryOnElevated = SecurityAndDiagnosticsAuditor.contrastRatio(p.textPrimaryArgb, p.elevatedPanelArgb)

        assertTrue("تباين النص الرئيسي يجب ألا يقل عن 4.5:1 (الفعلي: $primaryOnBase)", primaryOnBase >= 4.5)
        assertTrue("تباين النص الثانوي يجب ألا يقل عن 4.5:1 (الفعلي: $secondaryOnBase)", secondaryOnBase >= 4.5)
        assertTrue("تباين اللوح المرتفع يجب ألا يقل عن 4.5:1 (الفعلي: $primaryOnElevated)", primaryOnElevated >= 4.5)
    }

    @Test
    fun approvalCoordinator_classifiesRisksRedactsSecretsAndIssuesEncryptedOneTimeToken() {
        val cipher = JvmAesGcmApprovalTokenCipher()
        val coordinator = AgentApprovalCoordinator(cipher)

        assertEquals(ActionRiskTier.READ_ONLY, coordinator.classifyRisk("read_screen", emptyMap()))
        assertFalse(coordinator.requiresInteractiveApproval(ActionRiskTier.READ_ONLY))

        val whatsappTier = coordinator.classifyRisk("send_message", mapOf("app" to "WhatsApp", "body" to "مرحبا"))
        assertEquals(ActionRiskTier.EXTERNAL_COMM, whatsappTier)
        assertTrue(coordinator.requiresInteractiveApproval(whatsappTier))

        val deleteTier = coordinator.classifyRisk("file_ops", mapOf("action" to "delete", "path" to "/tmp/a"))
        assertEquals(ActionRiskTier.DESTRUCTIVE, deleteTier)

        val req = coordinator.requestApproval(
            toolName = "send_message",
            targetAppOrResource = "WhatsApp",
            summaryAr = "إرسال رسالة تجريبية",
            args = mapOf("token" to "AIzaSyVerySecretTestKey1234567890ABCD", "to" to "محمود")
        )
        assertFalse("يجب تنقيح الأسرار من معاينة بطاقة الموافقة", req.redactedArgsPreview.contains("AIzaSyVerySecret"))

        val approved = coordinator.approveCurrent() as ApprovalOutcome.Approved
        assertTrue(approved.encryptedToken.startsWith(ApprovalTokenCipher.PREFIX_ENC_V1))
        assertNull("يجب إغلاق الطلب المعلّق فور الموافقة", coordinator.pendingRequest.value)

        // اختبار مسار الرفض الصريح
        coordinator.requestApproval("file_ops", "Downloads", "حذف ملف", mapOf("action" to "delete"))
        val rejected = coordinator.rejectCurrent() as ApprovalOutcome.Rejected
        assertTrue(rejected.reasonAr.isNotBlank())
        assertEquals(2, coordinator.auditDecisions.value.size)
    }
}
