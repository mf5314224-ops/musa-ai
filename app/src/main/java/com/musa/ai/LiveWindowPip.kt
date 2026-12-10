package com.musa.ai

import android.app.Activity
import android.app.PictureInPictureParams
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Live-window Picture-in-Picture support.
 *
 * Honest scope: PiP shows the latest still frame the accessibility bridge
 * wrote to screenshot.png, refreshed on a timer. It is NOT a live video
 * stream and it does not render the VirtualDisplay surface. When no frame
 * exists the card says so instead of showing a fake/blank screen.
 *
 * Requires (parent integrates, see pip-plugin-notes.md):
 * MainActivity android:supportsPictureInPicture="true" and
 * android:configChanges="screenSize|smallestScreenSize|screenLayout|orientation"
 */

/** Broadcast sent by the PiP RemoteAction STOP button. */
const val PIP_ACTION_STOP: String = "com.musa.ai.action.PIP_STOP"

private const val PIP_STOP_REQUEST_CODE: Int = 7101

/** Shared bridge directory already used by LiveWindowScreen. */
const val LIVE_WINDOW_DIR: String = "/sdcard/MusaAI/agents"
const val LIVE_WINDOW_SCREENSHOT_NAME: String = "screenshot.png"
const val LIVE_WINDOW_STOP_NAME: String = "STOP"

/** Android rejects PiP aspect ratios outside roughly 1:2.39 .. 2.39:1. */
const val PIP_MIN_ASPECT_RATIO: Double = 1.0 / 2.39
const val PIP_MAX_ASPECT_RATIO: Double = 2.39

/** Fallback portrait ratio used when the frame size is unknown/invalid. */
const val PIP_DEFAULT_ASPECT_RATIO: Double = 9.0 / 16.0

/** Pure, testable PiP aspect ratio as a reduced numerator/denominator pair. */
data class PipAspect(val numerator: Int, val denominator: Int) {
    val ratio: Double get() = numerator.toDouble() / denominator.toDouble()
}

/**
 * Pure clamp of a width/height ratio into the range Android PiP accepts.
 * NaN / infinite / non-positive ratios fall back to [PIP_DEFAULT_ASPECT_RATIO].
 */
fun clampPipAspectRatio(ratio: Double): Double {
    if (ratio.isNaN() || ratio.isInfinite() || ratio <= 0.0) {
        return PIP_DEFAULT_ASPECT_RATIO
    }
    return ratio.coerceIn(PIP_MIN_ASPECT_RATIO, PIP_MAX_ASPECT_RATIO)
}

/**
 * Pure clamp of a frame size to a PiP-safe [PipAspect].
 * Invalid sizes (zero/negative) fall back to 9:16.
 */
fun clampPipAspect(width: Int, height: Int): PipAspect {
    if (width <= 0 || height <= 0) return PipAspect(9, 16)
    val clamped = clampPipAspectRatio(width.toDouble() / height.toDouble())
    // Normalise to /1000 then reduce, so Rational stays small and exact-ish.
    var numerator = (clamped * 1000.0).roundToInt().coerceAtLeast(1)
    var denominator = 1000
    val divisor = gcd(numerator, denominator)
    numerator /= divisor
    denominator /= divisor
    return PipAspect(numerator, denominator)
}

private fun gcd(a: Int, b: Int): Int {
    var x = a
    var y = b
    while (y != 0) {
        val t = x % y
        x = y
        y = t
    }
    return if (x == 0) 1 else x
}

/**
 * Writes the same emergency STOP file LiveWindowScreen writes.
 * Returns true only when the write actually succeeded.
 */
fun writeLiveWindowStopFile(
    stopFile: File = File(LIVE_WINDOW_DIR, LIVE_WINDOW_STOP_NAME),
): Boolean = runCatching {
    stopFile.parentFile?.mkdirs()
    stopFile.writeText("stop")
    true
}.getOrDefault(false)

/**
 * Receiver for the PiP STOP RemoteAction. Register it dynamically in
 * MainActivity (RECEIVER_NOT_EXPORTED on API 33+) or declare it in the
 * manifest with android:exported="false" — see pip-plugin-notes.md.
 * It only writes the STOP file; it never starts/stops agents directly.
 */
class PipStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == PIP_ACTION_STOP) {
            writeLiveWindowStopFile()
        }
    }
}

/** Builds the STOP RemoteAction shown on the PiP window (API 26+). */
fun createPipStopRemoteAction(context: Context): RemoteAction? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    val intent = Intent(PIP_ACTION_STOP).setPackage(context.packageName)
    val pendingIntent = PendingIntent.getBroadcast(
        context,
        PIP_STOP_REQUEST_CODE,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val icon = Icon.createWithResource(context, android.R.drawable.ic_media_pause)
    return RemoteAction(icon, "إيقاف", "إيقاف طارئ للوكلاء", pendingIntent)
}

/**
 * Enters Picture-in-Picture for [activity] (API 26+).
 *
 * [frameWidth]/[frameHeight] describe the current live frame; the ratio is
 * clamped to the PiP-safe range. Returns false (without crashing) when PiP
 * is unsupported on this device/API level or the system refuses.
 */
fun enterLiveWindowPictureInPicture(
    activity: Activity,
    frameWidth: Int = 720,
    frameHeight: Int = 1280,
): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    val supported = runCatching {
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }.getOrDefault(false)
    if (!supported) return false
    val aspect = clampPipAspect(frameWidth, frameHeight)
    return runCatching {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(aspect.numerator, aspect.denominator))
        createPipStopRemoteAction(activity)?.let { builder.setActions(listOf(it)) }
        activity.enterPictureInPictureMode(builder.build())
    }.getOrDefault(false)
}

/** True when [activity] is currently in PiP mode. */
fun isInLiveWindowPip(activity: Activity): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
        runCatching { activity.isInPictureInPictureMode }.getOrDefault(false)

/**
 * Compact live card suitable for the PiP window (and usable full-screen).
 *
 * Polls [screenshotFile] every [refreshMillis] and shows the newest frame,
 * a status line, and a STOP button. With no frame on disk it shows an
 * honest "no frame yet" label — never a placeholder pretending to be live.
 */
@Composable
fun PipLiveCard(
    modifier: Modifier = Modifier,
    screenshotFile: File = File(LIVE_WINDOW_DIR, LIVE_WINDOW_SCREENSHOT_NAME),
    statusText: String? = null,
    refreshMillis: Long = 2000L,
    onStop: () -> Unit = { writeLiveWindowStopFile() },
) {
    var lastModified by remember(screenshotFile.absolutePath) { mutableLongStateOf(0L) }
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var stopped by remember { mutableStateOf(false) }

    LaunchedEffect(screenshotFile.absolutePath, refreshMillis) {
        while (true) {
            lastModified = if (screenshotFile.exists()) screenshotFile.lastModified() else 0L
            nowMillis = System.currentTimeMillis()
            delay(refreshMillis.coerceAtLeast(250L))
        }
    }

    val bitmap = remember(screenshotFile.absolutePath, lastModified) {
        if (lastModified > 0L) {
            runCatching { BitmapFactory.decodeFile(screenshotFile.absolutePath) }.getOrNull()
        } else {
            null
        }
    }

    val derivedStatus = when {
        stopped -> "تم طلب الإيقاف — بانتظار توقف الوكيل."
        statusText != null -> statusText
        bitmap != null -> {
            val ageSeconds = ((nowMillis - lastModified) / 1000L).coerceAtLeast(0L)
            "آخر لقطة قبل $ageSeconds ثانية (صورة ثابتة تتحدث، ليست بثًا مباشرًا)."
        }
        else -> "لا توجد لقطة بعد."
    }

    Card(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "آخر لقطة من شاشة الوكيل",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        text = "لا توجد لقطة حية بعد.\n" +
                            "فعّل خدمة الإتاحة وابدأ مهمة وكيل، وستظهر الشاشة هنا.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = derivedStatus,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Button(
                    onClick = {
                        onStop()
                        stopped = true
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.semantics {
                        contentDescription = "إيقاف طارئ للوكلاء"
                    },
                ) {
                    Text("إيقاف")
                }
            }
        }
    }
}
