package com.musa.ai.ui.settings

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.AgentCouncilMessage
import com.musa.ai.ui.theme.MusaPalette

@Composable
fun AgentCouncilSectionView(
    messages: List<AgentCouncilMessage>,
    sourceLabel: String,
    isLoading: Boolean,
    errorMessage: String?,
    searchQuery: String,
    onRefresh: () -> Unit,
    onPickFile: () -> Unit,
    onSendDirective: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    val q = searchQuery.trim().lowercase()
    val filteredMessages = if (q.isEmpty()) {
        messages
    } else {
        messages.filter { msg ->
            msg.senderName.lowercase().contains(q) ||
                msg.senderRole.lowercase().contains(q) ||
                msg.content.lowercase().contains(q)
        }
    }

    LaunchedEffect(filteredMessages.size) {
        if (filteredMessages.isNotEmpty()) {
            listState.animateScrollToItem(filteredMessages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("musa-council-screen")
    ) {
        // شريط المصدر وأزرار التحديث واختيار الملف من الهاتف
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sourceLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MusaPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("musa-council-source-label")
                )
                if (!errorMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaPalette.WarningAmber,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onPickFile)
                        .testTag("musa-council-pick-file-btn"),
                    shape = RoundedCornerShape(999.dp),
                    color = MusaPalette.GlassSurface,
                    border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
                ) {
                    Text(
                        text = SimpleArabicCopy.COUNCIL_PICK_FILE_ACTION,
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaPalette.TextSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }

                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = !isLoading, onClick = onRefresh)
                        .testTag("musa-council-refresh-btn"),
                    shape = RoundedCornerShape(999.dp),
                    color = MusaPalette.AccentSoft,
                    border = BorderStroke(0.5.dp, MusaPalette.Accent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = SimpleArabicCopy.COUNCIL_REFRESH_ACTION,
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaPalette.Accent,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // قائمة رسائل دردشة الوكلاء
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when {
                isLoading && filteredMessages.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = SimpleArabicCopy.COUNCIL_LOADING_LABEL,
                            style = MaterialTheme.typography.bodySmall,
                            color = MusaPalette.TextSecondary,
                            modifier = Modifier.testTag("musa-council-loading")
                        )
                    }
                }

                filteredMessages.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp)
                            .testTag("musa-council-empty"),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (q.isEmpty()) {
                                SimpleArabicCopy.COUNCIL_EMPTY_TITLE
                            } else {
                                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MusaPalette.TextPrimary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = SimpleArabicCopy.COUNCIL_EMPTY_SUBTITLE,
                            style = MaterialTheme.typography.bodySmall,
                            color = MusaPalette.TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("musa-council-list"),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(items = filteredMessages, key = { it.id }) { msg ->
                            CouncilChatBubble(message = msg)
                        }
                    }
                }
            }
        }

        // صندوق إرسال توجيه للمجلس
        val canSend = draft.isNotBlank() && !isLoading
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            shape = RoundedCornerShape(22.dp),
            color = MusaPalette.GlassSurface,
            border = BorderStroke(0.75.dp, MusaPalette.GlassBorder)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 6.dp)
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = SimpleArabicCopy.COUNCIL_INPUT_PLACEHOLDER,
                            style = MaterialTheme.typography.bodySmall,
                            color = MusaPalette.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = MusaPalette.TextPrimary),
                        cursorBrush = SolidColor(MusaPalette.Accent),
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            if (canSend) {
                                val outgoing = draft.trim()
                                draft = ""
                                onSendDirective(outgoing)
                            }
                        }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("musa-council-input")
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(enabled = canSend) {
                            val outgoing = draft.trim()
                            draft = ""
                            onSendDirective(outgoing)
                        }
                        .testTag("musa-council-send-btn"),
                    shape = RoundedCornerShape(16.dp),
                    color = if (canSend) MusaPalette.Accent else MusaPalette.SurfaceElevated
                ) {
                    Text(
                        text = SimpleArabicCopy.SEND_LABEL,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (canSend) Color.White else MusaPalette.TextMuted,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CouncilChatBubble(message: AgentCouncilMessage) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("musa-council-msg-${message.id}"),
        horizontalArrangement = if (message.isFromUser) Arrangement.Start else Arrangement.End
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 304.dp),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (message.isFromUser) 4.dp else 16.dp,
                bottomEnd = if (message.isFromUser) 16.dp else 4.dp
            ),
            color = if (message.isFromUser) MusaPalette.UserBubble else MusaPalette.GlassSurface,
            border = BorderStroke(
                width = 0.65.dp,
                color = if (message.isFromUser) {
                    MusaPalette.Accent.copy(alpha = 0.4f)
                } else {
                    MusaPalette.GlassBorder
                }
            )
        ) {
            Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = message.senderName,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (message.isFromUser) MusaPalette.TextPrimary else MusaPalette.Accent
                        )
                        if (message.senderRole.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .background(MusaPalette.SurfaceElevated, RoundedCornerShape(999.dp))
                                    .padding(horizontal = 7.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = message.senderRole,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MusaPalette.TextSecondary
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = message.timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaPalette.TextMuted
                    )
                }

                Spacer(modifier = Modifier.height(5.dp))

                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = MusaPalette.TextPrimary
                )
            }
        }
    }
}