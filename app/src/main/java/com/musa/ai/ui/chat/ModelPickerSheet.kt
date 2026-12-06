package com.musa.ai.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.musa.ai.ChatUiState
import com.musa.ai.ModelCatalog
import com.musa.ai.ModelInfo

/**
 * Musa Conversational UI — model picker (ModalBottomSheet, Phase 2).
 *
 * - Only models that are actually downloaded are selectable. A model that
 *   is not downloaded cannot be picked here — downloads live in Settings
 *   (the sheet links there). Gemma is therefore never offered for download
 *   from this sheet.
 * - Cloud usage is disclosed BEFORE any data is sent: when the Gemini cloud
 *   mode is on, the sheet says so plainly (messages go to Gemini after
 *   on-device PII redaction). When it is off, the sheet links to Settings
 *   to enable it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    state: ChatUiState,
    onDismiss: () -> Unit,
    onSelectModel: (ModelInfo) -> Unit,
    onOpenSettings: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "اختيار النموذج",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(8.dp))

            val downloaded = ModelCatalog.ALL.filter {
                state.downloadedIds.contains(it.id)
            }
            if (downloaded.isEmpty()) {
                Text(
                    text = "لا يوجد نموذج محمّل بعد — حمّل نموذجاً من الإعدادات أولاً.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            for (model in downloaded) {
                val selected = state.selectedModel.id == model.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = selected,
                            onClick = {
                                if (!selected) {
                                    onSelectModel(model)
                                    onDismiss()
                                }
                            },
                            role = Role.RadioButton
                        )
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selected,
                        onClick = {
                            if (!selected) {
                                onSelectModel(model)
                                onDismiss()
                            }
                        }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = model.displayName,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "${model.sizeLabel} • محمّل على الجهاز",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

            if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "الوضع السحابي مفعّل: تُرسل الرسائل إلى Gemini بعد إخفاء " +
                            "البيانات الحساسة على جهازك.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                TextButton(onClick = {
                    onDismiss()
                    onOpenSettings()
                }) {
                    Text("تفعيل Gemini السحابي من الإعدادات")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    onDismiss()
                    onOpenSettings()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("إدارة النماذج والتحميل")
            }
        }
    }
}
