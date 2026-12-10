package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.musa.ai.AdaptiveSidebarLayout
import com.musa.ai.ChatUiState
import com.musa.ai.CollapsedProcessRow
import com.musa.ai.ProcessStep
import com.musa.ai.QueueInterruptBar
import com.musa.ai.ShareCard
import com.musa.ai.ModelInfo
import com.musa.ai.Role
import com.musa.ai.cloud.CloudModels
import com.musa.ai.ui.navigation.ChatDrawer
import kotlinx.coroutines.launch

/**
 * Musa Conversational UI — the new chat screen (prototype, 2026-12-06).
 *
 * Phase 1 skeleton: MusaTheme + this screen + ChatTopBar + MessageList +
 * MessageComposer + RTL/WindowInsets. Phase 2 adds the conversation
 * experience (bubbles, suggestions, model picker, task status, drawer).
 *
 * SAME-VIEWMODEL RULE (ChatGPT design review, 2026-12-06): this screen
 * takes the Activity's ChatViewModel state + callbacks as parameters. It
 * creates NO ViewModel of its own, NO engine, NO voice session and NO
 * agent — the voice screen and the agent loop keep their existing owners.
 * All state (messages, input draft, generating, checklist) lives in the
 * ViewModel's StateFlow, so it survives recomposition, screen switches and
 * rotation; the input draft is never held in local remember state.
 *
 * WindowInsets (verified against Material3 1.3 / BOM 2024.09.00):
 * Scaffold's default contentWindowInsets are horizontal-only system bars —
 * the bottomBar slot gets NO automatic vertical inset. So `imePadding()` is
 * applied ONCE, on the composer in the bottomBar: keyboard open → the
 * composer rises above the keyboard; keyboard closed → it rests at the
 * bottom edge (chat-app standard). No navigationBarsPadding is added, so
 * there is no double padding.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusaChatScreen(
    state: ChatUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenMemory: () -> Unit = {},
    onOpenVoice: () -> Unit = {},
    onOpenDashboard: () -> Unit = {},
    onOpenAgents: () -> Unit = {},
    onOpenDebate: () -> Unit = {},
    onOpenLiveWindow: () -> Unit = {},
    onCorrect: (Long, String) -> Unit = { _, _ -> },
    onSelectModel: (ModelInfo) -> Unit = {},
    onThinkingChange: (Boolean) -> Unit = {},
    onSuggestion: (String) -> Unit = {},
    // C-033 — pick a cloud model from the picker (default no-op).
    onSelectCloudModel: (String) -> Unit = {},
    onOpenConversation: (String) -> Unit = {},
    onSendQueuedNow: (Long) -> Unit = {},
    onRemoveQueued: (Long) -> Unit = {},
    onInterrupt: () -> Unit = {}
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showModelSheet by remember { mutableStateOf(false) }

    val lastUserText = state.messages.lastOrNull { it.role == Role.USER }?.text
    val modelLabel = if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
        // C-033 — show WHICH cloud model answers, not just "Gemini".
        "سحابي — ${CloudModels.byId(state.selectedCloudModelId)?.displayName ?: "Gemini"}"
    } else {
        "محلي · ${state.selectedModel.displayName.substringBefore(" —")}"
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ChatDrawer(
                onNewChat = onNewChat,
                savedConversationIds = state.savedConversationIds,
                onOpenConversation = onOpenConversation,
                onOpenMemory = onOpenMemory,
                onOpenDashboard = onOpenDashboard,
                onOpenAgents = onOpenAgents,
                onOpenDebate = onOpenDebate,
                onOpenLiveWindow = onOpenLiveWindow,
                onPhoneControl = {
                    onSuggestion("ما المهام التي تستطيع تنفيذها على هاتفي؟")
                },
                onOpenSettings = onOpenSettings,
                onClose = { scope.launch { drawerState.close() } }
            )
        }
    ) {
        AdaptiveSidebarLayout(sidebar = {
            ChatDrawer(
                onNewChat = onNewChat,
                savedConversationIds = state.savedConversationIds,
                onOpenConversation = onOpenConversation,
                onOpenMemory = onOpenMemory,
                onOpenDashboard = onOpenDashboard,
                onOpenAgents = onOpenAgents,
                onOpenDebate = onOpenDebate,
                onOpenLiveWindow = onOpenLiveWindow,
                onPhoneControl = { onSuggestion("ما المهام التي تستطيع تنفيذها على هاتفي؟") },
                onOpenSettings = onOpenSettings,
                onClose = {}
            )
        }) {
        Scaffold(
            topBar = {
                ChatTopBar(
                    modelLabel = modelLabel,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenModelPicker = { showModelSheet = true },
                    onNewChat = onNewChat
                )
            },
            bottomBar = {
                MessageComposer(
                    input = state.input,
                    isGenerating = state.isGenerating,
                    thinkingEnabled = state.thinkingEnabled,
                    thinkingCapable = state.selectedModel.thinkingCapable,
                    onInputChange = onInputChange,
                    onSend = onSend,
                    onOpenVoice = onOpenVoice,
                    onOpenModelPicker = { showModelSheet = true },
                    onThinkingChange = onThinkingChange,
                    modifier = Modifier.imePadding()
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                if (state.messages.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                    ) {
                        EmptyChatState(onSuggestion = onSuggestion)
                    }
                } else {
                    MessageList(
                        messages = state.messages,
                        onCorrect = onCorrect,
                        onRetry = lastUserText?.let { text ->
                            { onSuggestion(text) }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                QueueInterruptBar(
                    queued = state.queuedMessages,
                    isGenerating = state.isGenerating,
                    onSendNow = { onSendQueuedNow(it.id) },
                    onRemove = { onRemoveQueued(it.id) },
                    onInterrupt = onInterrupt
                )
                if (state.checklist.isNotEmpty()) {
                    CollapsedProcessRow(
                        title = "خطوات التنفيذ",
                        steps = state.checklist.map { ProcessStep(it.text, done = it.status == "DONE", failed = it.status == "FAILED") },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
                if (!state.isGenerating) {
                    state.messages.lastOrNull { it.role == Role.MODEL && it.text.isNotBlank() }?.let { last ->
                        ShareCard(title = "آخر رد من موسى", body = last.text,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                    }
                }
                if (state.isGenerating) {
                    TaskProgressCard(state = state)
                }
            }
        }
        }
    }

    if (showModelSheet) {
        ModelPickerSheet(
            state = state,
            onDismiss = { showModelSheet = false },
            onSelectModel = { onSelectModel(it); showModelSheet = false },
            onOpenSettings = onOpenSettings,
            onSelectCloudModel = onSelectCloudModel
        )
    }
}
