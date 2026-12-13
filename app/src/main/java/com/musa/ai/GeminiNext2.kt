package com.musa.ai
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** Gemini 112 next2: MCP arguments, voice communication-device routing,
 *  download progress as Flow. Honest errors, no fake success. */

/** Parse user-typed MCP arguments. Must be a JSON object; blank = empty object. */
object McpArgs {
    fun parse(text: String): Result<JSONObject> = runCatching {
        val t = text.trim()
        if (t.isEmpty()) JSONObject() else JSONObject(t)
    }.recoverCatching { throw IllegalArgumentException("لازم JSON object صحيح مثل {\"path\":\"/sdcard\"}") }
    /** Write tools need one-time explicit approval; read-only allowlist does not. */
    fun needsApproval(tool: String): Boolean = !McpAllowlist.allowed(tool, approved = false)
}

/** Route voice to speaker/Bluetooth via setCommunicationDevice (API 31+).
 *  Pre-31 fallback: MODE_IN_COMMUNICATION + speakerphone flag. Always restore. */
object VoiceAudioRouter {
    /** Pure choice: prefer Bluetooth SCO/A2DP, then wired headset, then speaker. */
    fun pickType(types: List<Int>): Int? = listOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    ).firstOrNull { it in types }

    /** Returns Arabic label of the routed device, or honest failure text. */
    fun route(context: Context): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "تعذّر الوصول لخدمة الصوت"
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = am.availableCommunicationDevices
            val pick = pickType(devices.map { it.type })
                ?.let { t -> devices.firstOrNull { it.type == t } }
            if (pick != null && am.setCommunicationDevice(pick))
                return "الصوت على: " + (pick.productName?.toString() ?: "جهاز الاتصال")
            return "تعذّر توجيه الصوت لجهاز اتصال"
        }
        @Suppress("DEPRECATION") am.isSpeakerphoneOn = true
        return "الصوت على مكبر الصوت"
    }
    fun clear(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = false }
        am.mode = AudioManager.MODE_NORMAL
    }
}

/** Download progress events (Gemini: progress as Flow, not only callback). */
sealed interface DownloadEvent {
    data class Progress(val downloaded: Long, val total: Long) : DownloadEvent {
        val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
    }
    data class Done(val file: File) : DownloadEvent
    data class Failed(val message: String) : DownloadEvent
}

object DownloadFlow {
    /** Wraps the proven resumable ModelManager.download; cancelling the
     *  collector cancels the download (.part kept for resume by ModelManager). */
    fun download(context: Context, model: ModelInfo, hfToken: String?): Flow<DownloadEvent> =
        callbackFlow {
            val job = launch {
                ModelManager.download(context, model, hfToken) { done, total ->
                    trySend(DownloadEvent.Progress(done, total))
                }.fold(
                    { trySend(DownloadEvent.Done(it)) },
                    { trySend(DownloadEvent.Failed(it.message ?: "فشل التنزيل")) },
                )
                close()
            }
            awaitClose { job.cancel() }
        }
    /** Pure progress label, testable. */
    fun label(downloaded: Long, total: Long): String {
        val mb = { b: Long -> "%.1f".format(b / 1_000_000.0) }
        return if (total > 0) "${mb(downloaded)} / ${mb(total)} MB" else "${mb(downloaded)} MB"
    }
}
