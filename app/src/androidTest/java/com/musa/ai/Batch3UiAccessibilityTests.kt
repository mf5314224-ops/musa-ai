package com.musa.ai

// Gemini Batch3 block 85, adapted to the real/part-A symbols
// (2026-12-15): no core.util.ResponseContract.formatAgentOutcome and
// no MusaLiquidGlassTheme — the contract markdown is written in the
// exact shape ResponseContractParser parses, and the real theme is
// MusaTheme (already RTL; Batch2 precedent). The part-A card merges
// the summary semantics, so it is asserted by its TalkBack
// contentDescription, not by a separate text node.

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.ui.components.ResponseContractParser
import com.musa.ai.ui.components.StructuredResponseContractCard
import com.musa.ai.ui.theme.MusaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Batch3UiAccessibilityTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun batch3_structuredContractCardEnforces48dpTalkBackAndEvidenceToggle() {
        val raw = """
            **الخلاصة:** تم تنفيذ الأدوات الخمس بنجاح.

            - تم: قراءة الشاشة
            - تم: فتح الإعدادات

            **الدليل:** open_app:OK(a1b2->c3d4)

            **الخطوة التالية:** راجع سجل التدقيق
        """.trimIndent()
        val parsed = ResponseContractParser.parseOrNull(raw)!!
        var copiedEvidence = ""
        var nextStepClicked = false

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MusaTheme {
                    StructuredResponseContractCard(
                        contract = parsed,
                        onCopyEvidence = { copiedEvidence = it },
                        onExecuteNextStep = { nextStepClicked = true }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("response-contract-card").assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription("الخلاصة: تم تنفيذ الأدوات الخمس بنجاح.")
            .assertIsDisplayed()

        // الدليل مطوي افتراضيًا ثم يفتح بلمسة >= 48dp
        composeRule.onNodeWithTag("contract-evidence-body").assertDoesNotExist()
        val toggle = composeRule.onNodeWithTag("contract-evidence-toggle")
        toggle.assertHeightIsAtLeast(48.dp)
        toggle.performClick()
        composeRule.onNodeWithTag("contract-evidence-body").assertIsDisplayed()

        // زر نسخ الدليل له وصف TalkBack عربي ومساحة لمس >= 48dp
        val copyBtn = composeRule.onNodeWithContentDescription("نسخ الدليل الموضوعي")
        copyBtn.assertHeightIsAtLeast(48.dp)
        copyBtn.performClick()
        assertEquals("open_app:OK(a1b2->c3d4)", copiedEvidence)

        val nextStepNode = composeRule.onNodeWithTag("contract-next-step")
        nextStepNode.assertHeightIsAtLeast(48.dp)
        nextStepNode.performClick()
        assertTrue(nextStepClicked)
    }
}
