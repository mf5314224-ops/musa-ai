package com.musa.ai.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.components.MusaFilledIconButton
import com.musa.ai.ui.components.MusaIconButton

/**
 * Musa Conversational UI — message composer (Phase 1 skeleton, most
 * important technical piece).
 *
 * - It is an independent element in Scaffold's `bottomBar` (NOT inside the
 *   LazyColumn). The parent applies `imePadding()` ONCE — see MusaChatScreen.
 * - Big rounded input (24dp corners), multi-line: expands up to 5 lines,
 *   then the text scrolls inside the field.
 * - The draft lives in ChatUiState.input (ViewModel), NOT in local remember
 *   state: it survives recomposition, screen switches and rotation.
 * - [+]: tools sheet — only things that exist (model picker, voice chat,
 *   thinking toggle). No fake attachment actions.
 * - [mic]: opens the existing voice screen (toggleVoice). There is no
 *   dictation-into-the-text-field in the app.
 * - Send arrow: filled blue circle, enabled only when the input is not
 *   blank and nothing is generating (duplicate-send guard lives in
 *   ChatViewModel.send() as well).
 */
@Composable
fun MessageComposer(
    input: String,
    isGenerating: Boolean,
    thinkingEnabled: Boolean,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onOpenVoice: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onThinkingChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    // Fix 3 — the Thinking switch is disabled on models that are not
    // thinking-capable (Qwen3 0.6B).
    thinkingCapable: Boolean = true
) {
    var showTools by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MusaIconButton(
                icon = Icons.Filled.Add,
                contentDescription = "أدوات",
                onClick = { showTools = true }
            )
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                placeholder = { Text("اكتب رسالتك لموسى…") },
                modifier = Modifier.weight(1f),
                singleLine = false,
                maxLines = 5,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    cursorColor = MaterialTheme.colorScheme.primary
                )
            )
            Spacer(modifier = Modifier.width(8.dp))
            MusaIconButton(
                icon = Icons.Filled.Mic,
                contentDescription = "المحادثة الصوتية",
                onClick = onOpenVoice
            )
            Spacer(modifier = Modifier.width(4.dp))
            MusaFilledIconButton(
                icon = Icons.Filled.ArrowUpward,
                contentDescription = "إرسال",
                onClick = onSend,
                enabled = !isGenerating && input.isNotBlank()
            )
        }
    }

    if (showTools) {
        ToolsSheet(
            thinkingEnabled = thinkingEnabled,
            thinkingCapable = thinkingCapable,
            onDismiss = { showTools = false },
            onOpenModelPicker = {
                showTools = false
                onOpenModelPicker()
            },
            onOpenVoice = {
                showTools = false
                onOpenVoice()
            },
            onThinkingChange = onThinkingChange
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolsSheet(
    thinkingEnabled: Boolean,
    thinkingCapable: Boolean,
    onDismiss: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onOpenVoice: () -> Unit,
    onThinkingChange: (Boolean) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "أدوات",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenModelPicker)
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Tune, contentDescription = null)
                Spacer(modifier = Modifier.width(12.dp))
                Text("اختيار النموذج", style = MaterialTheme.typography.bodyLarge)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenVoice)
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Mic, contentDescription = null)
                Spacer(modifier = Modifier.width(12.dp))
                Text("المحادثة الصوتية", style = MaterialTheme.typography.bodyLarge)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "التفكير قبل الإجابة",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        "يعمل فقط مع Qwen3 1.7B",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = thinkingEnabled,
                    onCheckedChange = onThinkingChange,
                    enabled = thinkingCapable
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
