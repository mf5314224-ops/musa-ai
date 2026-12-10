package com.musa.ai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musa.ai.ui.chat.MusaChatScreen
import com.musa.ai.ui.theme.MusaTheme
import com.musa.ai.voice.VoiceScreen

val MusaBackground = Color(0xFFF4F6F9)
val MusaCard = Color(0xFFFFFFFF)
val MusaPrimary = Color(0xFF1E293B)
val MusaAccent = Color(0xFF0E7490)
val MusaOnDeviceGreen = Color(0xFF15803D)
val MusaUserBubble = Color(0xFF0E7490)
val MusaModelBubble = Color(0xFFFFFFFF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MusaApp()
        }
    }
}

@Composable
fun MusaApp() {
    val vm: ChatViewModel = viewModel()
    val ui by vm.ui.collectAsState()
    // Fix 5 — system Back from a sub-screen (Settings / Memory / Voice /
    // Dashboard) returns to chat instead of leaving the app. Back from
    // the chat itself keeps the default behavior (exits the app).
    val showingSubScreen = ui.showSettings || ui.showMemory || ui.showVoice || ui.showDashboard || ui.showAgents || ui.showDebate || ui.showLiveWindow
    BackHandler(enabled = showingSubScreen) {
        vm.toggleSettings(false)
        vm.toggleMemory(false)
        vm.toggleVoice(false)
        vm.toggleDashboard(false)
        vm.toggleAgents(false)
        vm.toggleDebate(false)
        vm.toggleLiveWindow(false)
    }
    // Fix 4 — dark mode: SYSTEM follows the system, LIGHT / DARK force it.
    val darkTheme = when (ui.darkMode) {
        DarkModePreference.DARK -> true
        DarkModePreference.LIGHT -> false
        DarkModePreference.SYSTEM -> isSystemInDarkTheme()
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        // Musa Conversational UI prototype (2026-12-06): MusaTheme replaces
        // the inline lightColorScheme. The old ChatScreen.kt stays intact —
        // revert by switching the else branch below back to ChatScreen(...).
        MusaTheme(darkTheme = darkTheme, seed = ui.themePreset.seed) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
              // Nav batch2 #181-#200: swipe back from anywhere on a
              // sub-screen returns to chat (same as system Back above).
              Box(
                modifier = Modifier.fillMaxSize().swipeBackAnywhere(
                    enabled = showingSubScreen
                ) {
                    vm.toggleSettings(false); vm.toggleMemory(false)
                    vm.toggleVoice(false); vm.toggleDashboard(false)
                    vm.toggleAgents(false); vm.toggleDebate(false)
                    vm.toggleLiveWindow(false)
                }
              ) {
                when {
                    // Phase 3.0 — voice first, then dashboard: both stay
                    // visible even while a benchmark nav task toggles
                    // showSettings underneath (navigateTo never clears them).
                    ui.showVoice -> VoiceScreen(
                        apiKey = ui.geminiKey,
                        onBack = { vm.toggleVoice(false) },
                        onOpenSettings = {
                            vm.toggleVoice(false)
                            vm.toggleSettings(true)
                        }
                    )
                    ui.showDashboard -> ProofDashboardScreen(
                        snapshot = ui.metricsSnapshot,
                        benchmarkResults = ui.benchmarkResults,
                        benchmarkRunning = ui.benchmarkRunning,
                        onBack = { vm.toggleDashboard(false) },
                        onRunBenchmark = { vm.runBenchmark() },
                        // C-038 — advanced performance section input.
                        recentTraces = ui.recentTraces
                    )
                    ui.showAgents -> AgentsScreen(
                        onBack = { vm.toggleAgents(false) }
                    )
                    ui.showDebate -> DebateScreen(
                        onBack = { vm.toggleDebate(false) }
                    )
                    ui.showLiveWindow -> LiveWindowScreen(
                        onBack = { vm.toggleLiveWindow(false) }
                    )
                    ui.showMemory -> MemoryScreen(
                        state = ui,
                        onBack = { vm.toggleMemory(false) },
                        onDeleteTip = { vm.deleteTip(it) },
                        onAddTip = { trigger, wrong, correct ->
                            vm.addTip(trigger, wrong, correct)
                        },
                        onDeleteMacro = { vm.deleteMacro(it) },
                        onRunMacro = { vm.runMacro(it) },
                        onSaveLastRunAsMacro = { vm.saveLastRunAsMacro(it) },
                        onSearchMemory = { vm.searchMemory(it) }
                    )
                    ui.showSettings -> SettingsScreen(
                        state = ui,
                        onBack = { vm.toggleSettings(false) },
                        onSelectModel = { vm.selectModel(it) },
                        onDownloadModel = { vm.downloadModel(it) },
                        onDeleteModel = { vm.deleteModel(it) },
                        onCancelDownload = { vm.cancelDownload() },
                        onBackendChange = { vm.setBackend(it) },
                        onThinkingChange = { vm.setThinking(it) },
                        onCloudChange = { enabled, key -> vm.setCloud(enabled, key) },
                        onProviderKeyChange = { provider, key ->
                            vm.setProviderKey(provider, key)
                        },
                        onHfTokenChange = { vm.setHfToken(it) },
                        onDarkModeChange = { vm.setDarkMode(it) },
                        onThemePresetChange = { vm.setThemePreset(it) },
                        onControlTierChange = { vm.setControlTier(it) }
                    )
                    // C-047 (ChatGPT §4) — the third leg: once the user
                    // has entered the chat, a deleted last model must
                    // NOT yank them back to the download screen (the
                    // history stays, with a notice posted by
                    // ChatViewModel.deleteModel). Same condition as
                    // ChatViewModel.currentRoute().
                    ui.downloadedIds.isEmpty() && !ui.cloudEnabled && !ui.hasEnteredChat -> DownloadScreen(
                        models = ModelCatalog.ALL,
                        downloadedIds = ui.downloadedIds,
                        downloadState = ui.downloadState,
                        downloadingModelId = ui.downloadingModelId,
                        // C-047 — the kept-part bytes for the "تم الاحتفاظ
                        // بـ X ميجا" resume line, and the cancel action.
                        resumedBytes = ui.resumedBytes,
                        onDownload = { vm.downloadModel(it) },
                        onCancelDownload = { vm.cancelDownload() },
                        onOpenSettings = { vm.toggleSettings(true) }
                    )
                    // Musa Conversational UI prototype (2026-12-06) — the new
                    // screen consumes the SAME ChatViewModel/state/functions
                    // as the old ChatScreen. Revert: switch this branch back
                    // to ChatScreen(...) (file kept intact).
                    else -> MusaChatScreen(
                        state = ui,
                        onInputChange = { vm.setInput(it) },
                        onSend = { vm.send() },
                        onNewChat = { vm.newChat() },
                        onOpenConversation = { vm.openConversation(it) },
                        onOpenSettings = { vm.toggleSettings(true) },
                        onOpenMemory = { vm.toggleMemory(true) },
                        onOpenVoice = { vm.toggleVoice(true) },
                        onOpenDashboard = { vm.toggleDashboard(true) },
                        onOpenAgents = { vm.toggleAgents(true) },
                        onOpenDebate = { vm.toggleDebate(true) },
                        onOpenLiveWindow = { vm.toggleLiveWindow(true) },
                        onCorrect = { id, text -> vm.recordCorrection(id, text) },
                        onSelectModel = { vm.selectModel(it) },
                        onSelectCloudModel = { vm.selectCloudModel(it) },
                        onThinkingChange = { vm.setThinking(it) },
                        onSuggestion = { prompt -> vm.setInput(prompt); vm.send() },
                        onSendQueuedNow = { vm.sendQueuedNow(it) },
                        onRemoveQueued = { vm.removeQueued(it) },
                        onInterrupt = { vm.interruptGeneration() }
                    )
                }
              }
            }
        }
    }
}
