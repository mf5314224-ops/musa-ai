package com.musa.ai.ui.benchmark

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.GlassElevationLevel
import com.musa.ai.ui.theme.MusaColors
import com.musa.ai.ui.theme.MusaLiquidDesignTokens
import com.musa.ai.ui.theme.MusaLiquidGlassPanel

@Composable
fun MusaBenchmarkRoute(
    store: BenchmarkDashboardStore,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiModel by store.uiState.collectAsState()

    LaunchedEffect(store) {
        if (uiModel.dashboardState == null) {
            store.loadLatestFromDefaultDirectory()
        }
    }

    val importJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                store.importFromInputStream(
                    inputStream = stream,
                    sourceLabelAr = "مستورَد: ${uri.lastPathSegment ?: "report.json"}"
                )
            }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                store.exportCurrentJson(out)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MusaColors.Obsidian)
            .statusBarsPadding()
            .testTag("musa-benchmark-route")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onNavigateBack,
                modifier = Modifier
                    .defaultMinSize(minHeight = MusaLiquidDesignTokens.MinTouchTarget)
                    .testTag("benchmark-back-btn")
                    .semantics { contentDescription = "العودة إلى الشاشة الرئيسية" }
            ) {
                Text("رجوع", color = MusaColors.TextPrimaryDark)
            }

            Text(
                text = uiModel.sourceLabelAr,
                style = MaterialTheme.typography.labelSmall,
                color = MusaColors.TextSecondaryDark,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("benchmark-source-label")
            )

            Button(
                onClick = { importJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D4ED8)),
                modifier = Modifier
                    .defaultMinSize(minHeight = MusaLiquidDesignTokens.MinTouchTarget)
                    .testTag("benchmark-import-json-btn")
                    .semantics { contentDescription = "استيراد ملف JSON لتقرير المقارنة" }
            ) {
                Text("استيراد JSON", color = Color(0xFFF8FAFC))
            }
        }

        uiModel.errorMessageAr?.let { err ->
            MusaLiquidGlassPanel(
                level = GlassElevationLevel.BASE_CARD,
                isDanger = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .testTag("benchmark-error-banner")
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaColors.Error,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        MusaBenchmarkComparisonDashboard(
            state = uiModel.dashboardState,
            onRunLocalSelfBenchmark = {
                store.runLocalSelfBenchmark(
                    deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                    androidVersion = Build.VERSION.RELEASE ?: "unknown"
                )
            },
            onExportReport = {
                if (uiModel.rawJson == null) {
                    store.runLocalSelfBenchmark(
                        deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        androidVersion = Build.VERSION.RELEASE ?: "unknown"
                    )
                }
                exportJsonLauncher.launch("musa_fair_benchmark_export.json")
            },
            modifier = Modifier.weight(1f)
        )
    }
}