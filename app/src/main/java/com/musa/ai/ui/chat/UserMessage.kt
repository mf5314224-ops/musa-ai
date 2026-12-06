package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.musa.ai.ChatMessage
import com.musa.ai.ui.theme.MusaColors

/**
 * Musa Conversational UI — user message: light blue bubble, right-aligned
 * (in RTL, Arrangement.Start is the right side — same convention as the old
 * ChatScreen). The blue is a *fill*; the text on it is white.
 */
@Composable
fun UserMessage(message: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MusaColors.UserBubble,
            modifier = Modifier.fillMaxWidth(0.85f)
        ) {
            Text(
                text = message.text.ifBlank { "…" },
                style = MaterialTheme.typography.bodyLarge,
                color = MusaColors.UserBubbleText,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}
