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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musa.ai.metrics.BenchmarkResult
import com.musa.ai.metrics.GroundingChecks
import com.musa.ai.metrics.MetricsSnapshot
import com.musa.ai.metrics.onDeviceCostPerTaskUsd
import com.musa.ai.metrics.scoreBenchmark

/**
 * Phase 3.0 — superiority proof dashboard (Arabic, RTL, same
 * Material3 style as the other screens).
 *
 * HONESTY RULE, enforced by the layout itself: every number carries
 * one of two labels —
 *  - "مقاس على هذا الجهاز" — measured here, from the ledger / timings.
 *  - "منشور" — a published number from research, explicitly NOT ours.
 * A published number is never shown as a measurement of this device.
 */
@Composable
fun ProofDashboardScreen(
    snapshot: MetricsSnapshot?,
    benchmarkResults: List<BenchmarkResult>,
    benchmarkRunning: Boolean,
    onBack: () -> Unit,
    onRunBenchmark: () -> Unit
) {
    val groundingScore = remember { GroundingChecks.score() }
    // §4a — system Back from the dashboard returns to chat.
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
                text = "لوحة إثبات التفوق",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        // (a) THIS DEVICE — measured numbers.
        DashboardSectionTitle("أرقام مقاسة على هذا الجهاز")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (snapshot == null || snapshot.isEmpty) {
                    Text(
                        text = "لا توجد بيانات بعد — نفّذ مهمة من المحادثة أولاً، ثم ارجع هنا.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    MeasuredRow(
                        "مهام مكتملة",
                        "${snapshot.runsCompleted} من ${snapshot.runsTotal}"
                    )
                    MeasuredRow(
                        "نسبة نجاح الخطوات",
                        "${"%.1f".format(snapshot.successRate * 100)}% " +
                            "(${snapshot.stepsDone} من ${snapshot.stepsTotal})"
                    )
                    MeasuredRow(
                        "زمن الخطوة (p50)",
                        snapshot.stepLatencyP50Ms?.let { "$it مللي ثانية" } ?: "—"
                    )
                    MeasuredRow(
                        "زمن الخطوة (p90)",
                        snapshot.stepLatencyP90Ms?.let { "$it مللي ثانية" } ?: "—"
                    )
                    MeasuredRow(
                        "متوسط زمن الخطوة",
                        snapshot.stepLatencyMeanMs?.let { "${"%.0f".format(it)} مللي ثانية" } ?: "—"
                    )
                    MeasuredRow(
                        "متوسط زمن المهمة الكلي",
                        snapshot.runDurationMeanMs?.let { "${"%.0f".format(it)} مللي ثانية" } ?: "—"
                    )
                    MeasuredRow(
                        "زمن أول استجابة (آخر قياس)",
                        snapshot.firstResponseLatencyMs?.let { "$it مللي ثانية" } ?: "—"
                    )
                    MeasuredRow(
                        "زمن أول استجابة (المتوسط)",
                        snapshot.firstResponseLatencyMeanMs?.let { "${"%.0f".format(it)} مللي ثانية" } ?: "—"
                    )
                    MeasuredRow(
                        "زمن أول صوت (آخر قياس)",
                        snapshot.voiceFirstAudioLatencyMs?.let { "$it مللي ثانية" } ?: "—"
                    )
                    MeasuredRow(
                        "زمن أول صوت (المتوسط)",
                        snapshot.voiceFirstAudioLatencyMeanMs?.let { "${"%.0f".format(it)} مللي ثانية" } ?: "—"
                    )
                }
                Text(
                    text = "كل رقم في هذا القسم مقاس على هذا الجهاز.",
                    fontSize = 12.sp,
                    color = MusaOnDeviceGreen,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        // (b) LOCAL BENCHMARK HARNESS.
        DashboardSectionTitle("القياس المحلي — مهام حقيقية داخل التطبيق")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "7 مهام تمر عبر حلقة الوكيل نفسها (المخطط ← المنفذ ← المتأمل) " +
                        "على شاشات التطبيق نفسه: حسابات ونسب ووقت وتنقّل.",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = onRunBenchmark,
                    enabled = !benchmarkRunning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (benchmarkRunning) "جارٍ تشغيل القياس…" else "تشغيل القياس")
                }
                if (benchmarkRunning) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "يتم تنفيذ ${benchmarkResults.size + 1} من 7…",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (benchmarkResults.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    val score = scoreBenchmark(benchmarkResults)
                    Text(
                        text = "النتيجة: نجح ${score.passed} من ${score.total} " +
                            "(${"%.0f".format(score.passRate * 100)}%)",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Divider(modifier = Modifier.padding(vertical = 8.dp))
                    for (result in benchmarkResults) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (result.passed) "✓" else "✗",
                                fontSize = 16.sp,
                                color = if (result.passed) MusaOnDeviceGreen else Color(0xFFB91C1C)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = result.name,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = result.summary,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = if (result.durationMs >= 0) "${result.durationMs} م.ث" else "—",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
                Text(
                    text = "مقاس على هذا الجهاز.",
                    fontSize = 12.sp,
                    color = MusaOnDeviceGreen,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        // (b2) ScreenSpot-style in-app grounding check.
        DashboardSectionTitle("فحص التأشير داخل التطبيق (بأسلوب ScreenSpot)")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "النتيجة: ${groundingScore.hits} من ${groundingScore.total} " +
                        "(${"%.0f".format(groundingScore.hitRate * 100)}%)",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                for (check in GroundingChecks.CHECKS) {
                    val resolved = GroundingChecks.resolve(check.prompt)
                    val hit = resolved?.id == check.expectedElementId
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (hit) "✓" else "✗",
                            fontSize = 15.sp,
                            color = if (hit) MusaOnDeviceGreen else Color(0xFFB91C1C)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "«${check.prompt}» ← ${resolved?.label ?: "لم يُعثر عليه"}",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                Text(
                    text = "فحص داخلي على عناصر شاشة المحادثة في هذا التطبيق فقط — " +
                        "ليس مجموعة بيانات ScreenSpot الحقيقية.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        // (c) PUBLISHED REFERENCE numbers — explicitly not ours.
        DashboardSectionTitle("أرقام منشورة من الأبحاث — ليست قياسات هذا الجهاز")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                PublishedRow(
                    "AndroidWorld — أداء بشري",
                    "80%",
                    "AndroidWorld (Google DeepMind)"
                )
                PublishedRow(
                    "M3A — خط الأساس",
                    "30.6%",
                    "M3A على AndroidWorld"
                )
                PublishedRow(
                    "UI-TARS على AndroidWorld",
                    "46.6%",
                    "UI-TARS (ByteDance) — مقابل GPT-4o 34.5%"
                )
                PublishedRow(
                    "Mobile-Agent-v2 — نسبة النجاح",
                    "76.2%",
                    "Mobile-Agent-v2 (Alibaba, NeurIPS 2024)"
                )
                Text(
                    text = "هذه أرقام منشورة من أبحاثها الأصلية، معروضة كمرجع فقط — " +
                        "ليست قياسات موسى AI على هذا الجهاز.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        // (d) COST comparison.
        DashboardSectionTitle("التكلفة")
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "على الجهاز: \$${onDeviceCostPerTaskUsd()} تكلفة حدّية للمهمة — لا مكالمة API.",
                    fontSize = 15.sp,
                    color = MusaOnDeviceGreen
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "السحابة (Gemini): تُحاسب حسب الرموز (pay-per-token) — " +
                        "لا يوجد سعر ثابت مكتوب في التطبيق، فلا نخترع رقماً.",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun DashboardSectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun MeasuredRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "مقاس على هذا الجهاز",
            fontSize = 11.sp,
            color = MusaOnDeviceGreen
        )
    }
    Divider(modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun PublishedRow(label: String, value: String, source: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = value,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = "$source — منشور",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Divider(modifier = Modifier.padding(vertical = 4.dp))
}
