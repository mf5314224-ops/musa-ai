package com.musa.ai.voice

import com.musa.ai.ui.components.BlueprintGlassCard
import androidx.compose.ui.platform.testTag
import com.musa.ai.ui.components.MusaTestTags
import com.musa.ai.ui.components.BlueprintGradientButton
import com.musa.ai.ui.components.blueprintGrid
import com.musa.ai.ui.components.BlueprintGlowOrb

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.musa.ai.AgentOrderChannel
import com.musa.ai.MusaAccent
import com.musa.ai.MusaApplication
import com.musa.ai.MusaOnDeviceGreen

/**
 * Phase 3.0 — full-duplex voice screen (Arabic, RTL, same Material3
 * style as the other screens).
 *
 * - Big mic button: tap to start, tap again to stop. Recording NEVER
 *   auto-starts on open.
 * - Live state: listening / thinking / speaking.
 * - Scrolling transcript: user speech + model replies.
 * - Visible latency readout: first-audio latency (ms) + rolling average.
 * - Foreground-only (MagicOS): the session stops on pause and on
 *   leaving the screen; recording in the background is not attempted.
 * - No Gemini key → a clear message pointing to Settings. No key is
 *   invented or hardcoded anywhere.
 */
@Composable
fun VoiceScreen(
    apiKey: String,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {}
) {
    val context = LocalContext.current
    // §4a — system Back from Voice returns to chat.
    BackHandler { onBack() }
    val metricsStore = (context.applicationContext as? MusaApplication)?.metricsStore
    val session = remember(apiKey) {
        VoiceSession(context.applicationContext, apiKey, metricsStore)
    }
    val voiceState by session.ui.collectAsState()
    val scope = rememberCoroutineScope()
    var pendingOrder by remember { mutableStateOf<VoiceOrderRouter.RoutedOrder?>(null) }
    var routedLineCount by remember { mutableStateOf(0) }
    var orderNotice by remember { mutableStateOf("") }
    // Round 10: explicit routing phrases in the user's own speech become a
    // pending agent order; nothing is sent until Mahmoud confirms on screen.
    LaunchedEffect(voiceState.transcript.size) {
        val last = voiceState.transcript.lastOrNull()
        if (last != null && last.speaker == "أنت" &&
            voiceState.transcript.size != routedLineCount
        ) {
            routedLineCount = voiceState.transcript.size
            VoiceOrderRouter.route(last.text)?.let { pendingOrder = it }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) session.start()
    }

    // Foreground-only: stop on pause, release on leaving the screen.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, session) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) session.stop()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            session.dispose()
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(voiceState.transcript.size) {
        if (voiceState.transcript.isNotEmpty()) {
            listState.animateScrollToItem(voiceState.transcript.size - 1)
        }
    }

    fun toggleMic() {
        // Barge-in: tapping while Musa speaks interrupts him first.
        if (voiceState.state == VoiceState.SPEAKING) {
            session.stop()
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            orderNotice = com.musa.ai.VoiceRestart.afterBargeIn(granted)
            if (granted) session.start()
            return
        }
        if (session.isActive) {
            session.stop()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            session.start()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Column(modifier = Modifier.fillMaxSize().blueprintGrid()) {
        // Top bar.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag(MusaTestTags.VOICE_BACK)) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "رجوع")
            }
            Text(
                text = "المحادثة الصوتية",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }

        if (apiKey.isBlank()) {
            // No key: say so plainly and point to Settings.
            BlueprintGlassCard(modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)) {
                Text(
                    text = "المحادثة الصوتية تحتاج مفتاح Gemini.",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "أضف مفتاح Gemini من الإعدادات (خيار السحابة)، ثم ارجع هنا.",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                BlueprintGradientButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                    Text("فتح الإعدادات")
                }
            
            }
            return@Column
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Mic button.
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            BlueprintGlowOrb()
            IconButton(
                onClick = { toggleMic() },
                modifier = Modifier
                    .testTag(MusaTestTags.VOICE_MIC)
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(
                        if (session.isActive) Color(0xFFB91C1C) else MusaAccent
                    )
            ) {
                Icon(
                    if (session.isActive) Icons.Filled.MicOff else Icons.Filled.Mic,
                    contentDescription = if (session.isActive) "إيقاف" else "بدء التحدث",
                    tint = Color.White,
                    modifier = Modifier.size(44.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = voiceStateText(voiceState.state),
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Text(
            text = com.musa.ai.BargeInLabel.hint(voiceState.state == VoiceState.SPEAKING, session.isActive),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )

        // Latency readout.
        BlueprintGlassCard(modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = "زمن أول صوت: " +
                    (voiceState.firstAudioLatencyMs?.let { "$it مللي ثانية" } ?: "—"),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "المتوسط المتحرك: " +
                    (voiceState.avgFirstAudioLatencyMs?.let { "$it مللي ثانية" } ?: "—"),
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "من أول مقطع صوتي يُرسل حتى أول مقطع صوتي يصل من Gemini Live.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        
        }

        if (voiceState.error != null) {
            Text(
                text = voiceState.error!!,
                fontSize = 14.sp,
                color = Color(0xFFB91C1C),
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }

        pendingOrder?.let { order ->
            BlueprintGlassCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("أمر صوتي للوكلاء؟", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("إلى: " + order.target + if (order.council) " (مجلس)" else "",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(order.text, fontSize = 15.sp)
                if (order.sensitive) Text("أمر حساس — تأكد قبل الإرسال.",
                    fontSize = 13.sp, color = Color(0xFFB91C1C))
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BlueprintGradientButton(onClick = {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            val ok = AgentOrderChannel.writeOrder(
                                order.target, order.council, order.text, source = "voice")
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                orderNotice = if (ok) "تم إرسال الأمر الصوتي للوكلاء."
                                    else "تعذر إرسال الأمر."
                                pendingOrder = null
                            }
                        }
                    }) { Text("إرسال للوكلاء") }
                    OutlinedButton(onClick = { pendingOrder = null }) { Text("إلغاء") }
                }
            
            }
        }
        if (orderNotice.isNotBlank()) {
            Text(orderNotice, fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 16.dp))
        }

        // Transcript.
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (voiceState.transcript.isEmpty()) {
                item {
                    Text(
                        text = "النص المكتوب لكلامك وردود موسى سيظهر هنا.",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }
            items(voiceState.transcript) { line ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "${line.speaker}: ",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (line.speaker == "موسى") MusaAccent else MusaOnDeviceGreen
                    )
                    Text(
                        text = line.text,
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

private fun voiceStateText(state: VoiceState): String = when (state) {
    VoiceState.IDLE -> "جاهز"
    VoiceState.CONNECTING -> "جارٍ الاتصال…"
    VoiceState.LISTENING -> "أستمع إليك…"
    VoiceState.THINKING -> "موسى يفكر…"
    VoiceState.SPEAKING -> "موسى يتحدث…"
    VoiceState.ERROR -> "حدث خطأ"
}
