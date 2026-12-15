package com.musa.ai.ui

import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.theme.MusaSimpleTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleArabicUiUnitTest {

    private val forbiddenTerms = listOf(
        "droidpath",
        "litert",
        "hitl",
        "benchmark",
        "p50",
        "p90",
        "ttft",
        "token",
        "accessibility",
        "shizuku",
        "api",
        "llm",
        "pip",
        "mika",
        "dsh-go",
        "dsh",
        "قارن",
        "مقارنة",
        "منافس"
    )

    @Test
    fun typographyUsesCompactComfortableFontSizes() {
        assertTrue(MusaSimpleTypography.headlineSmall.fontSize.value <= 18f)
        assertTrue(MusaSimpleTypography.titleMedium.fontSize.value <= 16f)
        assertTrue(MusaSimpleTypography.bodyLarge.fontSize.value <= 14.5f)
        assertTrue(MusaSimpleTypography.bodyMedium.fontSize.value <= 14f)
        assertTrue(MusaSimpleTypography.bodySmall.fontSize.value <= 12.5f)
        assertTrue(MusaSimpleTypography.labelSmall.fontSize.value <= 11.5f)
    }

    @Test
    fun allStaticUiCopyContainsZeroTechnicalJargonAndZeroCompetitorReferences() {
        val allStrings = SimpleArabicCopy.allStaticStrings()
        assertTrue(allStrings.isNotEmpty())

        for (text in allStrings) {
            val normalized = text.lowercase()
            for (banned in forbiddenTerms) {
                assertFalse(
                    "النص الظاهر \"$text\" يحتوي على مصطلح ممنوع: $banned",
                    normalized.contains(banned)
                )
            }
        }
    }

    @Test
    fun friendlyTargetAndSummaryHideRawPackageAndToolNames() {
        assertEquals("واتساب", SimpleArabicCopy.friendlyTargetName("com.whatsapp"))
        assertEquals("إعدادات الجهاز", SimpleArabicCopy.friendlyTargetName("com.android.settings"))
        assertEquals("تطبيق على جهازك", SimpleArabicCopy.friendlyTargetName("com.example.unknownapp"))

        val cleaned = SimpleArabicCopy.cleanUserSummary("تنفيذ accessibility_type_text داخل com.whatsapp")
        assertFalse(cleaned.contains("accessibility_type_text"))
        assertFalse(cleaned.contains("com.whatsapp"))
        assertTrue(cleaned.contains("التطبيق"))
    }

    @Test
    fun everyRiskTierMapsToPlainArabic() {
        ActionRiskTier.entries.forEach { tier ->
            val label = SimpleArabicCopy.riskBadgeLabel(tier)
            assertTrue(label.isNotBlank())
            assertFalse(label.any { it in 'a'..'z' || it in 'A'..'Z' })
        }
    }
}
