package com.musa.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.ui.components.MusaCompanionStatusDock
import com.musa.ai.ui.components.MusaOrbCompanion
import com.musa.ai.ui.components.MusaOrbState
import com.musa.ai.ui.theme.MusaTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Batch2OrbUiTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun batch2_orbStatesAndStatusDockRenderAccessibleInReducedMotion() {
        var clicked = false
        composeRule.setContent {
            // Batch2 adaptation: real theme is MusaTheme (already RTL);
            // reduced motion is the orb's explicit parameter, not a local.
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MusaTheme {
                    Column {
                        MusaOrbState.entries.forEach { st ->
                            MusaOrbCompanion(state = st, size = 32.dp, audioLevel = 0.6f, reducedMotion = true)
                        }
                        MusaCompanionStatusDock(
                            state = MusaOrbState.THINKING,
                            subtitleAr = "جارٍ التحليل بدقة",
                            onClick = { clicked = true },
                            reducedMotion = true
                        )
                    }
                }
            }
        }

        MusaOrbState.entries.forEach { st ->
            composeRule.onNodeWithTag("musa-orb-${st.name.lowercase()}").assertIsDisplayed()
        }
        val dock = composeRule.onNodeWithTag("musa-companion-dock")
        dock.assertIsDisplayed()
        dock.assertHeightIsAtLeast(48.dp)
        dock.performClick()
        assertTrue(clicked)
    }
}
