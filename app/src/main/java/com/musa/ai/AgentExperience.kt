package com.musa.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Original Musa agent-experience components (batch 2).
 * Ideas only: queue/interrupt, collapsed process, adaptive layout,
 * share card, control tiers, OEM background guidance. No external code.
 */

data class QueuedMessage(val id: Long, val text: String)

@Composable
fun QueueInterruptBar(
    queued: List<QueuedMessage>,
    isGenerating: Boolean,
    onSendNow: (QueuedMessage) -> Unit,
    onRemove: (QueuedMessage) -> Unit,
    onInterrupt: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!isGenerating && queued.isEmpty()) return
    Surface(modifier = modifier.fillMaxWidth(), tonalElevation = 2.dp) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (isGenerating) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "موسى شغال… تقدر تبعت رسالة وتتحط في الانتظار",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = onInterrupt) { Text("إيقاف ومقاطعة") }
                }
            }
            queued.forEach { item ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                ) {
                    Text(
                        item.text,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { onSendNow(item) }) { Text("ابعت دلوقتي") }
                    TextButton(onClick = { onRemove(item) }) { Text("حذف") }
                }
            }
        }
    }
}

data class ProcessStep(val label: String, val done: Boolean, val failed: Boolean = false)

@Composable
fun CollapsedProcessRow(
    title: String,
    steps: List<ProcessStep>,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val doneCount = steps.count { it.done }
    Card(
        modifier = modifier.fillMaxWidth().clickable { expanded = !expanded },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text("$doneCount/${steps.size}", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (expanded) "طي" else "التفاصيل", style = MaterialTheme.typography.labelMedium)
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(8.dp))
                steps.forEach { step ->
                    val mark = when {
                        step.failed -> "✕"
                        step.done -> "✓"
                        else -> "•"
                    }
                    Text("$mark  ${step.label}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun AdaptiveSidebarLayout(
    sidebar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        if (maxWidth >= 840.dp) {
            Row(modifier = Modifier.fillMaxSize()) {
                Surface(
                    modifier = Modifier.width(320.dp).fillMaxHeight(),
                    tonalElevation = 1.dp
                ) { sidebar() }
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(modifier = Modifier.widthIn(max = 860.dp).fillMaxSize()) { content() }
                }
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) { content() }
        }
    }
}

fun buildShareCardText(title: String, body: String): String =
    "موسى AI\n$title\n\n$body"

fun shareText(context: Context, title: String, body: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, buildShareCardText(title, body))
    }
    context.startActivity(Intent.createChooser(intent, "مشاركة"))
}

@Composable
fun ShareCard(title: String, body: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, maxLines = 6,
                overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(10.dp))
            Button(onClick = { shareText(context, title, body) }) { Text("مشاركة") }
        }
    }
}

@Composable
fun ControlTiersCard(
    selected: PhoneControlTier,
    onSelect: (PhoneControlTier) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("مستوى تأكيد التحكم في الهاتف",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "الإيقاف الفوري شغال دايمًا مهما كان المستوى. تسجيل الدخول والدفع دايمًا بإيدك.",
                style = MaterialTheme.typography.bodySmall
            )
            PhoneControlTier.entries.forEach { tier ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { onSelect(tier) }
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(selected = tier == selected, onClick = { onSelect(tier) })
                    Text(tier.labelAr, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

fun openBatterySettings(context: Context) {
    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    runCatching { context.startActivity(intent) }
}

fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:" + context.packageName)
    )
    runCatching { context.startActivity(intent) }
}

@Composable
fun HonorBackgroundGuidanceCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Card(modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("عشان موسى ميتقفلش في الخلفية (Honor)",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                "1) البطارية: اسمح لموسى يشتغل من غير قيود.\n" +
                    "2) تشغيل التطبيقات: خليه يدوي وفعّل التشغيل التلقائي والثانوي والخلفية.\n" +
                    "3) اقفل موسى في شاشة التطبيقات الأخيرة عشان النظام ميمسحوش.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row {
                Button(onClick = { openBatterySettings(context) }) { Text("إعدادات البطارية") }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = { openAppDetailsSettings(context) }) {
                    Text("إعدادات التطبيق")
                }
            }
        }
    }
}
