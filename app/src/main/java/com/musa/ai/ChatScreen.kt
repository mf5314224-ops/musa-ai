package com.musa.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ChatScreen(
    state: ChatUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        // Top bar: app name + on-device / cloud badge + actions.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MusaCard)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "موسى AI",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MusaPrimary
                )
                Text(
                    text = if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
                        "سحابي — Gemini"
                    } else {
                        "على الجهاز — ${state.selectedModel.displayName}"
                    },
                    fontSize = 13.sp,
                    color = if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
                        MusaAccent
                    } else {
                        MusaOnDeviceGreen
                    }
                )
            }
            // On-device / cloud indicator dot.
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.cloudEnabled && state.geminiKey.isNotBlank()) MusaAccent
                        else MusaOnDeviceGreen
                    )
            )
            Spacer(modifier = Modifier.width(12.dp))
            IconButton(onClick = onNewChat) {
                Icon(Icons.Filled.Add, contentDescription = "محادثة جديدة")
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "الإعدادات")
            }
        }

        // Messages.
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.messages.isEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = "أهلاً! أنا موسى، مساعدك الذكي — أعمل على هاتفك نفسه، بدون إنترنت.\n\nاسألني أي سؤال، أو جرّب: «احسب 15% من 850» أو «الساعة كام دلوقتي؟»",
                        fontSize = 16.sp,
                        color = MusaPrimary,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
            items(state.messages) { message ->
                MessageBubble(message)
            }
            if (state.isGenerating && state.messages.lastOrNull()?.isStreaming != true) {
                item {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = "موسى بيكتب…", fontSize = 14.sp, color = Color.Gray)
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(8.dp)) }
        }

        // Input row.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MusaCard)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = state.input,
                onValueChange = onInputChange,
                placeholder = { Text("اكتب رسالتك…") },
                modifier = Modifier.weight(1f),
                singleLine = false,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() })
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = onSend,
                enabled = !state.isGenerating && state.input.isNotBlank(),
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MusaAccent)
            ) {
                Icon(
                    Icons.Filled.Send,
                    contentDescription = "إرسال",
                    tint = Color.White
                )
            }
        }
    }
}

@Composable
fun MessageBubble(message: ChatMessage) {
    val isUser = message.role == Role.USER
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.Start else Arrangement.End
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (isUser) MusaUserBubble else MusaModelBubble,
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(0.85f)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = message.text.ifBlank { "…" },
                    fontSize = 16.sp,
                    color = if (isUser) Color.White else MusaPrimary
                )
                if (!isUser && message.stats != null && !message.isStreaming) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "تم في ${"%.1f".format(message.stats.elapsedMs / 1000.0)} ثانية • " +
                            if (message.source == Source.ON_DEVICE) "على الجهاز" else "سحابي",
                        fontSize = 11.sp,
                        color = Color.Gray
                    )
                }
                if (message.isStreaming) {
                    Spacer(modifier = Modifier.height(4.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp
                    )
                }
            }
        }
    }
}
