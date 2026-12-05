package com.musa.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Settings: pick the model, the backend, thinking, and the optional
 * Gemini cloud fallback (own API key, stored only on the device).
 */
@Composable
fun SettingsScreen(
    state: ChatUiState,
    onBack: () -> Unit,
    onSelectModel: (ModelInfo) -> Unit,
    onDownloadModel: (ModelInfo) -> Unit,
    onDeleteModel: (ModelInfo) -> Unit,
    onBackendChange: (BackendChoice) -> Unit,
    onThinkingChange: (Boolean) -> Unit,
    onCloudChange: (Boolean, String) -> Unit,
    onHfTokenChange: (String) -> Unit
) {
    var geminiKeyDraft by remember(state.geminiKey) { mutableStateOf(state.geminiKey) }
    var hfTokenDraft by remember(state.hfToken) { mutableStateOf(state.hfToken) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MusaCard)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "رجوع")
            }
            Text(
                text = "الإعدادات",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MusaPrimary
            )
        }

        Column(modifier = Modifier.padding(16.dp)) {
            SectionTitle("النموذج على الجهاز")
            for (model in ModelCatalog.ALL) {
                val downloaded = state.downloadedIds.contains(model.id)
                val selected = state.selectedModel.id == model.id
                val isDownloading = state.downloadingModelId == model.id
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = MusaCard)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    onClick = { if (downloaded) onSelectModel(model) },
                                    role = Role.RadioButton
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { if (downloaded) onSelectModel(model) }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = model.displayName,
                                    fontWeight = FontWeight.Bold,
                                    color = MusaPrimary
                                )
                                Text(
                                    text = "${model.sizeLabel} • ${model.speedNote}",
                                    fontSize = 13.sp,
                                    color = Color.Gray
                                )
                                Text(
                                    text = if (downloaded) "محمّل على الجهاز ✓"
                                    else "غير محمّل",
                                    fontSize = 13.sp,
                                    color = if (downloaded) MusaOnDeviceGreen else Color.Gray
                                )
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            if (!downloaded) {
                                Button(
                                    onClick = { onDownloadModel(model) },
                                    enabled = !isDownloading
                                ) {
                                    Text(if (isDownloading) "جارٍ التحميل…" else "تحميل")
                                }
                            } else if (!selected) {
                                OutlinedButton(onClick = { onDeleteModel(model) }) {
                                    Text("حذف")
                                }
                            }
                            if (isDownloading) {
                                Spacer(modifier = Modifier.width(12.dp))
                                CircularProgressIndicator()
                            }
                        }
                        if (isDownloading && state.downloadState is DownloadState.Downloading) {
                            val ds = state.downloadState
                            val progress = if (ds.totalBytes > 0) {
                                ds.downloadedBytes.toFloat() / ds.totalBytes.toFloat()
                            } else 0f
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "${ds.downloadedBytes / 1024 / 1024} / ${ds.totalBytes / 1024 / 1024} ميجا",
                                fontSize = 12.sp,
                                color = Color.Gray
                            )
                        }
                    }
                }
            }
            if (state.downloadState is DownloadState.Error) {
                Text(
                    text = state.downloadState.message,
                    fontSize = 14.sp,
                    color = Color(0xFFB91C1C),
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            Divider(modifier = Modifier.padding(vertical = 16.dp))
            SectionTitle("الأداء")
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("مسرّع الرسوميات (GPU)", fontWeight = FontWeight.Bold, color = MusaPrimary)
                    Text(
                        "تلقائي: GPU مع الرجوع لـ CPU عند الحاجة",
                        fontSize = 13.sp,
                        color = Color.Gray
                    )
                }
                Switch(
                    checked = state.backend == BackendChoice.AUTO_GPU,
                    onCheckedChange = {
                        onBackendChange(if (it) BackendChoice.AUTO_GPU else BackendChoice.CPU_ONLY)
                    }
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("التفكير قبل الإجابة", fontWeight = FontWeight.Bold, color = MusaPrimary)
                    Text(
                        "يعمل فقط مع Qwen3 1.7B — إجابات أدق وأبطأ قليلاً",
                        fontSize = 13.sp,
                        color = Color.Gray
                    )
                }
                Switch(
                    checked = state.thinkingEnabled,
                    onCheckedChange = onThinkingChange
                )
            }

            Divider(modifier = Modifier.padding(vertical = 16.dp))
            SectionTitle("سحابة Gemini (اختياري)")
            Text(
                text = "للأسئلة الصعبة: يرسلها إلى Gemini المجاني بدل النموذج الصغير. المفتاح يُحفظ على هاتفك فقط.",
                fontSize = 14.sp,
                color = MusaPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = geminiKeyDraft,
                onValueChange = { geminiKeyDraft = it },
                label = { Text("مفتاح Gemini API") },
                placeholder = { Text("الصقه هنا (اختياري)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "تفعيل وضع السحابة",
                    modifier = Modifier.weight(1f),
                    fontWeight = FontWeight.Bold,
                    color = MusaPrimary
                )
                Switch(
                    checked = state.cloudEnabled,
                    onCheckedChange = { onCloudChange(it, geminiKeyDraft) },
                    enabled = geminiKeyDraft.isNotBlank()
                )
            }

            Divider(modifier = Modifier.padding(vertical = 16.dp))
            SectionTitle("توكن Hugging Face (لـ Gemma فقط)")
            OutlinedTextField(
                value = hfTokenDraft,
                onValueChange = {
                    hfTokenDraft = it
                    onHfTokenChange(it)
                },
                label = { Text("توكن Hugging Face") },
                placeholder = { Text("مطلوب فقط لتحميل Gemma 4") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            Divider(modifier = Modifier.padding(vertical = 16.dp))
            Text(
                text = "موسى AI — الإصدار 1.0.0\nالنموذج يعمل على الجهاز نفسه. لا تُرسل محادثاتك إلى أي خادم إلا إذا فعّلت وضع السحابة بنفسك.",
                fontSize = 13.sp,
                color = Color.Gray
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = MusaPrimary,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}
