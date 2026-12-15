package com.musa.ai.ui.benchmark

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.GlassElevationLevel
import com.musa.ai.ui.theme.LocalAccentColor
import com.musa.ai.ui.theme.MusaColors
import com.musa.ai.ui.theme.MusaLiquidDesignTokens
import com.musa.ai.ui.theme.MusaLiquidGlassPanel
import com.musa.ai.ui.theme.MusaSpecularDivider
import org.json.JSONObject

data class BenchmarkAppRow(
    val packageName: String,
    val displayName: String,
    val installed: Boolean,
    val coldStartP50Ms: Double?,
    val coldStartP95Ms: Double?,
    val ttfrP50Ms: Double?,
    val toolExecP50Ms: Double?,
    val idlePssMb: Double?,
    val jankyPercent: Double?,
    val apkSizeMb: Double?
)

data class BenchmarkDashboardState(
    val deviceLabel: String,
    val androidVersion: String,
    val generatedAt: String,
    val runsPerTask: Int,
    val apps: List<BenchmarkAppRow>,
    val coldStartWinnerPkg: String?,
    val ttfrWinnerPkg: String?,
    val toolWinnerPkg: String?
)

object BenchmarkReportUiParser {

    fun parseV2Json(rawJson: String): Result<BenchmarkDashboardState> = runCatching {
        val root = JSONObject(rawJson)
        require(root.optString("schema") == "musa.fair_benchmark.v2") {
            "مخطط التقرير غير مدعوم (المطلوب musa.fair_benchmark.v2)."
        }
        val dev = root.getJSONObject("device")
        val appsArr = root.getJSONArray("apps")
        val rows = buildList {
            for (i in 0 until appsArr.length()) {
                val a = appsArr.getJSONObject(i)
                val pkg = a.getString("package")
                val cold = a.optJSONObject("cold_start")
                val ttfr = a.optJSONObject("ttfr")
                val tool = a.optJSONObject("tool_execution")
                add(
                    BenchmarkAppRow(
                        packageName = pkg,
                        displayName = a.optString("display_name", pkg).ifBlank { pkg },
                        installed = a.optBoolean("installed", true),
                        coldStartP50Ms = cold?.optDouble("p50_ms")?.takeIf { !it.isNaN() },
                        coldStartP95Ms = cold?.optDouble("p95_ms")?.takeIf { !it.isNaN() },
                        ttfrP50Ms = ttfr?.optDouble("p50_ms")?.takeIf { !it.isNaN() },
                        toolExecP50Ms = tool?.optDouble("p50_ms")?.takeIf { !it.isNaN() },
                        idlePssMb = if (a.isNull("idle_pss_mb")) null else a.optDouble("idle_pss_mb").takeIf { !it.isNaN() },
                        jankyPercent = if (a.isNull("janky_frame_percent")) null else a.optDouble("janky_frame_percent").takeIf { !it.isNaN() },
                        apkSizeMb = if (a.isNull("apk_size_mb")) null else a.optDouble("apk_size_mb").takeIf { !it.isNaN() }
                    )
                )
            }
        }
        val cmp = root.optJSONObject("fair_comparison")
        BenchmarkDashboardState(
            deviceLabel = dev.optString("label", "جهاز غير محدد"),
            androidVersion = dev.optString("android_version", "-"),
            generatedAt = root.optString("generated_at", "-"),
            runsPerTask = root.optInt("runs_per_task", 0),
            apps = rows,
            coldStartWinnerPkg = cmp?.optJSONObject("cold_start_p50_winner")?.optString("package"),
            ttfrWinnerPkg = cmp?.optJSONObject("ttfr_p50_winner")?.optString("package"),
            toolWinnerPkg = cmp?.optJSONObject("tool_exec_p50_winner")?.optString("package")
        )
    }
}

@Composable
fun MusaBenchmarkComparisonDashboard(
    state: BenchmarkDashboardState?,
    onRunLocalSelfBenchmark: () -> Unit,
    onExportReport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccentColor.current

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MusaColors.Obsidian)
            .testTag("musa-benchmark-dashboard"),
        contentPadding = PaddingValues(
            start = 14.dp,
            end = 14.dp,
            top = 12.dp,
            bottom = MusaLiquidDesignTokens.BottomDockClearance
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            MusaLiquidGlassPanel(
                level = GlassElevationLevel.FLOATING_HUD,
                isHighlighted = true,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "لوحة المقارنة الرقمية العادلة (موسى AI مقابل MIKA وDSH-GO)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MusaColors.TextPrimaryDark
                    )
                    Text(
                        text = if (state != null) {
                            "الجهاز: ${state.deviceLabel} (Android ${state.androidVersion}) • الجولات: ${state.runsPerTask}"
                        } else {
                            "لم يُستورَد تقرير جهاز حقيقي بعد — شغّل الفحص الذاتي أو scripts/run_fair_benchmark.sh."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaColors.TextSecondaryDark,
                        modifier = Modifier.testTag("benchmark-device-meta")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onRunLocalSelfBenchmark,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = MusaLiquidDesignTokens.MinTouchTarget)
                                .testTag("benchmark-run-self-btn")
                        ) {
                            Text("فحص محلي الآن", color = Color(0xFFF8FAFC))
                        }
                        Button(
                            onClick = onExportReport,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E)),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = MusaLiquidDesignTokens.MinTouchTarget)
                                .testTag("benchmark-export-btn")
                        ) {
                            Text("تصدير JSON", color = Color(0xFFF8FAFC))
                        }
                    }
                }
            }
        }

        if (state != null) {
            val maxCold = state.apps.mapNotNull { it.coldStartP50Ms }.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
            val maxTtfr = state.apps.mapNotNull { it.ttfrP50Ms }.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
            val maxTool = state.apps.mapNotNull { it.toolExecP50Ms }.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0

            items(state.apps, key = { it.packageName }) { row ->
                val isMusa = row.packageName == "com.musa.ai"
                val winsCold = state.coldStartWinnerPkg == row.packageName
                val winsTtfr = state.ttfrWinnerPkg == row.packageName
                val winsTool = state.toolWinnerPkg == row.packageName

                MusaLiquidGlassPanel(
                    level = GlassElevationLevel.BASE_CARD,
                    isHighlighted = isMusa,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("benchmark-app-card-${row.packageName}")
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = row.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isMusa) accent else MusaColors.TextPrimaryDark,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (!row.installed) "غير مثبّت" else buildWinnerTag(winsCold, winsTtfr, winsTool),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (winsCold || winsTtfr || winsTool) MusaColors.Success else MusaColors.TextSecondaryDark
                            )
                        }

                        MusaSpecularDivider()

                        MetricBarRow(
                            labelAr = "الإقلاع البارد p50",
                            valueMs = row.coldStartP50Ms,
                            maxMs = maxCold,
                            barColor = if (winsCold) MusaColors.Success else accent
                        )
                        MetricBarRow(
                            labelAr = "زمن أول رد TTFR p50",
                            valueMs = row.ttfrP50Ms,
                            maxMs = maxTtfr,
                            barColor = if (winsTtfr) MusaColors.Success else accent
                        )
                        MetricBarRow(
                            labelAr = "تنفيذ الأدوات p50",
                            valueMs = row.toolExecP50Ms,
                            maxMs = maxTool,
                            barColor = if (winsTool) MusaColors.Success else accent
                        )

                        val pssStr = row.idlePssMb?.let { "${it}MB" } ?: "غير متاح"
                        val jankStr = row.jankyPercent?.let { "${it}%" } ?: "غير متاح"
                        val apkStr = row.apkSizeMb?.let { "${it}MB" } ?: "غير متاح"
                        Text(
                            text = "الذاكرة PSS: $pssStr • الإطارات المتعثرة: $jankStr • الحجم: $apkStr",
                            style = MaterialTheme.typography.labelSmall,
                            color = MusaColors.TextSecondaryDark
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricBarRow(
    labelAr: String,
    valueMs: Double?,
    maxMs: Double,
    barColor: Color
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = labelAr, style = MaterialTheme.typography.labelSmall, color = MusaColors.TextSecondaryDark)
            Text(
                text = valueMs?.let { "${"%.1f".format(it)} ms" } ?: "غير مكشوف",
                style = MaterialTheme.typography.labelSmall,
                color = MusaColors.TextPrimaryDark
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xFF0A111F))
        ) {
            if (valueMs != null) {
                val fraction = (valueMs / maxMs).toFloat().coerceIn(0.06f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .height(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(barColor)
                )
            }
        }
    }
}

private fun buildWinnerTag(cold: Boolean, ttfr: Boolean, tool: Boolean): String {
    val wins = buildList {
        if (cold) add("الأسرع إقلاعًا")
        if (ttfr) add("الأسرع ردًا")
        if (tool) add("الأسرع أدوات")
    }
    return if (wins.isEmpty()) "قياسي" else wins.joinToString(" • ")
}