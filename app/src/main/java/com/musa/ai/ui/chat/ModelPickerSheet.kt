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
import com.musa.ai.cloud.CloudModels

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
    onOpenSettings: () -> Unit,
    // C-033 — pick a cloud model. Default no-op keeps older call sites compiling.
    onSelectCloudModel: (String) -> Unit = {}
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

            // C-038 — explicit PLACEHOLDER exclusion: a placeholder
            // id is never offerable, even if a future list contained
            // it (verified: none of the seven PLACEHOLDER ids from
            // council models.json is in ModelCatalog.ALL today).
            val downloaded = ModelCatalog.ALL.filter {
                state.downloadedIds.contains(it.id) && ModelCatalog.isOfferableInPicker(it.id)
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

            // C-033 — cloud models, shown ONLY when a Gemini key is stored.
            // With no key the list is empty by design (see
            // CloudModels.textChatModels): the sheet offers Settings
            // instead of a model that cannot run. Selecting a cloud model
            // activates cloud chat with that id; the local model stays
            // selected underneath. The Live voice model never appears
            // here — it is voice-only, never text chat.
            if (state.geminiKey.isNotBlank() || state.openRouterKey.isNotBlank() ||
                state.groqKey.isNotBlank()
            ) {
                Text(
                    text = "النماذج السحابية المجانية",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "كلها مجانية بحدود استخدام. رد واحد غير متدفق — يصل كاملاً دفعة واحدة. تُرسل الرسائل إلى مزوّد النموذج بعد إخفاء البيانات الحساسة على جهازك.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                for (cloudModel in CloudModels.availableModels(
                    hasGeminiKey = state.geminiKey.isNotBlank(),
                    hasOpenRouterKey = state.openRouterKey.isNotBlank(),
                    hasGroqKey = state.groqKey.isNotBlank()
                )) {
                    val cloudSelected = state.cloudEnabled &&
                        state.selectedCloudModelId == cloudModel.id
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = cloudSelected,
                                onClick = {
                                    if (!cloudSelected) {
                                        onSelectCloudModel(cloudModel.id)
                                        onDismiss()
                                    }
                                },
                                role = Role.RadioButton
                            )
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = cloudSelected,
                            onClick = {
                                if (!cloudSelected) {
                                    onSelectCloudModel(cloudModel.id)
                                    onDismiss()
                                }
                            }
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cloudModel.displayName,
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = "${cloudModel.freeLabel} • سحابي • ${cloudModel.provider.displayName} • ${cloudModel.description}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (state.cloudEnabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "الوضع السحابي مفعّل: تُرسل الرسائل إلى مزوّد النموذج بعد إخفاء " +
                                "البيانات الحساسة على جهازك.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                TextButton(onClick = {
                    onDismiss()
                    onOpenSettings()
                }) {
                    Text("تفعيل النماذج السحابية المجانية من الإعدادات")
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
