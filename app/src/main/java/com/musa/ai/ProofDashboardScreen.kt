package com.musa.ai

import com.musa.ai.ui.components.BlueprintGlassCard
import com.musa.ai.ui.components.BlueprintGradientButton
import com.musa.ai.ui.components.blueprintGrid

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
import com.musa.ai.debate.ThinkingChannelBudget
import com.musa.ai.metrics.BenchmarkResult
import com.musa.ai.metrics.GenerationTrace
import com.musa.ai.metrics.GroundingChecks
import com.musa.ai.metrics.MetricsSnapshot
import com.musa.ai.metrics.onDeviceCostPerTaskUsd
import com.musa.ai.metrics.scoreBenchmark
import com.musa.ai.agent.FiveToolsProofMatrixReport
import com.musa.ai.ui.theme.MusaColors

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
    onRunBenchmark: () -> Unit,
    /**
     * C-038 — latest generation traces (max 10, in-memory only).
     * This is the ONLY place the thinking-metrics line is shown:
     * an advanced performance section for the owner, never the
     * user-facing chat bubble. Default emptyList keeps older call
     * sites compiling.
     */
    recentTraces: List<GenerationTrace> = emptyList(),
    // Gemini Batch3 block 83, adapted: this screen is a scrolling Column
    // (no LazyColumn item{}), no LiquidGlassSurface/MusaLiquidPrimaryButton
    // — BlueprintGlassCard + BlueprintGradientButton are the real pieces.
    // Both params defaulted so existing callers are unchanged; the button
    // only renders when a real runner callback is wired (never dead).
    fiveToolsProof: FiveToolsProofMatrixReport? = null,
    onRunFiveToolsE2eProof: (() -> Unit)? = null
) {
    val groundingScore = remember { GroundingChecks.score() }
    // §4a — system Back from the dashboard returns to chat.
    BackHandler { onBack() }

    Column(
        modifier = Modifier
            .fillMaxSize().blueprintGrid()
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
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)) {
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
                    "أول توكن (p50) — ${snapshot.firstTokenSampleCount} قياس",
                    snapshot.firstTokenP50Ms?.let { "$it مللي ثانية" } ?: "—"
                )
                MeasuredRow(
                    "أول توكن (p90)",
                    snapshot.firstTokenP90Ms?.let { "$it مللي ثانية" } ?: "—"
                )
                MeasuredRow(
                    "أول توكن (الأسرع)",
                    snapshot.firstTokenMinMs?.let { "$it مللي ثانية" } ?: "—"
                )
                MeasuredRow(
                    "تسخين النموذج في الخلفية (آخر مرة) — ${snapshot.warmUpCount} مرة",
                    snapshot.warmUpLastMs?.let { "$it مللي ثانية" } ?: "—"
                )
                MeasuredRow(
                    "تسخين النموذج (المتوسط)",
                    snapshot.warmUpMeanMs?.let { "${"%.0f".format(it)} مللي ثانية" } ?: "—"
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

        // (b) LOCAL BENCHMARK HARNESS.
        DashboardSectionTitle("القياس المحلي — مهام حقيقية داخل التطبيق")
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(
                text = "7 مهام تمر عبر حلقة الوكيل نفسها (المخطط ← المنفذ ← المتأمل) " +
                    "على شاشات التطبيق نفسه: حسابات ونسب ووقت وتنقّل.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            BlueprintGradientButton(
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

        // (b1) Gemini Batch3 — five-tools E2E proof matrix.
        DashboardSectionTitle("مصفوفة إثبات الوكيل (5 أدوات E2E)")
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(
                text = "فحص داخلي حقيقي داخل التطبيق: قراءة حالة الواجهة، فتح " +
                    "الإعدادات، نقر يكتبه في ملف إثبات ويتحقق منه، إدخال نص " +
                    "في المسودة، ورجوع — كل خطوة بدليل بصمة حالة قبل/بعد، " +
                    "وليس ادعاء نجاح.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (onRunFiveToolsE2eProof != null) {
                BlueprintGradientButton(
                    onClick = onRunFiveToolsE2eProof,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("تشغيل إثبات الأدوات الخمس الآن")
                }
            } else {
                Text(
                    text = "مشغّل الإثبات غير موصّل بعد في هذه الشاشة.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            fiveToolsProof?.let { rep ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "النتيجة: ${rep.passedCount}/${rep.totalCount} (${rep.totalDurationMs}ms)",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (rep.allPassed) MusaColors.Success else MusaColors.Warning
                )
                rep.steps.forEach { st ->
                    Text(
                        text = "${if (st.passed) "✓" else "✕"} ${st.labelAr} (${st.toolName}): ${st.evidence}",
                        fontSize = 12.sp,
                        color = if (st.passed) MusaColors.Success else MusaColors.Error
                    )
                }
            }
            Text(
                text = "مقاس على هذا الجهاز.",
                fontSize = 12.sp,
                color = MusaOnDeviceGreen,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        // (b2) ScreenSpot-style in-app grounding check.
        DashboardSectionTitle("فحص التأشير داخل التطبيق (بأسلوب ScreenSpot)")
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)) {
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

        // (c) PUBLISHED REFERENCE numbers — explicitly not ours.
        DashboardSectionTitle("أرقام منشورة من الأبحاث — ليست قياسات هذا الجهاز")
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)) {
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

        // (d) COST comparison.
        DashboardSectionTitle("التكلفة")
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)) {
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

        // (e) C-038 — ADVANCED performance info: per-turn thinking
        // + cloud-wait counters. This section is deliberately
        // inside the Proof dashboard (opened on purpose from the
        // drawer), NOT in chat: an ordinary user never sees
        // thinking times, thought counts, retry trails, or cloud
        // waits. Every line is measured counters only (the same
        // formatThinkingLine as the old chat-bubble line, moved
        // here unchanged in content). thoughtChars is a count of
        // reasoning emitted, never a quality score; a 0 means the
        // model emitted no thought on that turn.
        DashboardSectionTitle("معلومات الأداء المتقدمة — آخر الأدوار (مقاسة فقط)")
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)) {
            if (recentTraces.isEmpty()) {
                Text(
                    text = "لا أدوار مسجلة بعد في هذه الجلسة — أرسل سؤالاً ثم افتح اللوحة مجدداً.",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            for (trace in recentTraces.reversed()) {
                val modelLabel = if (trace.route == "CLOUD") {
                    "سحابي — ${trace.cloudModelId ?: "Gemini"}"
                } else {
                    "محلي — ${trace.modelId}"
                }
                Text(
                    text = "$modelLabel • ${trace.route} • ${trace.finishReason ?: "—"}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val firstTokenMs = trace.firstTokenTimeMs?.let { it - trace.startTimeMs }
                val totalMs = trace.finishTimeMs?.let { it - trace.startTimeMs }
                Text(
                    text = "أول توكن: ${firstTokenMs?.let { "$it مللي ثانية" } ?: "—"} • " +
                        "الإجمالي: ${totalMs?.let { "$it مللي ثانية" } ?: "—"}",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (trace.thinkingWas == true) {
                    Text(
                        text = ThinkingChannelBudget.formatThinkingLine(
                            thinkingMs = trace.thinkingMs,
                            thoughtChars = trace.thoughtChars ?: 0,
                            retried = (trace.retryAttempt ?: 0) > 0
                        ),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (trace.route == "CLOUD" && trace.cloudElapsedMs != null) {
                    Text(
                        text = "زمن انتظار السحابة: ${trace.cloudElapsedMs} مللي ثانية • " +
                            "محاولات: ${trace.cloudAttempts ?: 1}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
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
