package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.musa.ai.ChatUiState
import com.musa.ai.EngineState
import com.musa.ai.Source
import com.musa.ai.cloud.CloudModels
import com.musa.ai.ui.components.LoadingIndicator
import com.musa.ai.ui.components.MusaCard

/**
 * Musa Conversational UI — task state, two levels (ChatGPT design review,
 * 2026-12-06).
 *
 * Level 1 — a simple status line, always visible while generating:
 * "بيجهّز النموذج…" / "بيفكر في طلبك…" / "موسى بيكتب…" /
 * "موسى بينفّذ على الهاتف…". No internal tool names, no error codes.
 *
 * Level 2 — an expandable steps card (only when the agent loop published a
 * checklist): current step, completed steps, remaining steps, and the last
 * failed step as the failure reason. The checklist comes from the same
 * ChatViewModel state the old screen already published — no new state.
 *
 * The status is DERIVED from existing state (no ViewModel change):
 * - engineState == LOADING → the model is being loaded.
 * - last message streaming and starting with "جارٍ تنفيذ المهمة" (or a
 *   non-empty checklist) → an agent task is running on the phone.
 * - last message streaming with text → plain chat reply streaming.
 * - generating with no streaming message yet → thinking.
 */
@Composable
fun TaskProgressCard(
    state: ChatUiState,
    modifier: Modifier = Modifier
) {
    if (!state.isGenerating) return

    val lastMsg = state.messages.lastOrNull()
    val isAgent = lastMsg?.isStreaming == true &&
        (lastMsg.text.startsWith("جارٍ تنفيذ المهمة") || state.checklist.isNotEmpty())
    // C-038 — the cloud wait names the selected cloud model
    // explicitly ("بانتظار Gemini 3.5 Flash-Lite…"), and a
    // thinking on-device turn says "بيفكّر…" while the thought
    // channel is active — both derived from existing state, no
    // new ViewModel field.
    val cloudName = CloudModels.byId(state.selectedCloudModelId)?.displayName ?: "Gemini"
    val statusText = when {
        state.engineState == EngineState.LOADING -> "بيجهّز النموذج…"
        isAgent -> "موسى بينفّذ على الهاتف…"
        lastMsg?.isStreaming == true && lastMsg.source == Source.CLOUD -> "بانتظار $cloudName…"
        lastMsg?.isStreaming == true && lastMsg.isThinking -> "بيفكّر…"
        lastMsg?.isStreaming == true -> "موسى بيكتب…"
        else -> "بيفكر في طلبك…"
    }

    var expanded by remember { mutableStateOf(false) }

    MusaCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LoadingIndicator()
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                if (state.checklist.isNotEmpty()) {
                    IconButton(onClick = { expanded = !expanded }) {
                        Icon(
                            if (expanded) Icons.Filled.KeyboardArrowUp
                            else Icons.Filled.KeyboardArrowDown,
                            contentDescription = if (expanded) "طي الخطوات" else "عرض الخطوات"
                        )
                    }
                }
            }
            if (expanded && state.checklist.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                for (item in state.checklist) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = checklistMark(item.status),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (item.status == "FAILED") {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = item.text,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
                val failed = state.checklist.lastOrNull { it.status == "FAILED" }
                if (failed != null) {
                    Text(
                        text = "تعذّرت خطوة: ${failed.text}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

private fun checklistMark(status: String): String = when (status) {
    "DONE" -> "✓"
    "FAILED" -> "✗"
    "IN_PROGRESS" -> "…"
    else -> "○"
}
