package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import com.musa.ai.AnimatedSendStopButton
import com.musa.ai.GrowMenu
import com.musa.ai.GrowMenuItem
import com.musa.ai.ui.components.MusaIconButton
import com.musa.ai.ui.components.MusaTestTags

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
    onStop: () -> Unit = {},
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
      Column {
        // Nav batch2 #41: (+) grows into its menu in place above composer.
        if (showTools) {
            GrowMenu(
                title = "أدوات",
                expanded = true,
                onExpandedChange = { showTools = it },
                items = listOf(
                    GrowMenuItem("اختيار النموذج") { onOpenModelPicker() },
                    GrowMenuItem("المحادثة الصوتية") { onOpenVoice() },
                    GrowMenuItem(
                        label = "التفكير قبل الإجابة",
                        hint = if (thinkingEnabled) "مفعّل" else "متوقف",
                        enabled = thinkingCapable
                    ) { onThinkingChange(!thinkingEnabled) }
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MusaIconButton(
                icon = Icons.Filled.Add,
                contentDescription = "أدوات",
                testTag = MusaTestTags.COMPOSER_TOOLS,
                onClick = { showTools = !showTools }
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
                testTag = MusaTestTags.COMPOSER_MIC,
                onClick = onOpenVoice
            )
            Spacer(modifier = Modifier.width(4.dp))
            // Nav batch1 #83: arrow morphs to stop while generating.
            AnimatedSendStopButton(
                isGenerating = isGenerating,
                canSend = input.isNotBlank(),
                onSend = onSend,
                onStop = onStop
            )
        }
      }
    }
}
