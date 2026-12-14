package com.musa.ai

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import com.musa.ai.control.ApprovalTierGate
import com.musa.ai.control.ControlTiers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Round 7 — Agents screen (التطبيقات الحاضنة).
 *
 * File-channel only, per AGENTS_SCREEN_SPEC.md: the app holds NO token
 * and NO API key. It reads presence from
 * /sdcard/MusaAI/agents/all.json (published every 30 s by
 * agents_status.sh on the phone) and writes plain files the phone-side
 * watchdog / dispatcher consume:
 *   orders/order-<ts>.json   — a natural-language order from Mahmoud
 *   approvals/<id>.verdict   — "approved" / "rejected"
 *   STOP                     — emergency stop for every agent
 *   results/ files            — read-only evidence written back by agents
 *
 * Honest limits (spec §5): presence older than 2 minutes is shown as
 * "unknown", never as live truth; orders land within ~60 s (file poll
 * cycle on the phone), not instantly.
 *
 * Storage note: /sdcard/MusaAI is outside the app sandbox, so on
 * Android 11+ the app needs "All files access"
 * (MANAGE_EXTERNAL_STORAGE). Without it this screen shows a notice and
 * a button to the system settings page instead of fake data.
 */

private val AgentsDir: File
    get() = File(Environment.getExternalStorageDirectory(), "MusaAI/agents")

private data class AgentPresence(
    val app: String,
    val alive: Boolean,
    val since: String,
    val lastSeen: String,
    val lastLog: String
)

private data class PendingApproval(
    val id: String,
    val agent: String,
    val command: String,
    val reason: String,
    val capability: String = "",
    val tier: String = ""
)

private data class AgentTask(
    val id: String,
    val target: String,
    val text: String,
    val stopped: Boolean
)

private data class AgentsSnapshot(
    val updated: String = "",
    val agents: List<AgentPresence> = emptyList(),
    val approvals: List<PendingApproval> = emptyList(),
    val tasks: List<AgentTask> = emptyList(),
    val latestResultName: String = "",
    val latestResultText: String = "",
    val stopActive: Boolean = false,
    val readable: Boolean = false
)

/** Arabic display names for the known incubating agents. */
private fun agentDisplayName(app: String): String = when (app) {
    "gemini" -> "جيميناي"
    "glm" -> "GLM"
    "openrouter" -> "OpenRouter"
    "grok" -> "جروك"
    "dispatch" -> "الموزّع"
    "watchdog" -> "الحارس"
    "hamo-watch" -> "مراقب Hamo"
    "hamo-measure" -> "قياس Hamo"
    "status" -> "ناشر الحالة"
    "instinct" -> "مشرف (Instinct)"
    "muse" -> "موسى (Muse)"
    else -> app
}

/** Order targets Mahmoud can pick; "auto" = coordinator routes it. */
private val OrderTargets = listOf(
    "auto" to "تلقائي",
    "coordinator" to "المنسّق",
    "gemini" to "جيميناي",
    "glm" to "GLM",
    "openrouter" to "OpenRouter",
    "grok" to "جروك",
    "instinct" to "مشرف",
    "muse" to "موسى"
)

private fun hasAllFilesAccess(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
        Environment.isExternalStorageManager()

/** True when the presence file is older than the spec's 2-minute limit. */
private fun isStale(updated: String): Boolean {
    if (updated.isBlank()) return true
    val parsed = try {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).parse(updated)
    } catch (e: Exception) {
        null
    } ?: return true
    return System.currentTimeMillis() - parsed.time > 2 * 60 * 1000L
}

private fun readSnapshot(): AgentsSnapshot {
    val dir = AgentsDir
    if (!dir.isDirectory) return AgentsSnapshot(readable = false)
    var updated = ""
    val agents = mutableListOf<AgentPresence>()
    try {
        val all = File(dir, "all.json")
        if (all.isFile) {
            val root = JSONObject(all.readText())
            updated = root.optString("updated")
            val apps = root.optJSONArray("apps")
            if (apps != null) {
                for (i in 0 until apps.length()) {
                    val a = apps.optJSONObject(i) ?: continue
                    agents += AgentPresence(
                        app = a.optString("app"),
                        alive = a.optBoolean("alive"),
                        since = a.optString("since"),
                        lastSeen = a.optString("last_seen"),
                        lastLog = a.optString("last_log")
                    )
                }
            }
        }
    } catch (e: Exception) {
        // Corrupt/partial JSON while the publisher rewrites it: show the
        // last good shape (empty) rather than crash; next poll recovers.
    }
    val approvals = mutableListOf<PendingApproval>()
    try {
        File(dir, "approvals").listFiles { f -> f.name.endsWith(".json") }
            ?.sortedBy { it.name }
            ?.forEach { f ->
                val id = f.name.removeSuffix(".json")
                if (File(f.parentFile, "$id.verdict").exists()) return@forEach
                try {
                    val o = JSONObject(f.readText())
                    approvals += PendingApproval(
                        id = id,
                        agent = o.optString("agent"),
                        command = o.optString("command"),
                        reason = o.optString("reason"),
                        capability = o.optString("capability"),
                        tier = o.optString("tier")
                    )
                } catch (e: Exception) {
                    approvals += PendingApproval(id, "", f.readText().take(300), "")
                }
            }
    } catch (e: Exception) {
        // No approvals dir yet — normal.
    }
    var resultName = ""
    var resultText = ""
    try {
        val latest = File(dir, "results").listFiles { f -> f.isFile }
            ?.maxByOrNull { it.lastModified() }
        if (latest != null) {
            resultName = latest.name
            resultText = latest.readText().take(2000)
        }
    } catch (e: Exception) {
        // No results dir yet — normal.
    }
    val tasks = mutableListOf<AgentTask>()
    try {
        File(dir, "orders").listFiles { f -> f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(20)
            ?.forEach { f ->
                val id = f.name.removeSuffix(".json")
                try {
                    val o = JSONObject(f.readText())
                    tasks += AgentTask(
                        id = o.optString("id", id),
                        target = o.optString("target"),
                        text = o.optString("text").take(200),
                        stopped = File(dir, "stops/$id.stop").exists()
                    )
                } catch (e: Exception) {
                    tasks += AgentTask(id, "", f.readText().take(200),
                        File(dir, "stops/$id.stop").exists())
                }
            }
    } catch (e: Exception) {
        // No orders dir yet — normal.
    }
    return AgentsSnapshot(
        updated = updated,
        agents = agents,
        approvals = approvals,
        tasks = tasks,
        latestResultName = resultName,
        latestResultText = resultText,
        stopActive = File(dir, "STOP").exists(),
        readable = true
    )
}

private fun writeOrder(target: String, council: Boolean, text: String): Boolean =
    AgentOrderChannel.writeOrder(target, council, text, source = "typed")

private fun writeVerdict(id: String, approved: Boolean): Boolean {
    return try {
        val dir = File(AgentsDir, "approvals").apply { mkdirs() }
        File(dir, "$id.verdict").writeText(if (approved) "approved" else "rejected")
        true
    } catch (e: Exception) {
        false
    }
}

private fun setTaskStop(id: String, active: Boolean): Boolean {
    return try {
        val dir = File(AgentsDir, "stops").apply { mkdirs() }
        val stop = File(dir, "$id.stop")
        if (active) stop.writeText("stop\n") else stop.delete()
        true
    } catch (e: Exception) {
        false
    }
}

private fun setStop(active: Boolean): Boolean {
    return try {
        AgentsDir.mkdirs()
        val stop = File(AgentsDir, "STOP")
        if (active) stop.writeText("stop\n") else stop.delete()
        true
    } catch (e: Exception) {
        false
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AgentsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(AgentsSnapshot()) }
    var orderText by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("auto") }
    var council by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var confirmStop by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableStateOf(0) }

    // Poll presence every 15 s (publisher writes every 30 s) + on demand.
    LaunchedEffect(refreshTick) {
        while (true) {
            snapshot = withContext(Dispatchers.IO) { readSnapshot() }
            delay(15_000)
        }
    }

    val stale = isStale(snapshot.updated)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
            }
            Text(
                "الوكلاء الحاضنة",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { refreshTick++ }) {
                Icon(Icons.Filled.Refresh, contentDescription = "تحديث")
            }
        }
        Text(
            "كل الوكلاء من صندوق واحد: اكتب مهمة أو سؤالاً، وهم ينفذون أو يجيبون.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))

        if (!hasAllFilesAccess()) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        "التطبيق محتاج إذن الوصول لكل الملفات عشان يقرأ حالة " +
                            "الوكلاء ويكتب الأوامر في MusaAI/agents.",
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = {
                        try {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + context.packageName)
                                )
                            )
                        } catch (e: Exception) {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            )
                        }
                    }) { Text("فتح إعدادات الإذن") }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (snapshot.stopActive) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        "الإيقاف الطارئ مفعّل — الوكلاء متوقفون.",
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { setStop(false) }
                            notice = if (ok) "تم إلغاء الإيقاف، الوكلاء يرجعون خلال دقيقة."
                            else "تعذر إلغاء الإيقاف."
                            refreshTick++
                        }
                    }) { Text("إلغاء الإيقاف وتشغيل الوكلاء") }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // ---- Order box -------------------------------------------------
        Text("أمر أو سؤال جديد", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = orderText,
            onValueChange = { orderText = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("مثال: اسأل جروك عن البطارية") },
            minLines = 2
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OrderTargets.forEach { (id, label) ->
                FilterChip(
                    selected = target == id,
                    onClick = { target = id },
                    label = { Text(label) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !council,
                onClick = { council = false },
                label = { Text("تنفيذ مباشر") }
            )
            FilterChip(
                selected = council,
                onClick = { council = true },
                label = { Text("مجلس (تخطيط أولاً)") }
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                val text = orderText.trim()
                if (text.isEmpty()) {
                    notice = "اكتب الأمر أولاً."
                    return@Button
                }
                scope.launch {
                    val ok = withContext(Dispatchers.IO) {
                        writeOrder(target, council, text)
                    }
                    notice = if (ok) {
                        orderText = ""
                        "تم إرسال الأمر. يصل للوكيل خلال دقيقة تقريباً."
                    } else {
                        "تعذر كتابة الأمر — تحقق من إذن الملفات."
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("إرسال الأمر") }
        if (notice.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(notice, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
        }
        // ---- MIKA + DSH-GO merged capabilities (clean-room cores) ----
        MikaDshSection(orderText)
        Spacer(Modifier.height(16.dp))

        // ---- Pending approvals -----------------------------------------
        if (snapshot.approvals.isNotEmpty()) {
            Text(
                "قرارات تنتظر موافقتك",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
            Spacer(Modifier.height(6.dp))
            snapshot.approvals.forEach { approval ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(Modifier.padding(12.dp)) {
                        if (approval.agent.isNotBlank()) {
                            Text(
                                "من: " + agentDisplayName(approval.agent),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(approval.command, fontSize = 14.sp)
                        if (approval.reason.isNotBlank()) {
                            Text(
                                approval.reason,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val tierDecision = ApprovalTierGate.decide(
                            currentTier = ControlTiers.currentTier(context),
                            declaredCapability = approval.capability,
                            declaredTier = approval.tier,
                            command = approval.command
                        )
                        Text(
                            tierDecision.reasonAr,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        if (snapshot.stopActive) {
                            SaysWhyGray(
                                title = "الموافقة موقوفة دلوقتي",
                                reason = "الإيقاف الطارئ مفعّل — ألغه الأول عشان الوكلاء يشتغلوا."
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        // Safety trio: approving needs a deliberate slide AND
                        // a tier that allows the capability (round 10).
                        // Rejecting stays one tap (safe direction).
                        if (!tierDecision.allowed) {
                            SaysWhyGray(
                                title = "الموافقة مقفولة بالمستوى",
                                reason = tierDecision.reasonAr
                            )
                            Spacer(Modifier.height(6.dp))
                        } else SlideToConfirm(
                            text = "اسحب للموافقة على التنفيذ",
                            onConfirmed = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        writeVerdict(approval.id, true)
                                    }
                                    refreshTick++
                                }
                            }
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        writeVerdict(approval.id, false)
                                    }
                                    refreshTick++
                                }
                            }) { Text("رفض") }
                            InstantCopyButton(textToCopy = approval.command, label = "نسخ الأمر")
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // ---- Tasks with per-task stop ------------------------------------
        if (snapshot.tasks.isNotEmpty()) {
            Text("المهام", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            snapshot.tasks.forEach { task ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(task.id, fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (task.text.isNotBlank()) Text(task.text, fontSize = 14.sp)
                        Spacer(Modifier.height(8.dp))
                        if (task.stopped) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("متوقفة", color = MaterialTheme.colorScheme.error)
                                OutlinedButton(onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            setTaskStop(task.id, false)
                                        }
                                        refreshTick++
                                    }
                                }) { Text("استئناف") }
                            }
                        } else {
                            OutlinedButton(onClick = {
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) {
                                        setTaskStop(task.id, true)
                                    }
                                    notice = if (ok) "تم إيقاف المهمة."
                                    else "تعذر إيقاف المهمة."
                                    refreshTick++
                                }
                            }) { Text("إيقاف هذه المهمة") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // ---- Presence ----------------------------------------------------
        Text("حالة الوكلاء", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Spacer(Modifier.height(6.dp))
        when {
            !snapshot.readable || snapshot.agents.isEmpty() -> Text(
                "لا توجد بيانات حالة بعد. تأكد أن Termux يعمل وأن ناشر " +
                    "الحالة يكتب في MusaAI/agents.",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            stale -> Text(
                "الحالة غير معروفة (الهاتف نائم أو Termux مغلق) — آخر " +
                    "تحديث: " + snapshot.updated,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.error
            )
            else -> Text(
                "آخر تحديث: " + snapshot.updated,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(6.dp))
        snapshot.agents.forEach { agent ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Spacer(
                            Modifier
                                .size(10.dp)
                                .background(
                                    when {
                                        stale -> Color.Gray
                                        agent.alive -> MusaOnDeviceGreen
                                        else -> MaterialTheme.colorScheme.error
                                    },
                                    CircleShape
                                )
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            agentDisplayName(agent.app),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                stale -> "غير معروف"
                                agent.alive -> "شغال"
                                else -> "واقع"
                            },
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (agent.since.isNotBlank()) {
                        Text(
                            "منذ: " + agent.since,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (agent.lastLog.isNotBlank()) {
                        Text(
                            agent.lastLog,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // ---- Latest result / evidence ------------------------------------
        if (snapshot.latestResultText.isNotBlank()) {
            Text("آخر نتيجة من الوكلاء — " + AgentEvidence.label(true, snapshot.latestResultText), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        snapshot.latestResultName,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(snapshot.latestResultText, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // ---- Emergency stop ----------------------------------------------
        if (!snapshot.stopActive) {
            Button(
                onClick = { confirmStop = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.fillMaxWidth()
            ) { Text("إيقاف طارئ — أوقف كل الوكلاء") }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("إيقاف كل الوكلاء؟") },
            text = {
                Text(
                    "سيُكتب ملف STOP والحارس سيوقف جلسات الوكلاء خلال " +
                        "دقيقة. تقدر تلغي الإيقاف من نفس الشاشة."
                )
            },
            confirmButton = {
                // Safety trio: stopping every agent needs press-and-hold.
                HoldToFillButton(
                    text = "اضغط مطولاً — أوقف الكل",
                    modifier = Modifier.width(220.dp),
                    onConfirmed = {
                        confirmStop = false
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { setStop(true) }
                            notice = if (ok) "تم تفعيل الإيقاف الطارئ."
                            else "تعذر تفعيل الإيقاف."
                            refreshTick++
                        }
                    }
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text("إلغاء") }
            }
        )
    }
}
