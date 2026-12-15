package com.musa.ai

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.musa.ai.data.AgentLedger
import com.musa.ai.runtime.PersistentOfflineQueueManager
import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.shizuku.ShizukuDiagnosticManager
import com.musa.ai.ui.components.RemoteHostTokenField
import com.musa.ai.ui.web.SecureWebSurface
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * MIKA + DSH-GO merge cores wired into the Agents screen.
 * Clean-room: no MIKA/DSH-GO code, name, logo or assets in the UI;
 * attribution lives in assets/licenses/MIKA-DSH-NOTICES.txt.
 * Every control below drives a real core in MikaDsh.kt — no dead buttons.
 * State persists via MikaDshStore (SharedPreferences) across restarts.
 * Channel approval is intentionally session-only (see MikaDshPersist).
 */

/**
 * Pure wiring helpers for the Gemini H009-H025 live cores (GeminiLive.kt).
 * No Android/org.json construction here, so they unit-test on the JVM.
 * The buttons below call the real client/sender/PiP activity — a failure
 * is shown honestly, never dressed up as success.
 */
object GeminiLiveWire {
    const val STATUS_COMMAND = "status"   // read-only: no approval needed
    const val TASK_COMMAND = "runTask"    // mutating: approval required

    /** Bare host -> https URL; explicit scheme kept; blank stays blank. */
    fun hostBaseUrl(addr: String): String {
        val a = addr.trim().trimEnd('/')
        return when {
            a.isEmpty() -> ""
            a.contains("://") -> a
            else -> "https://$a"
        }
    }

    /** Null = may send. Mirrors RemoteHostClient's own gates, checked early for UI. */
    fun hostGate(addr: String, order: String, approved: Boolean, mutating: Boolean): String? = when {
        addr.isBlank() -> "اكتب عنوان المضيف الأول"
        !McpRpc.urlAllowed(hostBaseUrl(addr)) -> "رابط المضيف غير آمن (HTTPS فقط، أو loopback للتطوير)"
        mutating && order.isBlank() -> "اكتب أمر الأول عشان تبعته للمضيف"
        mutating && !approved -> "الأمر المغيّر يحتاج موافقتك في الجلسة دي أولًا"
        mutating && TakeoverGate.needsHuman(order) -> "توقف: يحتاج محمود بنفسه"
        else -> null
    }

    /** One-line, redacted label for a streamed remote event. */
    fun eventLabel(e: RemoteProtocol.Event): String =
        "#${e.seq} ${e.channel}/${e.type}: ${ReplayExport.redact(e.data).take(120)}"

    fun pipFallbackLabel(): String =
        "PiP غير مدعوم هنا — الكبسولة العائمة هي البديل الصادق"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MikaDshSection(orderText: String) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(MikaDshStore.load(context)) }
    fun update(next: MikaDshState) {
        state = next
        MikaDshStore.save(context, next)
    }
    val skill = state.skill()
    val scheduled = state.scheduled()
    val capsule = state.capsule()
    // Session-only on purpose: never restored from storage.
    var channelApproved by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    // GeminiLive wiring: host approval is session-only like channel approval.
    var hostApproved by remember { mutableStateOf(false) }
    var hostBusy by remember { mutableStateOf(false) }
    var hostStatus by remember { mutableStateOf("") }
    var streamOn by remember { mutableStateOf(false) }
    var lastEvent by remember { mutableStateOf("") }
    // Gemini gap-closure f1/f4: durable Room queue replaces the in-memory
    // OfflineQueue. Mutating items park as NEEDS_REAPPROVAL on launch.
    val queueManager = remember {
        PersistentOfflineQueueManager(AgentLedger(context).offlineCommandDao())
    }
    var queueSize by remember { mutableStateOf(0) }
    var needsReapproval by remember { mutableStateOf(0) }
    var queuedItems by remember { mutableStateOf<List<com.musa.ai.data.OfflineCommandEntity>>(emptyList()) }
    // Gemini gap-closure f20/f21: token vault (Keystore AES-GCM via
    // SecureKeyStore); token reaches the client only as Bearer header.
    val tokenVault = remember { RemoteTokenVault(context) }
    var tokenSaved by remember { mutableStateOf(false) }
    val hostId = state.hostAddr.trim().ifBlank { "default" }
    LaunchedEffect(hostId) { tokenSaved = tokenVault.hasToken(hostId) }
    LaunchedEffect(queueManager) {
        queueManager.sanitizeOnAppLaunch()
        launch { queueManager.pendingCount.collect { queueSize = it } }
        launch {
            queueManager.queueItems.collect { items ->
                queuedItems = items
                needsReapproval = items.count { it.status == "NEEDS_REAPPROVAL" }
            }
        }
    }
    val scope = rememberCoroutineScope()
    val hostClient = remember(state.hostAddr, tokenSaved) {
        RemoteHostClient(
            GeminiLiveWire.hostBaseUrl(state.hostAddr),
            token = tokenVault.tokenForClient(hostId)
        )
    }
    DisposableEffect(hostClient) { onDispose { hostClient.stopStream() } }
    // Editing the address swaps the client (old stream stopped above);
    // don't keep claiming a stream is on for the new address.
    LaunchedEffect(state.hostAddr) { if (streamOn) streamOn = false }

    fun sendToHost(mutating: Boolean) {
        if (hostBusy) return
        GeminiLiveWire.hostGate(state.hostAddr, orderText, hostApproved, mutating)
            ?.let { hostStatus = it; return }
        hostBusy = true
        hostStatus = "بيتصل بالمضيف…"
        scope.launch {
            val command = if (mutating) GeminiLiveWire.TASK_COMMAND else GeminiLiveWire.STATUS_COMMAND
            val payload = if (mutating) JSONObject().put("order", orderText.trim()) else JSONObject()
            val result = hostClient.send(command, payload, approved = hostApproved)
            hostBusy = false
            result.fold(
                onSuccess = { hostStatus = "رد المضيف: ${ReplayExport.redact(it).take(200)}" },
                onFailure = { e ->
                    hostStatus = "فشل المضيف: ${tokenVault.redactIfPresent(hostId, e.message ?: "خطأ غير معروف")}"
                    // Durable queue (f4): same Idempotency-Key on retry;
                    // mutating never auto-resends, needs fresh approval.
                    val payloadJson = if (mutating)
                        JSONObject().put("order", orderText.trim()).toString() else "{}"
                    queueManager.enqueue(
                        hostId = hostId, sessionId = "agents-screen",
                        commandType = command, payloadJson = payloadJson,
                        isMutating = mutating,
                        approvalToken = if (mutating && hostApproved) "session-approved" else null,
                        idempotencyKey = RemoteProtocol.idempotencyKey()
                    ).onSuccess {
                        hostStatus += " — اتحفظ في الطابور الدائم لإعادة المحاولة"
                    }.onFailure { qe ->
                        hostStatus += " — الطابور رفض الحفظ: ${qe.message}"
                    }
                }
            )
        }
    }

    Spacer(Modifier.height(16.dp))
    Text("قدرات مدمجة", fontWeight = FontWeight.Bold, fontSize = 16.sp)
    Spacer(Modifier.height(6.dp))
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(12.dp)) {
            // Takeover gate on the live order text (login/OTP/payment = human).
            Text(TakeoverGate.label(orderText), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(
                Merge182.note(),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))

            // Learned skill: trusted only after 3 recorded successes.
            Text(
                "${skill.name}: نجاحات ${skill.successes} — " +
                    if (skill.trusted()) "موثوقة" else "لسه بتتعلم (محتاجة 3 نجاحات)",
                fontSize = 13.sp
            )
            OutlinedButton(onClick = { update(state.copy(skillSuccesses = skill.record(true).successes)) }) {
                Text("سجل نجاح المهارة")
            }
            Spacer(Modifier.height(10.dp))

            // Scheduled agent task (in-memory toggle; due-check is the core).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = scheduled.enabled,
                    onCheckedChange = { update(state.copy(scheduledEnabled = it)) }
                )
                Text(
                    "${scheduled.title} كل ${scheduled.everyMinutes} دقيقة" +
                        if (scheduled.due(state.scheduledLastRunMs, System.currentTimeMillis())) " — مستحقة دلوقتي" else "",
                    fontSize = 13.sp
                )
            }
            OutlinedButton(onClick = {
                update(state.copy(scheduledLastRunMs = System.currentTimeMillis()))
            }) { Text("سجل تشغيل المهمة دلوقتي") }
            Spacer(Modifier.height(10.dp))

            // Remote host switch target (validated before it can be used).
            OutlinedTextField(
                value = state.hostName,
                onValueChange = { update(state.copy(hostName = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("اسم المضيف البعيد") }, singleLine = true
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = state.hostAddr,
                onValueChange = { update(state.copy(hostAddr = it)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("العنوان (host)") }, singleLine = true
            )
            val host = RemoteHost(state.hostName.trim(), state.hostAddr.trim())
            Text(
                if (host.valid()) "جاهز للتبديل: ${host.label()}"
                else "اكتب الاسم والعنوان عشان يبقى المضيف صالح",
                fontSize = 13.sp
            )
            // Gemini gap-closure f21: masked token field, clears on save.
            RemoteHostTokenField(
                hasSavedToken = tokenSaved,
                onSaveToken = { raw ->
                    tokenVault.saveToken(hostId, raw); tokenSaved = true
                    hostStatus = "اتحفظ رمز المضيف مشفّرًا"
                },
                onDeleteToken = {
                    tokenVault.deleteToken(hostId); tokenSaved = false
                    hostStatus = "اتمسح رمز المضيف"
                }
            )
            // Live remote host (Gemini H009-H014): real SSE + POST client.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = hostApproved, onCheckedChange = { hostApproved = it })
                Text("أوافق على أوامر مغيّرة للمضيف في الجلسة دي", fontSize = 13.sp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { sendToHost(mutating = false) }, enabled = !hostBusy) {
                    Text("فحص المضيف")
                }
                OutlinedButton(onClick = { sendToHost(mutating = true) }, enabled = !hostBusy) {
                    Text("إرسال الأمر للمضيف")
                }
                OutlinedButton(onClick = {
                    if (streamOn) {
                        hostClient.stopStream(); streamOn = false
                        hostStatus = "اتوقف بث أحداث المضيف"
                    } else {
                        GeminiLiveWire.hostGate(state.hostAddr, "", approved = true, mutating = false)
                            ?.let { hostStatus = it }
                            ?: run {
                                streamOn = true
                                hostStatus = "بث أحداث المضيف شغال…"
                                hostClient.startStream(scope,
                                    onEvent = { e -> scope.launch { lastEvent = GeminiLiveWire.eventLabel(e) } },
                                    onError = { msg -> scope.launch { hostStatus = msg } })
                            }
                    }
                }) { Text(if (streamOn) "إيقاف البث" else "بدء بث الأحداث") }
            }
            if (queueSize > 0) {
                Text(
                    "الطابور الدائم: $queueSize أمر" +
                        if (needsReapproval > 0) " — منها $needsReapproval محتاج موافقة جديدة" else "",
                    fontSize = 12.sp
                )
                OutlinedButton(onClick = {
                    if (hostBusy) return@OutlinedButton
                    hostBusy = true
                    scope.launch {
                        var sent = 0
                        // Read-only flush is safe; mutating only with the
                        // session approval checkbox freshly checked (f4).
                        val sender: suspend (com.musa.ai.data.OfflineCommandEntity) -> Result<Unit> = { item ->
                            val payload = runCatching { JSONObject(item.payloadJson) }
                                .getOrElse { JSONObject().put("order", item.payloadJson) }
                            hostClient.send(item.commandType, payload,
                                approved = hostApproved,
                                idempotencyKey = item.idempotencyKey)
                                .map { }
                        }
                        queueManager.flushSafeReadOnly(hostId, sender)
                            .onSuccess { sent += it }
                        if (hostApproved) {
                            queuedItems
                                .filter { it.riskLevel == "MUTATING" && it.status != "SENT" }
                                .forEach { item ->
                                    queueManager.reapproveAndExecuteMutating(
                                        item.id, "session-approved", sender)
                                        .onSuccess { sent++ }
                                }
                        }
                        hostBusy = false
                        hostStatus = "الطابور: اتبعت $sent" +
                            if (!hostApproved && needsReapproval > 0)
                                " — المغيّرة مستنية موافقتك في الجلسة دي" else ""
                    }
                }, enabled = !hostBusy) { Text("إعادة إرسال الطابور ($queueSize)") }
            }
            if (hostStatus.isNotEmpty()) Text(hostStatus, fontSize = 13.sp)
            if (lastEvent.isNotEmpty()) Text("آخر حدث: $lastEvent", fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            // Native/web surface switch; conversation is preserved either way.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.surface == UiSurface.NATIVE,
                    onClick = { update(state.copy(surface = UiSurface.NATIVE)) },
                    label = { Text("واجهة أصلية") }
                )
                FilterChip(
                    selected = state.surface == UiSurface.WEB,
                    onClick = { update(state.copy(surface = UiSurface.WEB)) },
                    label = { Text("واجهة ويب") }
                )
                OutlinedButton(onClick = { update(state.copy(surface = UiSwitch.toggle(state.surface))) }) {
                    Text("بدل السطح")
                }
            }
            Text("المحادثة محفوظة عند التبديل", fontSize = 12.sp)
            if (state.surface == UiSurface.WEB) {
                // Gemini gap-closure f5/f6: real SecureWebSurface, HTTPS
                // allowlist = the configured remote host origin only,
                // WebMessagePort + HMAC codec, zero JS interface.
                // Switching back keeps order/state/conversation intact.
                val baseUrl = GeminiLiveWire.hostBaseUrl(state.hostAddr)
                val origin = SignedWebMessageCodec.canonicalOrigin(baseUrl)
                if (origin == null) {
                    Text(
                        "اكتب عنوان مضيف HTTPS صالح الأول عشان سطح الويب يفتح " +
                            "(رسائل مسموحة: ${WebBridge.allowedTypes.joinToString("، ")})",
                        fontSize = 12.sp
                    )
                } else {
                    val codec = remember(origin) {
                        SignedWebMessageCodec(allowedHttpsOrigins = setOf(origin))
                    }
                    SecureWebSurface(
                        initialUrl = baseUrl,
                        trustedHostOrigin = origin,
                        codec = codec,
                        liveStateJson = JSONObject()
                            .put("surface", "web")
                            .put("host", state.hostName.trim()),
                        onSwitchBackToNative = { update(state.copy(surface = UiSurface.NATIVE)) },
                        onSummarizeUrlInChat = { url -> notice = "رابط للتلخيص في المحادثة: $url" },
                        modifier = Modifier.fillMaxWidth().height(420.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            // Icon style + floating capsule + companion mood.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconStyle.entries.forEach { style ->
                    FilterChip(
                        selected = state.iconStyle == style,
                        onClick = { update(state.copy(iconStyle = style)) },
                        label = { Text(style.name) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = capsule.visible,
                    onCheckedChange = {
                        val c = CapsuleCore.update(
                            capsule, if (it) CompanionMood.WORKING else CompanionMood.IDLE)
                        update(state.copy(capsuleVisible = c.visible, capsuleLabel = c.label))
                    }
                )
                Text(
                    if (capsule.visible) "الكبسولة العائمة: ${capsule.label}"
                    else "الكبسولة العائمة مخفية",
                    fontSize = 13.sp
                )
            }
            val mood = Companion.mood(
                generating = capsule.visible,
                error = TakeoverGate.needsHuman(orderText),
                done = skill.trusted()
            )
            Text("حالة الرفيق: ${CapsuleCore.label(mood)}", fontSize = 13.sp)
            // True PiP (Gemini H019-H025); honest capsule fallback when unsupported.
            OutlinedButton(onClick = {
                val activity = context as? Activity
                val launched = activity != null &&
                    MusaPipActivity.launch(activity, CapsuleCore.label(mood))
                if (!launched) {
                    val c = CapsuleCore.update(capsule, CompanionMood.WORKING)
                    update(state.copy(capsuleVisible = c.visible, capsuleLabel = c.label))
                    notice = GeminiLiveWire.pipFallbackLabel()
                }
            }) { Text("فتح نافذة PiP حقيقية") }
            // Gemini gap-closure f11-f13: real Shizuku diagnostic manager
            // (4 read-only allowlisted checks) with honest local fallback.
            val shizukuManager = remember { ShizukuDiagnosticManager(context) }
            var shizukuStatus by remember { mutableStateOf(shizukuManager.refreshStatus()) }
            var shizukuOutput by remember { mutableStateOf("") }
            Text(shizukuStatus.labelAr, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { shizukuStatus = shizukuManager.refreshStatus() }) {
                    Text("فحص حالة Shizuku")
                }
                OutlinedButton(onClick = {
                    shizukuOutput = shizukuManager.requestPermission()
                        .fold({ it }, { it.message ?: "اترفض الطلب" })
                    shizukuStatus = shizukuManager.refreshStatus()
                }) { Text("طلب إذن Shizuku") }
                OutlinedButton(onClick = {
                    scope.launch {
                        shizukuOutput = shizukuManager
                            .runDiagnosticWithFallback("meminfo")
                            .fold({ it.take(400) }, { it.message ?: "فشل التشخيص" })
                        shizukuStatus = shizukuManager.refreshStatus()
                    }
                }) { Text("تشغيل تشخيص قراءة فقط") }
            }
            if (shizukuOutput.isNotEmpty()) Text(shizukuOutput, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            // Message channel: nothing is allowed without explicit approval.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MessageChannels.all.forEach { c ->
                    FilterChip(
                        selected = state.channel == c,
                        onClick = { update(state.copy(channel = c)) },
                        label = { Text(c) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = channelApproved, onCheckedChange = { channelApproved = it })
                Text(
                    if (MessageChannels.allowed(state.channel, channelApproved))
                        "القناة ${state.channel} مسموحة بموافقتك في الجلسة دي"
                    else "القناة مقفولة لحد ما توافق بنفسك",
                    fontSize = 13.sp
                )
            }
            // Live channel send (Gemini H018): real share intent, user confirms there.
            OutlinedButton(onClick = {
                val result = ChannelSender.send(context, state.channel, orderText, channelApproved)
                channelApproved = false // approval is spent; next send needs a fresh yes
                notice = result.fold(
                    onSuccess = {
                        if (state.channel == "in-app") "الأمر داخل التطبيق أصلًا — مفيش إرسال خارجي"
                        else it
                    },
                    onFailure = { it.message ?: "الإرسال اترفض" }
                )
            }) { Text("إرسال الأمر عبر القناة") }
            Spacer(Modifier.height(10.dp))

            // Plugin tool-card spec validity + background-kill OEM guidance.
            val card = PluginToolCard("read_screen", "قراءة الشاشة", listOf("الهدف"))
            Text(
                if (card.valid()) "بطاقة أداة صالحة: ${card.title}" else "بطاقة أداة ناقصة",
                fontSize = 13.sp
            )
            Text(BackgroundKill.guidance(Build.MANUFACTURER ?: ""), fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            // Redacted replay/share card of the current order text.
            Button(
                onClick = {
                    val body = orderText.trim()
                    if (body.isEmpty()) {
                        notice = "اكتب أمر الأول عشان تعمل بطاقة مشاركة."
                    } else {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, ReplayExport.card("موسى AI", body))
                        }
                        context.startActivity(Intent.createChooser(share, "مشاركة البطاقة"))
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("مشاركة بطاقة منقحة (بدون أسرار)") }
            if (notice.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(notice, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
