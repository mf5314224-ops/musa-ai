package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST_PLAN §3-د / §2-أ — the gate: when the Download screen shows vs
 * when Chat shows.
 *
 * The gate lives in TWO places, both unextractable as written:
 *  - MainActivity.kt (MusaApp): the `when` branch
 *    `downloadedIds.isEmpty() && !cloudEnabled && !hasEnteredChat`
 *    shows DownloadScreen, otherwise the chat screen;
 *  - ChatViewModel.kt `currentRoute()` (private): the same condition
 *    maps to AppScreen.DOWNLOAD, otherwise AppScreen.CHAT
 *    (sub-screens checked first).
 * Neither is a public pure function — one is a Compose branch, the
 * other is private — so there is no production function to call.
 * [showsDownloadScreen] below is a test-local mirror of that exact
 * condition, evaluated over the real [ChatUiState] the gate reads,
 * and the tests pin its full truth table. If the production condition
 * ever changes, this mirror must change with it — the mirror is
 * marked as such so a drift is visible, not hidden.
 *
 * Sub-screen precedence (showSettings / showMemory / showVoice /
 * showDashboard are checked BEFORE the gate in MainActivity) is a
 * Compose-branch order, not part of this gate, and is not covered
 * here.
 *
 * Pure JVM, no Android framework, no network.
 */
class GateLogicTest {

    /**
     * Mirror of the gate condition in MainActivity.kt and
     * ChatViewModel.currentRoute(): the Download screen shows only
     * when there is no downloaded model AND the cloud is off AND the
     * user has never entered the chat.
     */
    private fun showsDownloadScreen(state: ChatUiState): Boolean =
        state.downloadedIds.isEmpty() && !state.cloudEnabled && !state.hasEnteredChat

    private fun state(
        downloaded: Boolean,
        cloudEnabled: Boolean,
        hasEnteredChat: Boolean
    ): ChatUiState = ChatUiState(
        downloadedIds = if (downloaded) setOf(ModelCatalog.DEFAULT.id) else emptySet(),
        cloudEnabled = cloudEnabled,
        hasEnteredChat = hasEnteredChat
    )

    // ---- The specified gate cases (§1-أ / §2-أ) ----

    @Test
    fun firstLaunch_noModelNoCloudNeverEntered_showsDownloadScreen() {
        assertTrue(showsDownloadScreen(state(downloaded = false, cloudEnabled = false, hasEnteredChat = false)))
    }

    @Test
    fun cloudEnabled_noModel_showsChat() {
        assertFalse(showsDownloadScreen(state(downloaded = false, cloudEnabled = true, hasEnteredChat = false)))
    }

    @Test
    fun enteredChatBefore_noModel_showsChat() {
        // C-047: once the user has entered the chat, deleting the last
        // model must NOT yank them back to the Download screen.
        assertFalse(showsDownloadScreen(state(downloaded = false, cloudEnabled = false, hasEnteredChat = true)))
    }

    @Test
    fun modelDownloaded_neverEntered_showsChat() {
        assertFalse(showsDownloadScreen(state(downloaded = true, cloudEnabled = false, hasEnteredChat = false)))
    }

    @Test
    fun deleteLastModelWhileInChat_staysInChat() {
        // The exact C-047 scenario: in chat (hasEnteredChat = true),
        // the last model is deleted (downloadedIds becomes empty),
        // cloud off — the gate must still show chat, with a notice
        // posted by ChatViewModel.deleteModel instead.
        val beforeDelete = state(downloaded = true, cloudEnabled = false, hasEnteredChat = true)
        assertFalse(showsDownloadScreen(beforeDelete))
        val afterDelete = beforeDelete.copy(downloadedIds = emptySet())
        assertFalse(showsDownloadScreen(afterDelete))
    }

    @Test
    fun freshInstallDefaultState_showsDownloadScreen() {
        // A fresh install's ChatUiState defaults (no models, cloud off,
        // never entered chat) must land on the Download screen.
        val fresh = ChatUiState()
        assertTrue(fresh.downloadedIds.isEmpty())
        assertFalse(fresh.cloudEnabled)
        assertFalse(fresh.hasEnteredChat)
        assertTrue(showsDownloadScreen(fresh))
    }

    // ---- Full truth table: only one of the 8 combinations shows Download ----

    @Test
    fun truthTable_onlyNoModelNoCloudNeverEntered_showsDownload() {
        val expected = mapOf(
            Triple(false, false, false) to true,
            Triple(false, false, true) to false,
            Triple(false, true, false) to false,
            Triple(false, true, true) to false,
            Triple(true, false, false) to false,
            Triple(true, false, true) to false,
            Triple(true, true, false) to false,
            Triple(true, true, true) to false
        )
        for ((inputs, expectedDownload) in expected) {
            val (downloaded, cloud, entered) = inputs
            assertEquals(
                "downloaded=$downloaded cloud=$cloud entered=$entered",
                expectedDownload,
                showsDownloadScreen(state(downloaded, cloud, entered))
            )
        }
    }

    // ---- CI 574 loop: saving the Gemini key from the welcome flow ----

    @Test
    fun savingKey_noLocalModel_activatesCloudAndEntersChat() {
        // The exact trap: welcome -> Settings -> key saved -> Back.
        // Activation must fire so Back lands in chat, not welcome.
        assertTrue(
            shouldActivateCloudFromSavedKey(
                downloadedIdsEmpty = true,
                cloudEnabled = false,
                hasEnteredChat = false,
                hasAnyKey = true,
                requireNeverEntered = false
            )
        )
        // After activation the gate no longer shows the welcome screen.
        val afterSave = state(downloaded = false, cloudEnabled = true, hasEnteredChat = true)
        assertFalse(showsDownloadScreen(afterSave))
    }

    @Test
    fun savingKey_withDownloadedLocalModel_neverSwitchesAway() {
        // The chosen local model stays in charge; saving a cloud key
        // for later must not silently substitute cloud.
        assertFalse(
            shouldActivateCloudFromSavedKey(
                downloadedIdsEmpty = false,
                cloudEnabled = false,
                hasEnteredChat = true,
                hasAnyKey = true,
                requireNeverEntered = false
            )
        )
    }

    @Test
    fun launchHeal_onlyForTrappedFirstRun() {
        // Trapped CI 574 install: key stored, never entered -> heal.
        assertTrue(
            shouldActivateCloudFromSavedKey(
                downloadedIdsEmpty = true,
                cloudEnabled = false,
                hasEnteredChat = false,
                hasAnyKey = true,
                requireNeverEntered = true
            )
        )
        // Returning user who turned cloud off -> never auto-activate.
        assertFalse(
            shouldActivateCloudFromSavedKey(
                downloadedIdsEmpty = true,
                cloudEnabled = false,
                hasEnteredChat = true,
                hasAnyKey = true,
                requireNeverEntered = true
            )
        )
        // No key at all -> welcome screen is correct, nothing to heal.
        assertFalse(
            shouldActivateCloudFromSavedKey(
                downloadedIdsEmpty = true,
                cloudEnabled = false,
                hasEnteredChat = false,
                hasAnyKey = false,
                requireNeverEntered = true
            )
        )
        // Cloud already on -> nothing to do.
        assertFalse(
            shouldActivateCloudFromSavedKey(
                downloadedIdsEmpty = true,
                cloudEnabled = true,
                hasEnteredChat = false,
                hasAnyKey = true,
                requireNeverEntered = false
            )
        )
    }

    @Test
    fun gate_isIndependentOfOtherUiFlags() {
        // Unrelated UI state (generating, thinking, dark mode) must not
        // move the gate: only the three gate inputs decide.
        val base = state(downloaded = false, cloudEnabled = false, hasEnteredChat = false)
        assertTrue(showsDownloadScreen(base.copy(isGenerating = true)))
        assertTrue(showsDownloadScreen(base.copy(thinkingEnabled = true)))
        assertTrue(showsDownloadScreen(base.copy(darkMode = DarkModePreference.DARK)))
        assertTrue(showsDownloadScreen(base.copy(showSettings = true)))
        val inChat = state(downloaded = false, cloudEnabled = true, hasEnteredChat = false)
        assertFalse(showsDownloadScreen(inChat.copy(isGenerating = true)))
        assertFalse(showsDownloadScreen(inChat.copy(showMemory = true)))
    }
}
