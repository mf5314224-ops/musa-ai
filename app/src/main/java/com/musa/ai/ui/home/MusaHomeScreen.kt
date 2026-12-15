package com.musa.ai.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.ui.components.HumanInTheLoopApprovalSheet
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.theme.MusaPalette

data class SimpleChatMessage(
    val id: String,
    val text: String,
    val isFromUser: Boolean
)

data class MusaHomeUiState(
    val messages: List<SimpleChatMessage> = emptyList(),
    val isThinking: Boolean = false,
    val pendingApproval: PendingApprovalRequest? = null
)

@Composable
fun MusaHomeScreen(
    uiState: MusaHomeUiState,
    onSendMessage: (String) -> Unit,
    onNewChat: () -> Unit,
    onApproveRequest: () -> Unit,
    onRejectRequest: () -> Unit,
    onOpenDetails: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0E1420),
                            MusaPalette.Background,
                            Color(0xFF090C11)
                        )
                    )
                )
                .testTag("musa-home-screen")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                SimpleTopBar(
                    isThinking = uiState.isThinking,
                    showNewChat = uiState.messages.isNotEmpty(),
                    onNewChat = onNewChat,
                    onOpenDetails = onOpenDetails
                )

                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MusaPalette.GlassBorder
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (uiState.messages.isEmpty()) {
                        SimpleWelcomeState(
                            onSuggestionClick = { suggestion ->
                                onSendMessage(suggestion)
                            },
                            modifier = Modifier.align(Alignment.Center)
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("musa-chat-list"),
                            contentPadding = PaddingValues(
                                horizontal = 14.dp,
                                vertical = 14.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(
                                items = uiState.messages,
                                key = { it.id }
                            ) { message ->
                                ChatBubbleRow(message = message)
                            }
                            if (uiState.isThinking) {
                                item(key = "thinking_indicator") {
                                    ThinkingHintRow()
                                }
                            }
                        }
                    }
                }

                if (uiState.pendingApproval != null) {
                    HumanInTheLoopApprovalSheet(
                        request = uiState.pendingApproval,
                        onApprove = onApproveRequest,
                        onReject = onRejectRequest
                    )
                }

                SimpleInputBar(
                    value = draft,
                    onValueChange = { draft = it },
                    enabled = !uiState.isThinking,
                    onSend = {
                        val trimmed = draft.trim()
                        if (trimmed.isNotEmpty()) {
                            draft = ""
                            onSendMessage(trimmed)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun SimpleTopBar(
    isThinking: Boolean,
    showNewChat: Boolean,
    onNewChat: () -> Unit,
    onOpenDetails: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (isThinking) MusaPalette.Accent else MusaPalette.SafeGreen)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = SimpleArabicCopy.APP_NAME,
                    style = MaterialTheme.typography.titleMedium,
                    color = MusaPalette.TextPrimary
                )
                Text(
                    text = if (isThinking) SimpleArabicCopy.STATUS_THINKING else SimpleArabicCopy.STATUS_READY,
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaPalette.TextSecondary
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "تفاصيل",
            style = MaterialTheme.typography.labelSmall,
            color = MusaPalette.TextMuted,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onOpenDetails)
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("musa-details-btn")
        )
        if (showNewChat) {
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onNewChat)
                    .testTag("musa-new-chat-btn"),
                shape = RoundedCornerShape(999.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
            ) {
                Text(
                    text = SimpleArabicCopy.NEW_CHAT,
                    style = MaterialTheme.typography.labelMedium,
                    color = MusaPalette.TextPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
        }
    }
}

@Composable
private fun SimpleWelcomeState(
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .testTag("musa-welcome-state"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = SimpleArabicCopy.WELCOME_TITLE,
            style = MaterialTheme.typography.headlineSmall,
            color = MusaPalette.TextPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = SimpleArabicCopy.WELCOME_SUBTITLE,
            style = MaterialTheme.typography.bodySmall,
            color = MusaPalette.TextSecondary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SimpleArabicCopy.STARTER_SUGGESTIONS.forEachIndexed { index, suggestion ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSuggestionClick(suggestion) }
                        .testTag("musa-suggestion-$index"),
                    shape = RoundedCornerShape(14.dp),
                    color = MusaPalette.GlassSurface,
                    border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
                ) {
                    Text(
                        text = suggestion,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MusaPalette.TextPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatBubbleRow(message: SimpleChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isFromUser) Arrangement.Start else Arrangement.End
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 290.dp),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (message.isFromUser) 4.dp else 16.dp,
                bottomEnd = if (message.isFromUser) 16.dp else 4.dp
            ),
            color = if (message.isFromUser) MusaPalette.UserBubble else MusaPalette.AssistantBubble,
            border = BorderStroke(
                width = 0.5.dp,
                color = if (message.isFromUser) MusaPalette.Accent.copy(alpha = 0.35f) else MusaPalette.GlassBorder
            )
        ) {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MusaPalette.TextPrimary,
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun ThinkingHintRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.End
    ) {
        Text(
            text = SimpleArabicCopy.STATUS_THINKING,
            style = MaterialTheme.typography.bodySmall,
            color = MusaPalette.TextSecondary
        )
    }
}

@Composable
private fun SimpleInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    onSend: () -> Unit
) {
    val canSend = enabled && value.isNotBlank()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        shape = RoundedCornerShape(24.dp),
        color = MusaPalette.GlassSurface,
        border = BorderStroke(0.75.dp, MusaPalette.GlassBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = SimpleArabicCopy.INPUT_PLACEHOLDER,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MusaPalette.TextMuted
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MusaPalette.TextPrimary
                    ),
                    cursorBrush = SolidColor(MusaPalette.Accent),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("musa-message-input")
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = canSend, onClick = onSend)
                    .testTag("musa-send-btn"),
                shape = RoundedCornerShape(18.dp),
                color = if (canSend) MusaPalette.Accent else MusaPalette.SurfaceElevated
            ) {
                Text(
                    text = SimpleArabicCopy.SEND_CONTENT_DESC,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (canSend) Color.White else MusaPalette.TextMuted,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}
