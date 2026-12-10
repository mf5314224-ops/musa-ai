package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.musa.ai.ChatMessage
import com.musa.ai.HoldShortcutBox
import com.musa.ai.Role

/**
 * Musa Conversational UI — message list (Phase 1 skeleton).
 *
 * Auto-scroll rule (ChatGPT design review, 2026-12-06): scroll to the last
 * message only when a message is ADDED (messages.size change). NEVER on
 * streaming text updates — if the user scrolled up to read an old message,
 * a streaming update must not yank them back to the bottom.
 */
@Composable
fun MessageList(
    messages: List<ChatMessage>,
    onCorrect: (Long, String) -> Unit,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    listState: LazyListState? = null
) {
    val listState = listState ?: rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(messages, key = { it.id }) { message ->
            // Nav batch1 #143: long-press any message for shortcuts (copy).
            HoldShortcutBox(text = message.text) {
                if (message.role == Role.USER) {
                    UserMessage(message)
                } else {
                    AssistantMessage(
                        message = message,
                        onCorrect = onCorrect,
                        onRetry = onRetry
                    )
                }
            }
        }
        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}
