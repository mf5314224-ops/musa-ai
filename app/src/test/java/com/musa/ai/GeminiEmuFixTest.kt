package com.musa.ai

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Gemini emulator fix tests (2026-12-15). Gemini's f14 test targeted a
 * guessed ModelEntryRow/ModelUiEntry; adapted to the real ModelCard +
 * DownloadState, same contract: download tap -> pause (إيقاف مؤقت) or
 * persistent error (download-error-<id>), tags visible as resource-id.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-xxhdpi")
class GeminiEmuFixTest {

    @get:Rule
    val composeRule = createComposeRule()

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun smokeContract_downloadTapTransitionsToPauseOrPersistentError() {
        val model = ModelCatalog.QWEN35_4B
        var downloadClicked = false
        var pauseClicked = false
        val state = mutableStateOf<DownloadState>(DownloadState.Idle)
        val downloading = mutableStateOf(false)

        composeRule.setContent {
            Box(modifier = Modifier.semantics { testTagsAsResourceId = true }) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    ModelCard(
                        model = model,
                        downloaded = false,
                        resumedBytes = 0L,
                        isDownloading = downloading.value,
                        downloadState = state.value,
                        onDownload = {
                            downloadClicked = true
                            // Mirror ChatViewModel: immediate DOWNLOADING.
                            downloading.value = true
                            state.value = DownloadState.Downloading(0, model.sizeBytes)
                        },
                        onCancelDownload = { pauseClicked = true }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("download-qwen3.5-4b")
            .assertIsDisplayed().performClick()
        assertTrue(downloadClicked)

        composeRule.onNodeWithTag("pause-qwen3.5-4b").assertIsDisplayed()
        composeRule.onNodeWithText("إيقاف مؤقت")
            .assertIsDisplayed().performClick()
        assertTrue(pauseClicked)
    }

    @Test
    fun persistentError_showsDownloadErrorTag() {
        val model = ModelCatalog.QWEN35_4B
        composeRule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ModelCard(
                    model = model,
                    downloaded = false,
                    resumedBytes = 0L,
                    isDownloading = false,
                    downloadState = DownloadState.Error(
                        "فشل التحميل: الشبكة معطلة في وضع المحاكي الآمن.",
                        model.id
                    ),
                    onDownload = {},
                    onCancelDownload = {}
                )
            }
        }
        composeRule.onNodeWithTag("download-error-qwen3.5-4b")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("download-qwen3.5-4b").assertIsDisplayed()
    }

    @Test
    fun fixtureUrl_onlyLoopbackOrEmulatorHostAllowed() {
        assertTrue(DebugFixture.isAllowedFixtureUrl("http://10.0.2.2:18080/qwen_smoke_fixture.task"))
        assertTrue(DebugFixture.isAllowedFixtureUrl("http://127.0.0.1:18080/x"))
        assertFalse(DebugFixture.isAllowedFixtureUrl("https://10.0.2.2:18080/x"))
        assertFalse(DebugFixture.isAllowedFixtureUrl("http://evil.example.com:18080/x"))
        assertFalse(DebugFixture.isAllowedFixtureUrl("http://10.0.2.2.evil.com:18080/x"))
        assertFalse(DebugFixture.isAllowedFixtureUrl(""))
        assertFalse(DebugFixture.isAllowedFixtureUrl(null))
    }

    @Test
    fun fixtureMode_effectiveModelSwapsUrlAndSizeOnly() {
        val model = ModelCatalog.QWEN35_4B
        try {
            DebugFixture.setDebugFixtureDownloadUrl("http://10.0.2.2:18080/qwen_smoke_fixture.task")
            assertTrue(DebugFixture.isFixtureMode())
            val eff = DebugFixture.effectiveModel(model)
            assertEquals("http://10.0.2.2:18080/qwen_smoke_fixture.task", eff.url)
            assertEquals(0L, eff.sizeBytes)
            assertEquals(model.id, eff.id)
            assertEquals(model.fileName, eff.fileName)
            // Rejected URL must not replace a valid fixture.
            DebugFixture.setDebugFixtureDownloadUrl("http://evil.example.com/x")
            assertNull(DebugFixture.fixtureUrl())
            assertEquals(model, DebugFixture.effectiveModel(model))
        } finally {
            DebugFixture.setDebugFixtureDownloadUrl(null)
        }
    }

    @Test
    fun safeModeOffline_explicitErrorOnlyWithoutFixture() {
        try {
            DebugFixture.setDebugFixtureDownloadUrl(null)
            DebugFixture.setEmulatorSafeMode(true)
            assertNotNull(DebugFixture.safeModeOfflineError())
            DebugFixture.setDebugFixtureDownloadUrl("http://10.0.2.2:18080/x")
            assertNull(DebugFixture.safeModeOfflineError())
            DebugFixture.setEmulatorSafeMode(false)
            DebugFixture.setDebugFixtureDownloadUrl(null)
            assertNull(DebugFixture.safeModeOfflineError())
        } finally {
            DebugFixture.setEmulatorSafeMode(false)
            DebugFixture.setDebugFixtureDownloadUrl(null)
        }
    }
}
