package com.musa.ai

import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.AgentApprovalCoordinator
import com.musa.ai.agent.ApprovalOutcome
import com.musa.ai.core.security.ApprovalTokenCipher
import com.musa.ai.core.security.JvmAesGcmApprovalTokenCipher
import com.musa.ai.core.security.SecurityAndDiagnosticsAuditor
import com.musa.ai.ui.benchmark.BenchmarkReportUiParser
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

    @Test
    fun benchmarkDashboardParser_parsesThreeAppComparisonJsonAndPreservesNullMetricsHonestly() {
        val raw = """
            {
              "schema": "musa.fair_benchmark.v2",
              "generated_at": "2026-12-15T06:30:00Z",
              "device": { "label": "Honor 600 Pro", "android_version": "15" },
              "runs_per_task": 10,
              "apps": [
                {
                  "package": "com.musa.ai",
                  "display_name": "Musa AI",
                  "installed": true,
                  "apk_size_mb": 24.5,
                  "cold_start": { "p50_ms": 290.0, "p95_ms": 315.0 },
                  "ttfr": { "p50_ms": 40.0, "p95_ms": 48.0 },
                  "tool_execution": { "p50_ms": 12.0, "p95_ms": 25.0 },
                  "idle_pss_mb": 115.0,
                  "janky_frame_percent": 1.2
                },
                {
                  "package": "com.mika.agent",
                  "display_name": "MIKA",
                  "installed": true,
                  "apk_size_mb": 64.0,
                  "cold_start": { "p50_ms": 540.0, "p95_ms": 610.0 },
                  "ttfr": null,
                  "tool_execution": null,
                  "idle_pss_mb": 230.0,
                  "janky_frame_percent": 5.4
                },
                {
                  "package": "com.dsh.go",
                  "display_name": "DSH-GO",
                  "installed": true,
                  "apk_size_mb": 82.0,
                  "cold_start": { "p50_ms": 610.0, "p95_ms": 690.0 },
                  "ttfr": null,
                  "tool_execution": null,
                  "idle_pss_mb": 270.0,
                  "janky_frame_percent": 7.1
                }
              ],
              "fair_comparison": {
                "cold_start_p50_winner": { "package": "com.musa.ai", "p50_ms": 290.0, "compared_apps_count": 3 },
                "ttfr_p50_winner": null,
                "tool_exec_p50_winner": null
              }
            }
        """.trimIndent()

        val parsed = BenchmarkReportUiParser.parseV2Json(raw).getOrThrow()
        assertEquals("Honor 600 Pro", parsed.deviceLabel)
        assertEquals(3, parsed.apps.size)
        assertEquals("com.musa.ai", parsed.coldStartWinnerPkg)
        assertNull("عند عدم توفر قياس داخلي لتطبيقين يجب بقاء ttfrWinnerPkg = null", parsed.ttfrWinnerPkg)
        assertNull(parsed.apps[1].ttfrP50Ms)
    }
}