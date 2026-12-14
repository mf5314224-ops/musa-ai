package com.musa.ai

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * MIKA + DSH-GO merge cores wired into the Agents screen.
 * Clean-room: no MIKA/DSH-GO code, name, logo or assets in the UI;
 * attribution lives in assets/licenses/MIKA-DSH-NOTICES.txt.
 * Every control below drives a real core in MikaDsh.kt — no dead buttons.
 * State is in-memory only until persistence/device proof lands; labels say so.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MikaDshSection(orderText: String) {
    val context = LocalContext.current
    var skill by remember { mutableStateOf(LearnedSkill("مهارة متعلمة", listOf("افتح التطبيق", "نفذ الخطوة"))) }
    var scheduled by remember { mutableStateOf(ScheduledAgentTask("daily", "مهمة مجدولة", 60)) }
    var hostName by remember { mutableStateOf("") }
    var hostAddr by remember { mutableStateOf("") }
    var surface by remember { mutableStateOf(UiSurface.NATIVE) }
    var iconStyle by remember { mutableStateOf(IconStyle.GLASS) }
    var capsule by remember { mutableStateOf(FloatingCapsule()) }
    var channelApproved by remember { mutableStateOf(false) }
    var channel by remember { mutableStateOf(MessageChannels.all.first()) }
    var notice by remember { mutableStateOf("") }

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
            OutlinedButton(onClick = { skill = skill.record(true) }) {
                Text("سجل نجاح المهارة")
            }
            Spacer(Modifier.height(10.dp))

            // Scheduled agent task (in-memory toggle; due-check is the core).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = scheduled.enabled,
                    onCheckedChange = { scheduled = scheduled.copy(enabled = it) }
                )
                Text(
                    "${scheduled.title} كل ${scheduled.everyMinutes} دقيقة" +
                        if (scheduled.due(0L, System.currentTimeMillis())) " — مستحقة دلوقتي" else "",
                    fontSize = 13.sp
                )
            }
            Spacer(Modifier.height(10.dp))

            // Remote host switch target (validated before it can be used).
            OutlinedTextField(
                value = hostName, onValueChange = { hostName = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("اسم المضيف البعيد") }, singleLine = true
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = hostAddr, onValueChange = { hostAddr = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("العنوان (host)") }, singleLine = true
            )
            val host = RemoteHost(hostName.trim(), hostAddr.trim())
            Text(
                if (host.valid()) "جاهز للتبديل: ${host.label()}"
                else "اكتب الاسم والعنوان عشان يبقى المضيف صالح",
                fontSize = 13.sp
            )
            Spacer(Modifier.height(10.dp))

            // Native/web surface switch; conversation is preserved either way.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = surface == UiSurface.NATIVE,
                    onClick = { surface = UiSurface.NATIVE },
                    label = { Text("واجهة أصلية") }
                )
                FilterChip(
                    selected = surface == UiSurface.WEB,
                    onClick = { surface = UiSurface.WEB },
                    label = { Text("واجهة ويب") }
                )
                OutlinedButton(onClick = { surface = UiSwitch.toggle(surface) }) {
                    Text("بدل السطح")
                }
            }
            Text("المحادثة محفوظة عند التبديل", fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            // Icon style + floating capsule + companion mood.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconStyle.entries.forEach { style ->
                    FilterChip(
                        selected = iconStyle == style,
                        onClick = { iconStyle = style },
                        label = { Text(style.name) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = capsule.visible,
                    onCheckedChange = {
                        capsule = if (it) capsule.show("موسى يعمل") else capsule.hide()
                    }
                )
                Text(
                    if (capsule.visible) "الكبسولة العائمة: ${capsule.label}"
                    else "الكبسولة العائمة مخفية",
                    fontSize = 13.sp
                )
            }
            Text(
                "حالة الرفيق: " + Companion.mood(
                    generating = capsule.visible,
                    error = TakeoverGate.needsHuman(orderText),
                    done = skill.trusted()
                ).name,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(10.dp))

            // Message channel: nothing is allowed without explicit approval.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MessageChannels.all.forEach { c ->
                    FilterChip(
                        selected = channel == c,
                        onClick = { channel = c },
                        label = { Text(c) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = channelApproved, onCheckedChange = { channelApproved = it })
                Text(
                    if (MessageChannels.allowed(channel, channelApproved))
                        "القناة $channel مسموحة بموافقتك"
                    else "القناة مقفولة لحد ما توافق بنفسك",
                    fontSize = 13.sp
                )
            }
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
