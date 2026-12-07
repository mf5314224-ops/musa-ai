package com.musa.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams.RenderingMode
import org.junit.Rule
import org.junit.Test

/**
 * Renders the real app screens to PNG with Paparazzi (layoutlib, no
 * emulator) so the layout can be checked visually. This VM has no KVM,
 * so the Android emulator cannot boot here.
 *
 * Snapshots are recorded with the `recordPaparazziDebug` Gradle task into
 * app/src/test/snapshots/images/.
 */
class PaparazziScreenshotTest {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5,
        theme = "android:Theme.Material.Light.NoActionBar",
        renderingMode = RenderingMode.V_SCROLL
    )

    private fun themed(content: @Composable () -> Unit) {
        paparazzi.snapshot {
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
        themed {
            ChatScreen(
                state = state,
                onInputChange = {},
                onSend = {},
                onNewChat = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun chatScreen_empty() {
        val state = ChatUiState(
            selectedModel = ModelCatalog.QWEN_06B,
            downloadedIds = setOf(ModelCatalog.QWEN_06B.id),
            engineState = EngineState.READY
        )
        themed {
            ChatScreen(
                state = state,
                onInputChange = {},
                onSend = {},
                onNewChat = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun downloadScreen_firstRun() {
        themed {
            DownloadScreen(
                models = ModelCatalog.ALL,
                downloadedIds = emptySet(),
                downloadState = DownloadState.Idle,
                downloadingModelId = null,
                resumedBytes = emptyMap(),
                onDownload = {},
                onCancelDownload = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun downloadScreen_downloading() {
        themed {
            DownloadScreen(
                models = ModelCatalog.ALL,
                downloadedIds = emptySet(),
                downloadState = DownloadState.Downloading(
                    downloadedBytes = 120L * 1024 * 1024,
                    totalBytes = 328L * 1024 * 1024
                ),
                downloadingModelId = ModelCatalog.QWEN_06B.id,
                resumedBytes = emptyMap(),
                onDownload = {},
                onCancelDownload = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun settingsScreen() {
        val state = ChatUiState(
            selectedModel = ModelCatalog.QWEN_17B,
            downloadedIds = setOf(
                ModelCatalog.QWEN_06B.id,
                ModelCatalog.QWEN_17B.id
            ),
            backend = BackendChoice.AUTO_GPU,
            thinkingEnabled = true,
            cloudEnabled = false,
            geminiKey = "",
            hfToken = ""
        )
        themed {
            SettingsScreen(
                state = state,
                onBack = {},
                onSelectModel = {},
                onDownloadModel = {},
                onDeleteModel = {},
                onBackendChange = {},
                onThinkingChange = {},
                onCloudChange = { _, _ -> },
                onHfTokenChange = {}
            )
        }
    }
}
