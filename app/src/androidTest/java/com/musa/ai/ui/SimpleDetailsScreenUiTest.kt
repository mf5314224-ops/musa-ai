package com.musa.ai.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.ui.details.SimpleDetailsScreen
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SimpleDetailsScreenUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun displaysTitleSingleLineAndTriggersBackCallback() {
        var backClicked = false
        val line = "كل شيء يعمل بشكل طبيعي وآمن."

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                SimpleDetailsScreen(
                    detailText = line,
                    onBack = { backClicked = true }
                )
            }
        }

        composeRule.onNodeWithTag("simple-details-screen").assertIsDisplayed()
        composeRule.onNodeWithText("تفاصيل").assertIsDisplayed()
        composeRule.onNodeWithText(line).assertIsDisplayed()

        composeRule.onNodeWithTag("details-back-btn").performClick()
        assertTrue(backClicked)
    }
}
