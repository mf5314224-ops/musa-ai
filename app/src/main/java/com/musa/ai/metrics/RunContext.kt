package com.musa.ai.metrics

import android.content.Context
import android.os.Build
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * C-045 — device / build / time identity attached to every device-proof
 * run (thinking probe, OCR bench, cap-hit event). A number without the
 * device, the app version and the timestamp it was measured on is not
 * evidence — it is a rumour. Every proof file in this round carries
 * one of these headers, so two runs on different builds or days can
 * never be silently compared as if they were the same run.
 *
 * The formatting half is pure Kotlin (java.time, no Android) and is
 * unit-tested on the JVM; only [currentRunContext] touches Android
 * (Build + PackageManager) and runs on device.
 */
data class RunContext(
    /** e.g. "Honor 600 Pro" — manufacturer + model, never a serial or any identifier. */
    val device: String,
    /** App versionName, or "unknown" when PackageManager cannot answer. Never invented. */
    val appVersion: String,
    /** Wall-clock time the run started, epoch millis. */
    val timestampMs: Long
) {
    /** UTC timestamp in ISO-8601, e.g. 2026-12-06T16:00:00Z. */
    fun timestampUtc(): String = formatTimestampUtc(timestampMs)

    /** One header line for proof files: device + app version + timestamp. */
    fun toHeaderLine(): String =
        "device=$device appVersion=$appVersion timestampUtc=${timestampUtc()} timestampMs=$timestampMs"
}

/**
 * Formats [timestampMs] as UTC ISO-8601 (Instant, no timezone
 * guessing: the same instant formats identically on any phone).
 * Pure — unit-tested on the JVM.
 */
fun formatTimestampUtc(timestampMs: Long): String =
    DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(timestampMs))

/** Builds the [RunContext] for a run starting now, on this device. Device-only. */
fun currentRunContext(context: Context): RunContext {
    val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    val appVersion = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0)?.versionName
            ?: "unknown"
    } catch (_: Exception) {
        "unknown"
    }
    return RunContext(
        device = device.ifBlank { "unknown" },
        appVersion = appVersion,
        timestampMs = System.currentTimeMillis()
    )
}
