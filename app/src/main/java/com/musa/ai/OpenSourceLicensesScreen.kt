package com.musa.ai

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.components.BlueprintGlassCard
import com.musa.ai.ui.components.blueprintGrid
import com.musa.ai.ui.theme.MusaColors

/**
 * Gemini gap-closure f15 (block 28): OpenSourceLicensesScreen.
 *
 * Adaptations vs Gemini verbatim (nonexistent refs -> real equivalents):
 * - package com.musa.ai.ui.settings -> flat com.musa.ai (like SettingsScreen
 *   and the other staged screens).
 * - LiquidGlassSurface(tier/shape/isHighlighted) / LiquidGlassIconButton /
 *   LiquidGlassTier do not exist; real surface is BlueprintGlassCard
 *   (ui/components/BlueprintGlass.kt, LiquidGlassSurface there is a plain
 *   alias with a different signature) + blueprintGrid background, and plain
 *   Material3 IconButton like SettingsScreen's back button.
 * - LocalAccentColor / MusaColors.TextPrimary / TextSecondary do not exist
 *   -> MusaColors.AccentIndigo / TextPrimaryDark / TextSecondaryDark
 *   (ui/theme/Color.kt).
 * - Icons.AutoMirrored.Rounded.* / Rounded.* -> Icons.Filled.* (the style
 *   SettingsScreen uses; material-icons-extended is already a dependency).
 * - BuildConfig.VERSION_NAME -> versionName parameter (staged gradle has no
 *   buildConfig=true; SettingsScreen already reads the real versionName).
 * - No third-party app names in the UI (standing rule): Gemini's entry
 *   titles/summaries naming upstream apps are genericised here; the named
 *   attribution lives only in THIRD_PARTY_NOTICES.md / assets/licenses.
 * - Own BackHandler so system Back returns to Settings, not to chat
 *   (SettingsScreen's BackHandler is composed underneath this screen).
 */

data class LicenseNoticeEntry(
    val id: String,
    val title: String,
    val licenseBadge: String,
    val summaryAr: String,
    val legalText: String
)

object MusaLicenseCatalog {
    val entries: List<LicenseNoticeEntry> = listOf(
        LicenseNoticeEntry(
            id = "third_party_apache2",
            title = "إسناد مفاهيم طرف ثالث",
            licenseBadge = "Apache-2.0",
            summaryAr = "تنفيذ أصيل بـ Kotlin/Compose لأفكار وكيل موبايل مع احترام ترخيص Apache-2.0 ودون استخدام أي اسم أو شعار خارجي في واجهة التطبيق. التفاصيل في ملف الإشعارات.",
            legalText = "Licensed under the Apache License, Version 2.0 (the \"License\"); you may not use this file except in compliance with the License. http://www.apache.org/licenses/LICENSE-2.0"
        ),
        LicenseNoticeEntry(
            id = "cleanroom_mit",
            title = "حدود Clean-Room وعقود MIT",
            licenseBadge = "Clean-Room + MIT",
            summaryAr = "فصل تام: صفر كود منسوخ من أي تطبيق بترخيص AGPL-3.0 وصفر شعارات أو أصول طرف ثالث. عقود SDK والبروتوكول البعيد تتبع معيار MIT.",
            legalText = "Permission is hereby granted, free of charge, to any person obtaining a copy of the MIT-licensed SDK/protocol components, to deal in the Software without restriction, subject to retaining this copyright and permission notice."
        ),
        LicenseNoticeEntry(
            id = "shizuku_mit",
            title = "Shizuku API & Provider (13.1.5)",
            licenseBadge = "MIT",
            summaryAr = "تكامل اختياري لفحوصات التشخيص للقراءة فقط؛ يعمل التطبيق كاملًا عند غيابه.",
            legalText = "Copyright (c) RikkaW — MIT License. Provided \"AS IS\" without warranty of any kind."
        ),
        LicenseNoticeEntry(
            id = "androidx_kotlin_haze_tess",
            title = "AndroidX • Kotlin • Haze • Tesseract4Android",
            licenseBadge = "Apache-2.0",
            summaryAr = "المكتبات الأساسية لـ Compose وRoom وWorkManager وCoroutines وHaze Blur وTesseract OCR.",
            legalText = "Licensed under the Apache License, Version 2.0. Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an \"AS IS\" BASIS."
        )
    )

    fun exportAllText(versionName: String = ""): String = buildString {
        appendLine("Musa AI ($versionName) — Open-Source Licenses & Notices")
        appendLine()
        entries.forEach { e ->
            appendLine("## ${e.title} [${e.licenseBadge}]")
            appendLine(e.summaryAr)
            appendLine(e.legalText)
            appendLine()
        }
    }
}

@Composable
fun OpenSourceLicensesScreen(
    onBack: () -> Unit,
    onCopyAllNotices: (String) -> Unit,
    modifier: Modifier = Modifier,
    versionName: String = ""
) {
    BackHandler { onBack() }
    Column(
        modifier = modifier
            .fillMaxSize()
            .blueprintGrid()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "العودة للإعدادات")
            }
            Text(
                "التراخيص مفتوحة المصدر",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = { onCopyAllNotices(MusaLicenseCatalog.exportAllText(versionName)) }
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = "نسخ جميع إشعارات التراخيص")
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(MusaLicenseCatalog.entries, key = { it.id }) { item ->
                var expanded by remember(item.id) { mutableStateOf(false) }
                BlueprintGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 56.dp)
                            .semantics { contentDescription = "${item.title} (${item.licenseBadge})" }
                            .clickable(role = Role.Button) { expanded = !expanded }
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                item.licenseBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MusaColors.AccentIndigo
                            )
                        }
                        Icon(
                            imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = MusaColors.TextSecondaryDark
                        )
                    }
                    Text(
                        text = item.summaryAr,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp)
                    )
                    AnimatedVisibility(visible = expanded) {
                        Text(
                            text = item.legalText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MusaColors.TextPrimaryDark,
                            modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}
