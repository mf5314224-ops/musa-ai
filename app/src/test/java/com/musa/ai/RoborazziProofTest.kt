package com.musa.ai

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Roborazzi 1-test proof (2026-12-12).
 *
 * Paparazzi 1.3.5's reporter crashes on Gradle 8.13 (0 PNGs, swallowed
 * by continue-on-error) and Paparazzi 2.0.0-alpha05.1 is built against
 * AGP 9.0.0 (binary-incompatible with our AGP 8.11.1). This single
 * converted test — chat screen with messages, light theme, identical
 * sample state and theme wrapper to PaparazziScreenshotTest
 * .chatScreen_withMessages — proves record -> PNG in CI via
 * Robolectric Native Graphics before the other 20 tests are ported.
 * PaparazziScreenshotTest stays untouched until this proof passes.
 *
 * Record: gradle recordRoborazziDebug
 * Verify: gradle verifyRoborazziDebug (only after goldens are
 * committed and Mahmoud has approved them visually).
 *
 * DeviceConfig.PIXEL_5 becomes the equivalent qualifier below.
 * Paparazzi's V_SCROLL has no Roborazzi equivalent; this screen fits
 * the qualifier height, and long-screen tests will use a tall
 * qualifier when ported.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-xxhdpi")
class RoborazziProofTest {

    companion object {
        // Same guard pattern as PaparazziScreenshotTest: no goldens are
        // committed yet, so a plain testDebugUnitTest run must skip
        // instead of failing on a missing golden. Run only when
        // recording (recordRoborazziDebug sets roborazzi.test.record)
        // or verifying against goldens that actually exist.
        @BeforeClass
        @JvmStatic
        fun requireRecordModeOrCommittedGoldens() {
            val recording = System.getProperty("roborazzi.test.record") == "true"
            val verifying = System.getProperty("roborazzi.test.verify") == "true"
            val goldens = File("src/test/snapshots/images")
                .walkTopDown().any { it.isFile && it.extension == "png" }
            assumeTrue(
                "Roborazzi: skipped (not recording, and no committed goldens to verify)",
                recording || (verifying && goldens)
            )
        }
    }

    @get:Rule
    val composeRule = createComposeRule()

    // Light-theme half of PaparazziScreenshotTest.themed(), unchanged:
    // RTL + the app's real light palette.
    private fun themedLight(content: @Composable () -> Unit) {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(
                    colorScheme = lightColorScheme(
                        background = MusaBackground,
                        surface = MusaCard,
                        primary = MusaPrimary
                    )
                ) {
                    content()
                }
            }
        }
    }

    // Identical sample state to PaparazziScreenshotTest.sampleChatState().
    private fun sampleChatState() = ChatUiState(
        messages = listOf(
            ChatMessage(id = 1, role = Role.USER, text = "احسب 15% من 850"),
            ChatMessage(
                id = 2, role = Role.MODEL,
                text = "15% من 850 = 127.5",
                source = Source.ON_DEVICE,
                stats = GenStats(elapsedMs = 1240, chars = 18)
            ),
            ChatMessage(id = 3, role = Role.USER, text = "الساعة كام دلوقتي؟"),
            ChatMessage(
                id = 4, role = Role.MODEL,
                text = "الساعة الآن 05:30.",
                source = Source.ON_DEVICE,
                stats = GenStats(elapsedMs = 860, chars = 16)
            )
        ),
        input = "ما هو",
        selectedModel = ModelCatalog.QWEN_06B,
        downloadedIds = setOf(ModelCatalog.QWEN_06B.id),
        engineState = EngineState.READY
    )

    @Test
    fun chatScreen_withMessages() {
        val state = sampleChatState()
        themedLight {
            ChatScreen(
                state = state,
                onInputChange = {},
                onSend = {},
                onNewChat = {},
                onOpenSettings = {}
            )
        }
        composeRule.onRoot()
            .captureRoboImage("chatScreen_withMessages.png")
    }
}
