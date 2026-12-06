package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.components.MusaCard

/**
 * Musa Conversational UI — empty-chat state (Phase 2).
 *
 * Shown ONLY while the conversation is empty. The cards disappear after the
 * first message and never come back for an old conversation (the app keeps
 * only the current conversation in memory, so "an old conversation" simply
 * means a non-empty message list).
 *
 * Small compact cards in a 2×2 grid — not huge buttons. Each card sends one
 * intentional message into the SAME chat system (setInput + send in the
 * parent); no card is a separate UI function.
 */
@Composable
fun EmptyChatState(
    onSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(32.dp))
        Text(
            text = "أهلًا، أنا موسى",
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "أقدر أساعدك في التفكير وتنفيذ المهام",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(20.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SuggestionCard(
                title = "تحكم في الهاتف",
                subtitle = "نفّذ مهمة على جهازك",
                icon = Icons.Filled.PhoneAndroid,
                prompt = "افتح الإعدادات",
                onSuggestion = onSuggestion,
                modifier = Modifier.weight(1f)
            )
            SuggestionCard(
                title = "اشرح لي فكرة",
                subtitle = "تعلّم خطوة بخطوة",
                icon = Icons.Filled.School,
                prompt = "اشرح لي ما هو الذكاء الاصطناعي ببساطة",
                onSuggestion = onSuggestion,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SuggestionCard(
                title = "ساعدني في البرمجة",
                subtitle = "حلّل واكتب الكود",
                icon = Icons.Filled.Code,
                prompt = "اكتب كود بايثون يطبع الأرقام من 1 إلى 10",
                onSuggestion = onSuggestion,
                modifier = Modifier.weight(1f)
            )
            SuggestionCard(
                title = "استكشف ذاكرتي",
                subtitle = "استرجع معلومات مهمة",
                icon = Icons.Filled.Memory,
                prompt = "ما الذي تتعلمه من تصحيحاتي؟",
                onSuggestion = onSuggestion,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = "قد يخطئ موسى، راجع الأفعال المهمة قبل تأكيدها",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SuggestionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    prompt: String,
    onSuggestion: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    MusaCard(
        modifier = modifier,
        onClick = { onSuggestion(prompt) }
    ) {
        Column {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
