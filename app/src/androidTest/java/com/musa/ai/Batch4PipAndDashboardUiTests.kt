package com.musa.ai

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
import com.musa.ai.pip.MusaPipCompactOverlay
import com.musa.ai.release.GoNoGoResult
import com.musa.ai.ui.theme.MusaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Batch4PipAndDashboardUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pipOverlay_honestLabelDisplayed() {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MusaTheme { MusaPipCompactOverlay() }
            }
        }
        composeRule.onNodeWithTag("pip-compact-overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("pip-honest-label").assertIsDisplayed()
    }

}
