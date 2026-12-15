package com.musa.ai

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlin.math.min
import kotlin.random.Random

/**
 * Gemini H009-H025 live batch: remote host (SSE+POST), web bridge,
 * capsule, message channels, true PiP activity.
 * Clean-room, no new deps (HttpURLConnection, no OkHttp/Hilt/Retrofit).
 * No fake success: network/intent results are real or honest Arabic errors.
 */

// ---------- H009-H014 remote host protocol (pure, testable) ----------
object RemoteProtocol {
    const val VERSION = "musa.remote.v2"
    val channels = listOf("control", "events", "logs", "results", "files")
    data class Event(val seq: Long, val channel: String, val type: String, val data: String)

    /** Parse one SSE block (id/event/data lines). Null = heartbeat/comment/invalid. */
    fun parseSse(block: String): Event? {
        var id = -1L; var type = "message"; val data = StringBuilder()
        for (line in block.lineSequence()) {
            when {
                line.startsWith(":") -> Unit // heartbeat comment
                line.startsWith("id:") -> id = line.removePrefix("id:").trim().toLongOrNull() ?: -1L
                line.startsWith("event:") -> type = line.removePrefix("event:").trim()
                line.startsWith("data:") -> data.append(line.removePrefix("data:").trim())
            }
        }
        if (data.isEmpty()) return null
        val channel = type.substringBefore('.', "events")
        return Event(id, if (channel in channels) channel else "events", type, data.toString())
    }

    /** Exponential backoff with jitter, capped. attempt>=0. */
    fun backoffMs(attempt: Int, jitterSeed: Long = 0): Long {
        val base = min(30_000L, 1_000L shl min(attempt.coerceAtLeast(0), 5))
        val jitter = if (jitterSeed == 0L) 0 else Random(jitterSeed + attempt).nextLong(0, 500)
        return base + jitter
    }

    fun idempotencyKey(): String = UUID.randomUUID().toString()

    /** Mutating commands need explicit approval; read-only do not. */
    fun needsApproval(command: String): Boolean =
        command.lowercase() !in setOf("status", "health", "logs", "ping")
}

/** Bounded offline queue: dedupe by idempotency key, oldest dropped past cap. */
class OfflineQueue(private val cap: Int = 50) {
    data class Item(val key: String, val command: String, val payload: String)
    private val items = ArrayDeque<Item>()
    fun enqueue(item: Item): Boolean {
        if (items.any { it.key == item.key }) return false
        if (items.size >= cap) items.removeFirst()
        items.addLast(item); return true
    }
    fun drain(): List<Item> = items.toList().also { items.clear() }
    fun size() = items.size
}

/** Live remote-host client: SSE event stream + POST commands. HTTPS/loopback only. */
class RemoteHostClient(private val baseUrl: String, private val token: String = "") {
    private var streamJob: Job? = null
    @Volatile private var conn: HttpURLConnection? = null
    @Volatile var lastSeq: Long = -1L; private set

    private fun open(path: String, method: String): HttpURLConnection {
        val c = (URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 10_000
            setRequestProperty("X-Musa-Protocol", RemoteProtocol.VERSION)
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
        }
        return c
    }

    suspend fun send(command: String, payload: JSONObject, approved: Boolean,
                     idempotencyKey: String = RemoteProtocol.idempotencyKey()): Result<String> {
        if (!McpRpc.urlAllowed(baseUrl))
            return Result.failure(SecurityException("رابط المضيف غير آمن (HTTPS فقط)"))
        if (RemoteProtocol.needsApproval(command) && !approved)
            return Result.failure(SecurityException("الأمر «$command» يحتاج موافقتك أولًا"))
        if (TakeoverGate.needsHuman(command + " " + payload))
            return Result.failure(SecurityException("توقف: يحتاج محمود بنفسه"))
        return withContext(Dispatchers.IO) { runCatching {
            val body = JSONObject().put("command", command).put("payload", payload).toString()
            val c = open("/v2/control", "POST").apply {
                doOutput = true; readTimeout = 30_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Idempotency-Key", idempotencyKey)
            }
            try {
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (c.responseCode !in 200..299)
                    throw IllegalStateException("المضيف رد HTTP ${c.responseCode}: ${text.take(200)}")
                text
            } finally { c.disconnect() }
        } }
    }

    /** Reconnecting SSE loop with Last-Event-ID resume; stop() cancels + disconnects. */
    fun startStream(scope: CoroutineScope, onEvent: (RemoteProtocol.Event) -> Unit,
                    onError: (String) -> Unit) {
        stopStream()
        if (!McpRpc.urlAllowed(baseUrl)) { onError("رابط المضيف غير آمن (HTTPS فقط)"); return }
        streamJob = scope.launch(Dispatchers.IO) {
            var attempt = 0
            while (isActive) {
                try {
                    val c = open("/v2/events", "GET").apply {
                        readTimeout = 0
                        setRequestProperty("Accept", "text/event-stream")
                        if (lastSeq >= 0) setRequestProperty("Last-Event-ID", lastSeq.toString())
                    }
                    conn = c
                    if (c.responseCode !in 200..299)
                        throw IllegalStateException("المضيف رد HTTP ${c.responseCode}")
                    attempt = 0
                    val reader = BufferedReader(c.inputStream.reader(Charsets.UTF_8))
                    val block = StringBuilder()
                    while (isActive) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) {
                            RemoteProtocol.parseSse(block.toString())?.let {
                                if (it.seq > lastSeq) lastSeq = it.seq
                                onEvent(it)
                            }
                            block.clear()
                        } else block.append(line).append('\n')
                    }
                } catch (e: Exception) {
                    if (!isActive) break
                    onError("انقطع المضيف: ${e.message ?: "خطأ"} — إعادة محاولة")
                } finally { conn?.disconnect(); conn = null }
                if (isActive) delay(RemoteProtocol.backoffMs(attempt++, System.nanoTime()))
            }
        }
    }

    fun stopStream() { streamJob?.cancel(); streamJob = null; conn?.disconnect(); conn = null }
}

// ---------- H015-H016 web bridge (origin allowlist, no JavascriptInterface) ----------
object WebBridge {
    val allowedTypes = setOf("ready", "openChat", "openAgents", "shareReplay")
    /** Only https origins on the allowlist (exact host), loopback for dev. */
    fun originAllowed(origin: String, allowlist: Set<String>): Boolean {
        val u = runCatching { URL(origin) }.getOrNull() ?: return false
        if (u.host in setOf("127.0.0.1", "localhost")) return u.protocol in setOf("http", "https")
        return u.protocol == "https" && u.host in allowlist
    }
    /** Returns message type if valid+allowed, else null (caller ignores + logs). */
    fun parseMessage(json: String): String? = runCatching {
        val type = JSONObject(json).optString("type")
        type.takeIf { it in allowedTypes }
    }.getOrNull()
}

// ---------- H017 capsule state machine ----------
object CapsuleCore {
    fun label(mood: CompanionMood): String = when (mood) {
        CompanionMood.WORKING -> "موسى يعمل…"
        CompanionMood.THINKING -> "موسى يفكر…"
        CompanionMood.DONE -> "خلص ✓"
        CompanionMood.ERROR -> "في مشكلة — افتح موسى"
        CompanionMood.IDLE -> "موسى جاهز"
    }
    fun update(c: FloatingCapsule, mood: CompanionMood): FloatingCapsule =
        if (mood == CompanionMood.IDLE) c.hide() else c.show(label(mood))
}

// ---------- H018 message channels (real share intents, user confirms in app) ----------
object ChannelSender {
    private val packages = mapOf(
        "whatsapp" to "com.whatsapp", "telegram" to "org.telegram.messenger")
    /** Gate: known channel + explicit approval + not a takeover case. */
    fun gate(channel: String, text: String, approved: Boolean): String? = when {
        !MessageChannels.allowed(channel, approved) -> "القناة تحتاج موافقتك أولًا"
        TakeoverGate.needsHuman(text) -> "توقف: يحتاج محمود بنفسه"
        text.isBlank() -> "النص فاضي"
        else -> null
    }
    /** ACTION_SEND intent; in-app returns null (handled inside Musa). User taps send there. */
    fun intent(channel: String, text: String): Intent? {
        if (channel == "in-app") return null
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, ReplayExport.redact(text))
            packages[channel]?.let { setPackage(it) }
        }
    }
    fun send(context: Context, channel: String, text: String, approved: Boolean): Result<String> {
        gate(channel, text, approved)?.let { return Result.failure(SecurityException(it)) }
        val intent = intent(channel, text)
            ?: return Result.success("داخل التطبيق")
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "إرسال عبر $channel")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "اتفتح $channel — الإرسال النهائي بإيدك"
        }
    }
}

// ---------- H019-H025 true PiP activity + Shizuku-optional core ----------
object PipCore {
    /**
     * PiP aspect within Android limits (approx 1:2.39 .. 2.39:1), as the
     * pure [PipAspect] from LiveWindowPip. android.util.Rational is an
     * android.jar stub in plain unit tests (RuntimeException: Stub!), so
     * it is built only at the PictureInPictureParams boundary below.
     */
    fun aspect(w: Int, h: Int): PipAspect = clampPipAspect(w, h)
    val actions = listOf("فتح", "إيقاف مؤقت", "إيقاف طارئ")
    fun supported(api: Int, hasFeature: Boolean): Boolean = api >= 26 && hasFeature
}

/** Read-only Shizuku diagnostics allowlist; absent Shizuku = honest fallback, never shell. */
object ShizukuCore {
    val allowedChecks = listOf("meminfo", "gfxinfo", "accessibility_state", "display_metrics")
    fun allowed(check: String): Boolean = check in allowedChecks
    fun unavailableLabel(): String = "Shizuku غير متاح — التشخيص الأساسي شغال من غيره"
}

/**
 * Dedicated PiP activity (Gemini H019): 16:9, auto-enter API31+,
 * onUserLeaveHint API26-30, RemoteActions open/pause/emergency-stop.
 * Emergency stop broadcasts the existing PIP_STOP action (non-exported receiver).
 */
class MusaPipActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val label = intent?.getStringExtra("label") ?: "موسى يعمل"
        setContent {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(label) }
        }
        if (Build.VERSION.SDK_INT >= 31) setPictureInPictureParams(pipParams(autoEnter = true))
    }

    private fun pipParams(autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(PipCore.aspect(16, 9).let { Rational(it.numerator, it.denominator) })
            .setActions(PipCore.actions.mapIndexed { i, title ->
                val action = when (i) {
                    0 -> Intent(this, MainActivity::class.java)
                    1 -> Intent("com.musa.ai.action.PIP_PAUSE").setPackage(packageName)
                    else -> Intent("com.musa.ai.action.PIP_STOP").setPackage(packageName)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val pending = if (i == 0)
                    PendingIntent.getActivity(this, 7200 + i, action, flags)
                else
                    PendingIntent.getBroadcast(this, 7200 + i, action, flags)
                RemoteAction(
                    Icon.createWithResource(this, android.R.drawable.ic_media_play),
                    title, title, pending)
            })
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setAutoEnterEnabled(autoEnter).setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT in 26..30 &&
            packageManager.hasSystemFeature("android.software.picture_in_picture")) {
            runCatching { enterPictureInPictureMode(pipParams(autoEnter = false)) }
        }
    }

    companion object {
        /** Returns false honestly when PiP unsupported — caller falls back to capsule. */
        fun launch(activity: Activity, label: String): Boolean {
            val ok = PipCore.supported(
                Build.VERSION.SDK_INT,
                activity.packageManager.hasSystemFeature("android.software.picture_in_picture"))
            if (!ok) return false
            activity.startActivity(Intent(activity, MusaPipActivity::class.java)
                .putExtra("label", label))
            return true
        }
    }
}
