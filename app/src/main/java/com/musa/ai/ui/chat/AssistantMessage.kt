package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.musa.ai.ChatMessage
import com.musa.ai.Role
import com.musa.ai.Source
import com.musa.ai.ui.components.LoadingIndicator

/**
 * Musa Conversational UI — assistant message: NO heavy bubble. The text sits
 * on the screen background (ChatGPT style), with a small grey stats line and
 * an action row underneath: copy / retry / correct.
 *
 * - Copy uses the platform clipboard (no ViewModel change).
 * - Retry re-sends the last user prompt (UI-level composition of the
 *   existing setInput + send; see MusaChatScreen).
 * - Correct keeps the Phase 2.1 learning flow (inline editor → onCorrect).
 * - Read-aloud is deliberately NOT here: the app has no TTS.
 *
 * Small action labels use onSurface (dark), not the Musa blue, per the
 * contrast caution in the ChatGPT design review.
 */
@Composable
fun AssistantMessage(
    message: ChatMessage,
    onCorrect: ((Long, String) -> Unit)? = null,
    onRetry: (() -> Unit)? = null
) {
    val clipboard = LocalClipboardManager.current
    var correcting by remember { mutableStateOf(false) }
    var correctionText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
    ) {
        Text(
            // Correction A (ChatGPT code review, 2026-12-06): the flicker
            // was THIS line — `text.ifBlank { "…" }`. When ThinkParser
            // returned "" the cell showed "…", then flipped to the real
            // text. Fixed in the UI ONLY: non-empty text shows; while
            // streaming with nothing visible yet the text is empty and the
            // single LoadingIndicator below ("موسى بيكتب…") is the only
            // indicator; a completed empty reply shows an explicit message
            // instead of a bare empty cell. ThinkParser's buffering is
            // INTENTIONAL (anti thinking-leak protection) and is untouched.
            text = when {
                message.text.isNotBlank() -> message.text
                message.isStreaming -> ""
                else -> "لم يتمكن موسى من توليد إجابة."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (!message.isStreaming && message.stats != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "تم في ${"%.1f".format(message.stats.elapsedMs / 1000.0)} ثانية • " +
                    if (message.source == Source.ON_DEVICE) "على الجهاز" else "سحابي",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (message.isStreaming) {
            Spacer(modifier = Modifier.height(4.dp))
            // C-038 — while the model is still thinking (thought
            // channel / thinking phase, via message.isThinking)
            // the indicator says so — including after visible
            // content arrived, if a later chunk still carries
            // thought. Otherwise the plain writing indicator.
            LoadingIndicator(text = if (message.isThinking) "بيفكّر…" else "موسى بيكتب…")
        }
        if (!message.isStreaming) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { clipboard.setText(AnnotatedString(message.text)) },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    Icon(
                        Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("نسخ", style = MaterialTheme.typography.labelLarge)
                }
                if (onRetry != null && message.role == Role.MODEL) {
                    TextButton(
                        onClick = onRetry,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("إعادة المحاولة", style = MaterialTheme.typography.labelLarge)
                    }
                }
                if (onCorrect != null) {
                    TextButton(
                        onClick = { correcting = true },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Text("✎ تصحيح", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (correcting) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = correctionText,
                    onValueChange = { correctionText = it },
                    placeholder = { Text("اكتب التصحيح…") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = {
                        if (correctionText.isNotBlank()) {
                            onCorrect?.invoke(message.id, correctionText)
                            correctionText = ""
                            correcting = false
                        }
                    }) {
                        Text("حفظ التصحيح")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(onClick = {
                        correcting = false
                        correctionText = ""
                    }) {
                        Text("إلغاء")
                    }
                }
            }
        }
    }
}
