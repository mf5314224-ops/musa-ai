package com.musa.ai.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.MusaColors

/**
 * Gemini gap-closure f21 (idx34) RemoteHostTokenField, adapted to real theme:
 * - MusaColors.Success exists; Gemini's MusaColors.TextSecondary does not
 *   (real names: TextSecondaryLight / TextSecondaryDark) → MaterialTheme
 *   onSurfaceVariant for the unset state, theme-safe in both palettes.
 * - Gemini's MusaLiquidPrimaryButton (with isDestructive) is not a known
 *   real component → Material3 Button / OutlinedButton, same testTags.
 * Behaviour kept verbatim: masked input, no autocorrect, saved token is
 * never re-displayed (status only), draft cleared immediately on save/delete.
 * Wire onSaveToken/onDeleteToken to RemoteTokenVault (part C) by the parent;
 * this composable holds no persisted state itself.
 */
@Composable
fun RemoteHostTokenField(
    hasSavedToken: Boolean,
    onSaveToken: (String) -> Unit,
    onDeleteToken: () -> Unit,
    modifier: Modifier = Modifier
) {
    var draftToken by remember { mutableStateOf("") }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = if (hasSavedToken) "حالة الرمز: محفوظ مشفّرًا في AndroidKeyStore (••••)" else "حالة الرمز: غير مضبوط",
            style = MaterialTheme.typography.labelSmall,
            color = if (hasSavedToken) MusaColors.Success
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("remote-token-status")
        )
        OutlinedTextField(
            value = draftToken,
            onValueChange = { draftToken = it },
            label = {
                Text(if (hasSavedToken) "استبدال رمز المضيف البعيد" else "رمز المضيف البعيد (Bearer)")
            },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("remote-token-input")
                .semantics { contentDescription = "حقل رمز المضيف البعيد المشفر" }
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val toSave = draftToken.trim()
                    draftToken = "" // مسح فوري من حالة Compose
                    onSaveToken(toSave)
                },
                enabled = draftToken.trim().length >= 8,
                modifier = Modifier.weight(1f).testTag("remote-token-save")
            ) { Text("حفظ مشفّر") }
            if (hasSavedToken) {
                OutlinedButton(
                    onClick = {
                        draftToken = ""
                        onDeleteToken()
                    },
                    modifier = Modifier.weight(1f).testTag("remote-token-delete")
                ) { Text("حذف الرمز") }
            }
        }
    }
}
