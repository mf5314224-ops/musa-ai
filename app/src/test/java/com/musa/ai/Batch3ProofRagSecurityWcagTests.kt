package com.musa.ai

// Gemini Batch3 block 84, adapted to the real/part-A symbols
// (2026-12-15): no ArabicTextUtils / KnowledgeDocEntity /
// ConversationEntity / OfflineCommandEntity / UserSettingsSnapshot /
// AccentTheme / ApprovalTokenCipher-import-from-elsewhere exists.
// Real shapes used: agent.ToolResult.Success(verified, beforeHash,
// afterHash, evidence, durationMs), data.files.RagDoc/RagConversation,
// core.security.AuditSettingsSnapshot + stored-token list,
// SecurityAndDiagnosticsAuditor.auditThemeContrast(accentArgb).
// Robolectric runner (SystemClock in the proof runner + BuildConfig
// defaults in the auditor; Batch1/Batch2 precedent) and runBlocking
// (kotlinx-coroutines-test is not a test dependency).

import com.musa.ai.agent.AgentFiveToolsProofRunner
import com.musa.ai.agent.ToolCallRequest
import com.musa.ai.agent.ToolExecutorPort
import com.musa.ai.agent.ToolResult
import com.musa.ai.core.security.AuditSettingsSnapshot
import com.musa.ai.core.security.AuditSeverity
import com.musa.ai.core.security.SecurityAuditCheck
import com.musa.ai.core.security.SecurityAuditReport
import com.musa.ai.core.security.SecurityAndDiagnosticsAuditor
import com.musa.ai.data.files.ArabicRagSearchEngine
import com.musa.ai.data.files.RagConversation
import com.musa.ai.data.files.RagDoc
import com.musa.ai.data.files.searchKnowledgeBase
import com.musa.ai.ui.components.ResponseContractParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class Batch3ProofRagSecurityWcagTests {

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test
    fun batch3_fiveToolsE2eProofPassesWithRealHashTransitionsAndRejectsFakeSuccess() = runBlocking {
        var screenState = "home_screen_v1"
        val statefulExecutor = ToolExecutorPort { req: ToolCallRequest ->
            val before = sha256Hex(screenState).take(10)
            when (req.toolName) {
                "read_screen" -> ToolResult.Success(
                    verified = true, beforeHash = before, afterHash = before,
                    evidence = "nodes=12", durationMs = 12L
                )
                "open_app" -> {
                    screenState = "settings_opened_${req.args["query"]}"
                    ToolResult.Success(
                        verified = true, beforeHash = before,
                        afterHash = sha256Hex(screenState).take(10),
                        evidence = "pkg=com.android.settings", durationMs = 35L
                    )
                }
                "tap_element" -> {
                    screenState = "search_focused_${req.args["text"]}"
                    ToolResult.Success(
                        verified = true, beforeHash = before,
                        afterHash = sha256Hex(screenState).take(10),
                        evidence = "method=ACTION_CLICK", durationMs = 18L
                    )
                }
                "input_text" -> {
                    screenState = "typed_${req.args["text"]}"
                    ToolResult.Success(
                        verified = true, beforeHash = before,
                        afterHash = sha256Hex(screenState).take(10),
                        evidence = "chars=4", durationMs = 22L
                    )
                }
                "navigate_system" -> {
                    screenState = "returned_home_v2"
                    ToolResult.Success(
                        verified = true, beforeHash = before,
                        afterHash = sha256Hex(screenState).take(10),
                        evidence = "action=BACK", durationMs = 14L
                    )
                }
                else -> ToolResult.Failure("UNKNOWN", "أداة غير معروفة", 0L)
            }
        }

        val report = AgentFiveToolsProofRunner(statefulExecutor).runFullProofSuite()
        assertTrue("يجب نجاح جميع الأدوات الخمس مع تغيّر بصمة الشاشة", report.allPassed)
        assertEquals(5, report.passedCount)
        assertEquals(5, report.totalCount)

        // عقد الإجابة المنظّم الناتج عن التقرير يُحلَّل بلا فقد
        val parsed = ResponseContractParser.parseOrNull(report.toContractMarkdown())
        assertNotNull(parsed)
        assertEquals(5, parsed!!.completedItems.size)
        assertTrue(parsed.notCompletedItems.isEmpty())
        assertTrue(parsed.evidence.contains("open_app:OK"))

        // رفض النجاح المزيف عند ثبات البصمة في الأدوات المغيّرة للحالة
        val fakeReport = AgentFiveToolsProofRunner { _ ->
            ToolResult.Success(
                verified = true, beforeHash = "same_hash", afterHash = "same_hash",
                evidence = "no_change", durationMs = 5L
            )
        }.runFullProofSuite()
        assertFalse("يجب رفض النجاح المزيف عند ثبات البصمة", fakeReport.allPassed)
        assertEquals("فقط read_screen يُسمح له بثبات البصمة", 1, fakeReport.passedCount)

        // نص عادي ليس عقدًا، وعقد JSON يُحلَّل أيضًا
        assertNull(ResponseContractParser.parseOrNull("رد عادي بلا عقد"))
        val jsonParsed = ResponseContractParser.parseOrNull(
            """{"summary":"تم","completed":["أ"],"notCompleted":[],"evidence":"e1","nextStep":"التالي"}"""
        )
        assertNotNull(jsonParsed)
        assertEquals("تم", jsonParsed!!.summary)
        assertEquals(listOf("أ"), jsonParsed.completedItems)
    }

    @Test
    fun batch3_arabicNormalizedRagRankingFindsDiacriticsAndHamzaVariants() = runBlocking {
        val docs = listOf(
            RagDoc(
                id = "d1",
                name = "دليل إعدادات البطارية في أونر",
                text = "لضمان استقرار الوكيل في الخلفية افتح إعدادات البطارية وأوقف الإدارة التلقائية."
            ),
            RagDoc(
                id = "d2",
                name = "ملاحظات عامة",
                text = "قائمة تسوق وملاحظات يومية عادية."
            )
        )

        // استعلام بلا همزات وبالتاء المربوطة مكتوبة هاءً
        val hits = ArabicRagSearchEngine.searchKnowledgeDocs("اعدادات البطاريه في الخلفيه", docs)
        assertEquals(1, hits.size)
        assertEquals("d1", hits.first().docId)
        assertTrue(hits.first().snippet.contains("البطارية"))

        val formatted = ArabicRagSearchEngine.formatRagContext(hits)
        assertNotNull(formatted)
        assertTrue(formatted!!.contains("دليل إعدادات البطارية"))

        // الغلاف الصغير (block 79) يعيد السياق نفسه، وnull عند غياب النتائج
        val wrapped = searchKnowledgeBase("اعدادات البطاريه", docs)
        assertNotNull(wrapped)
        assertTrue(wrapped!!.contains("البطارية"))
        assertNull(searchKnowledgeBase("موضوع غير موجود إطلاقا", docs))
        assertNull(searchKnowledgeBase("اعدادات", emptyList()))

        val convs = listOf(
            RagConversation(
                id = "c1", title = "مراجعة الشاشة الرئيسية",
                preview = "إعدادات الوصول", updatedAt = 100L
            ),
            RagConversation(
                id = "c2", title = "محادثة أخرى",
                preview = "نص عام", updatedAt = 200L
            )
        )
        val ranked = ArabicRagSearchEngine.rankConversations("الشاشه اعدادات", convs)
        assertEquals(1, ranked.size)
        assertEquals("c1", ranked.first().conversation.id)
    }

    @Test
    fun batch3_securityAuditorDetectsPlaintextLeaksAndValidatesWcagAA() {
        // تباين WCAG: أبيض/أسود = 21:1، والتمييز الافتراضي يمر،
        // وتمييز بلون الخلفية نفسه يفشل (لا نجاح مزيف)
        assertEquals(
            21.0,
            SecurityAndDiagnosticsAuditor.contrastRatio(0xFFFFFFFFL, 0xFF000000L),
            0.1
        )
        assertEquals(
            AuditSeverity.PASS,
            SecurityAndDiagnosticsAuditor.auditThemeContrast(0xFF00B8FFL).severity
        )
        assertEquals(
            AuditSeverity.FAIL,
            SecurityAndDiagnosticsAuditor.auditThemeContrast(0xFF050B14L).severity
        )

        val cleanSettings = AuditSettingsSnapshot(
            fastApiBaseUrl = "https://host.example.com",
            relayWebhookUrl = "",
            appBlocklist = setOf("com.instapay.app"),
            confirmationLevelName = "STRICT",
            accentArgb = 0xFF00B8FFL,
            configuredTlsPinField = "SPKI_SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            minTouchTargetDp = 48
        )
        val cleanReport = SecurityAndDiagnosticsAuditor.runAudit(
            settings = cleanSettings,
            storedApprovalTokens = listOf("ENC_V1:opaqueCiphertext"),
            recentLogSamples = listOf("[12:00:00] تم التنفيذ بنجاح"),
            isAccessibilityEnabled = true,
            isCaptureSessionActive = false,
            strictTlsBuild = true,
            debuggableBuild = false
        )
        assertTrue("يجب ألا يحتوي الإعداد النظيف على أي FAIL", cleanReport.isReleaseClean)
        assertEquals(0, cleanReport.failCount)
        assertEquals(0, cleanReport.warnCount)

        // كشف النص الصريح + رابط HTTP + سر في السجل
        val leakyKey = "AIzaSy" + "Leaky".repeat(5) + "123"
        val badReport = SecurityAndDiagnosticsAuditor.runAudit(
            settings = cleanSettings.copy(fastApiBaseUrl = "http://insecure.example.com"),
            storedApprovalTokens = listOf("plaintext-secret-token"),
            recentLogSamples = listOf("key=$leakyKey"),
            isAccessibilityEnabled = false,
            isCaptureSessionActive = false,
            strictTlsBuild = true,
            debuggableBuild = false
        )
        assertFalse(badReport.isReleaseClean)
        assertTrue(badReport.failCount >= 3)
        assertFalse(
            "التقرير المصدّر يجب ألا يحمل السر",
            badReport.toRedactedText().contains(leakyKey)
        )

        // التنقيح نفسه: سر داخل تفاصيل فحص يُحجب في النص المصدّر
        val redacted = SecurityAuditReport(
            checks = listOf(
                SecurityAuditCheck("SEC-X", "فحص", AuditSeverity.FAIL, "key=$leakyKey")
            ),
            passedCount = 0, warnCount = 0, failCount = 1
        ).toRedactedText()
        assertFalse(redacted.contains(leakyKey))
        assertTrue(redacted.contains("[REDACTED]"))
    }
}
