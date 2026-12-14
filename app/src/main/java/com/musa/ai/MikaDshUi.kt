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
    val offlineQueue = remember { OfflineQueue() }
    var queueSize by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val hostClient = remember(state.hostAddr) {
        RemoteHostClient(GeminiLiveWire.hostBaseUrl(state.hostAddr))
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
                    hostStatus = "فشل المضيف: ${e.message ?: "خطأ غير معروف"}"
                    if (mutating) {
                        // Keep the order for an explicit retry; never auto-resend.
                        offlineQueue.enqueue(
                            OfflineQueue.Item(RemoteProtocol.idempotencyKey(), command, orderText.trim()))
                        queueSize = offlineQueue.size()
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
                OutlinedButton(onClick = {
                    if (hostBusy) return@OutlinedButton
                    hostBusy = true
                    scope.launch {
                        var sent = 0
                        for (item in offlineQueue.drain()) {
                            val r = hostClient.send(item.command,
                                JSONObject().put("order", item.payload), approved = hostApproved)
                            if (r.isSuccess) sent++
                            else offlineQueue.enqueue(item) // same key: dedupe keeps one copy
                        }
                        queueSize = offlineQueue.size()
                        hostBusy = false
                        hostStatus = "الطابور: اتبعت $sent، فاضل $queueSize"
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
                // WebBridge gate (Gemini H015-H016); no WebView surface yet.
                Text(
                    "جسر الويب: أصول HTTPS بس، ورسائل مسموحة: " +
                        WebBridge.allowedTypes.joinToString("، "),
                    fontSize = 12.sp
                )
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
            Text(
                ShizukuCore.unavailableLabel() +
                    " (فحوصات قراءة فقط: ${ShizukuCore.allowedChecks.joinToString("، ")})",
                fontSize = 12.sp
            )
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
