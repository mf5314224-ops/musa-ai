package com.musa.ai

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musa.ai.memory.deserializeMacroSteps

/**
 * Phase 2.1 — Memory screen (Arabic, RTL, same Material3 style as
 * SettingsScreen). Four sections:
 *  1. Current / last working checklist (Tier 1).
 *  2. Learned tips with delete + a manual "add tip" row (Tier 2).
 *  3. Macros with Run/Delete + "save last run as macro".
 *  4. Archival-memory search (Tier 3 recall).
 */
@Composable
fun MemoryScreen(
    state: ChatUiState,
    onBack: () -> Unit,
    onDeleteTip: (Long) -> Unit,
    onAddTip: (String, String, String) -> Unit,
    onDeleteMacro: (Long) -> Unit,
    onRunMacro: (Long) -> Unit,
    onSaveLastRunAsMacro: (String) -> Unit,
    onSearchMemory: (String) -> Unit
) {
    var triggerDraft by remember { mutableStateOf("") }
    var wrongDraft by remember { mutableStateOf("") }
    var correctDraft by remember { mutableStateOf("") }
    var macroNameDraft by remember { mutableStateOf("ماكرو جديد") }
    var searchDraft by remember { mutableStateOf("") }
    // §4a — system Back from Memory returns to chat.
    BackHandler { onBack() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        // Top bar.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "رجوع")
            }
            Text(
                text = "الذاكرة",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // 1. Working checklist (Tier 1).
        MemorySectionTitle("قائمة المهام الحالية")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (state.checklist.isEmpty()) {
                    Text(
                        text = "لا توجد قائمة مهام حالية.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    for (item in state.checklist) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = checklistMark(item.status),
                                fontSize = 16.sp,
                                color = MusaAccent
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = item.text,
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
            }
        }

        // 2. Learned tips (Tier 2).
        MemorySectionTitle("نصائح متعلَّمة من تصحيحاتك")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (state.tips.isEmpty()) {
                    Text(
                        text = "لا توجد نصائح بعد — صحّح رداً من المحادثة وسيتعلم موسى منها.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                for (tip in state.tips) {
                    Column {
                        Text(
                            text = "الكلمات: ${tip.triggerKeywords}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "الخطأ: ${tip.wrongBehavior}",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "الصح: ${tip.correctBehavior}",
                            fontSize = 14.sp,
                            color = MusaOnDeviceGreen
                        )
                        Text(
                            text = "استُخدمت ${tip.useCount} مرة",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(onClick = { onDeleteTip(tip.id) }) {
                            Text("حذف")
                        }
                    }
                    Divider()
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = triggerDraft,
                    onValueChange = { triggerDraft = it },
                    label = { Text("كلمات مفتاحية") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = wrongDraft,
                    onValueChange = { wrongDraft = it },
                    label = { Text("السلوك الخاطئ (اختياري)") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = correctDraft,
                    onValueChange = { correctDraft = it },
                    label = { Text("السلوك الصحيح") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        if (triggerDraft.isNotBlank() && correctDraft.isNotBlank()) {
                            onAddTip(triggerDraft, wrongDraft, correctDraft)
                            triggerDraft = ""
                            wrongDraft = ""
                            correctDraft = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("إضافة نصيحة")
                }
            }
        }

        // 3. Macros.
        MemorySectionTitle("الماكرو")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                OutlinedTextField(
                    value = macroNameDraft,
                    onValueChange = { macroNameDraft = it },
                    label = { Text("اسم الماكرو") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { onSaveLastRunAsMacro(macroNameDraft) },
                    enabled = state.lastCompletedRunId != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("حفظ آخر مهمة كماكرو")
                }
                if (state.lastCompletedRunId == null) {
                    Text(
                        text = "لا توجد مهمة مكتملة بعد.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.macros.isEmpty()) {
                    Text(
                        text = "لا توجد ماكرو محفوظة بعد.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                for (macro in state.macros) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = macro.name,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${deserializeMacroSteps(macro.stepsJson).size} خطوات",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(onClick = { onRunMacro(macro.id) }) {
                            Text("تشغيل")
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(onClick = { onDeleteMacro(macro.id) }) {
                            Text("حذف")
                        }
                    }
                    Divider()
                }
            }
        }

        // 4. Archival memory search (Tier 3).
        MemorySectionTitle("الذاكرة طويلة المدى")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                OutlinedTextField(
                    value = searchDraft,
                    onValueChange = { searchDraft = it },
                    label = { Text("ابحث في الذاكرة…") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { onSearchMemory(ArabicNormalize.norm(searchDraft)) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("بحث")
                }
                if (state.memorySearchResults.isEmpty()) {
                    Text(
                        text = "ابحث عن شيء تذكره موسى من مهامك السابقة.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                for (result in state.memorySearchResults) {
                    Text(
                        text = result.text,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "التشابه: ${"%.2f".format(result.score)}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Divider()
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun MemorySectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

private fun checklistMark(status: String): String = when (status) {
    "DONE" -> "✓"
    "FAILED" -> "✗"
    "IN_PROGRESS" -> "…"
    else -> "○"
}
