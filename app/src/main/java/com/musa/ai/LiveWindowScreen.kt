package com.musa.ai

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.io.File

/**
 * Live window (phase 1): shows the agent's current screen from the
 * accessibility bridge files (/sdcard/MusaAI/agents/a11y-tree.json +
 * screenshot.png when present), refreshed every 2s, with emergency STOP.
 * Phase 2 (virtual display + true PiP stream) needs shell/Shizuku
 * privileges to launch apps onto a VirtualDisplay — see INTEGRATION_NOTES.
 */
@Composable
fun LiveWindowScreen(
    onBack: () -> Unit,
    onMinimise: () -> Unit = {},
) {
    var treeText by remember { mutableStateOf("بانتظار شجرة العناصر…") }
    var shotPath by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            val dir = File("/sdcard/MusaAI/agents")
            val tree = File(dir, "a11y-tree.json")
            treeText = if (tree.exists()) tree.readText().take(4000)
                       else "لا توجد شجرة عناصر بعد — فعّل خدمة الإتاحة وابدأ مهمة وكيل."
            val shot = File(dir, "screenshot.png")
            shotPath = if (shot.exists()) shot.absolutePath else null
            tick++
            delay(2000)
        }
    }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("النافذة الحية", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onMinimise) { Text("تصغير") }
            TextButton(onClick = onBack) { Text("رجوع") }
        }
        Text("ما يراه الوكيل الآن على الشاشة (يتحدث كل ثانيتين).")
        Spacer(Modifier.height(12.dp))
        key(tick) {
            shotPath?.let { p ->
                val bmp = remember(p, tick) { BitmapFactory.decodeFile(p) }
                bmp?.let { Image(it.asImageBitmap(), contentDescription = "شاشة الوكيل", Modifier.fillMaxWidth()) }
            }
        }
        Spacer(Modifier.height(12.dp))
        Card(Modifier.fillMaxWidth()) {
            Text(treeText, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(16.dp))
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("الاستلام اليدوي", style = MaterialTheme.typography.titleMedium)
                Text("تسجيل الدخول والتحقق والدفع دايماً بإيدك أنت — الوكيل بيقف ويستناك. دوس إيقاف طارئ في أي لحظة.")
                Text("صورة داخل صورة (PiP) والبث الفيديو الكامل: المرحلة الجاية بعد ربط Shizuku.", style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                runCatching { File("/sdcard/MusaAI/agents/STOP").writeText("stop") }
            },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth()
        ) { Text("إيقاف طارئ للوكلاء") }
    }
}
