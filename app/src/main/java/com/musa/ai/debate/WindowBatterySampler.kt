package com.musa.ai.debate

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/*
 * C-046 — WindowBatterySampler: REAL battery/temperature readings
 * for the FGS window, on device
 * ============================================================================
 * Item:        C-046 (Round 6 — FIX + UPLOAD + FIRST GREEN CI)
 * Title:       Device proofs for FGS + capture + verification log
 * Path:        app/src/main/java/com/musa/ai/debate/WindowBatterySampler.kt
 * Problem:     HourlyWindowTelemetry (C-040) is a pure core: it
 *              validates and summarises readings, but it reads
 *              nothing from the device itself. The C-040 plan told
 *              the tester to read battery/temperature from the
 *              phone's Settings by eye, once an hour. A hand-read
 *              number is a measurement, but it is slow, it is taken
 *              at a different moment than the rounds counter, and
 *              the temperature is "unmeasured" whenever Settings
 *              shows none — so the ENDURANCE_2_5H phase had no
 *              machine-read battery slope at all, only estimates
 *              written down by hand.
 * Fix:         This file is the thin Android adapter that turns the
 *              device's own sensors into [HourlyWindowTelemetry
 *              .HourlySample] values, at the same moment the caller
 *              reads the rounds counter from the notification:
 *                - battery % from BatteryManager
 *                  (BATTERY_PROPERTY_CAPACITY, whole %);
 *                - temperature from the sticky ACTION_BATTERY_CHANGED
 *                  broadcast (EXTRA_TEMPERATURE, tenths of a degree
 *                  Celsius — the same unit HourlySample takes);
 *                - charger state from the same broadcast
 *                  (EXTRA_PLUGGED != 0).
 *              Nothing is estimated: when a value cannot be read it
 *              comes back null (temperature) or the whole sample
 *              comes back null (battery %), and the pure core records
 *              it as unmeasured — never invented. The caller is the
 *              foreground service (it already knows the rounds
 *              counter and whether its notification is visible), so
 *              one sample call per hour replaces the manual Settings
 *              read. The drain rate itself is computed by the pure
 *              [HourlyWindowTelemetry.batteryReport] from these
 *              samples — charging hours excluded from the mean.
 * Dependencies: NONE added. Framework BatteryManager + the sticky
 *   battery broadcast only. No permission is needed to read the
 *   app's own battery state this way.
 * Integration: DebateForegroundService calls sample() once per hour
 *   (hourIndex from HourlyWindowTelemetry.hourIndexFor) with its
 *   live rounds counter and notification visibility, and appends
 *   HourlyWindowTelemetry.logEntry(sample, ...) to the debate log —
 *   the same log entries the C-040 plan already exports. Wiring the
 *   hourly call into the service is a separate small step (the
 *   service file is owned by another Round 6 item); this file is
 *   the sampler it calls.
 * Test:       No JVM unit test is possible for the Android reads
 *   themselves (BatteryManager needs a device); the pure consumer
 *   is covered by FgsSmokeVerdictTest (drainRates / batteryReport).
 *   On-device check: run the SMOKE_1H plan and compare one sampler
 *   reading against Settings → Battery at the same minute — they
 *   must agree within 1 point, or the sampler is wrong.
 * Security / performance: read-only, no permission, no network.
 *   One sticky-broadcast lookup per hour — no polling, no wakelock,
 *   no measurable battery cost of its own.
 */

class WindowBatterySampler(private val context: Context) {

    /**
     * One hourly sample from the device's own readings, or null when
     * the battery level itself cannot be read (then nothing is
     * recorded for this hour — a missing sample is never faked).
     * [roundsCompleted] and [notificationVisible] come from the
     * caller (the foreground service: its live rounds counter and
     * its own notification state), so all five values describe the
     * same moment. Temperature is null when the broadcast carries
     * none — recorded as "unmeasured" by the pure core.
     */
    fun sample(
        hourIndex: Int,
        roundsCompleted: Long,
        notificationVisible: Boolean
    ): HourlyWindowTelemetry.HourlySample? {
        val batteryPercent = readBatteryPercent() ?: return null
        val batteryIntent = readBatteryIntent()
        val temperatureTenths = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }
        val isCharging = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return HourlyWindowTelemetry.HourlySample(
            hourIndex = hourIndex,
            batteryPercent = batteryPercent,
            temperatureCelsiusTenths = temperatureTenths,
            isCharging = isCharging,
            roundsCompleted = roundsCompleted,
            notificationVisible = notificationVisible
        )
    }

    /** Battery level in whole % via BatteryManager, or null when unreadable. */
    private fun readBatteryPercent(): Int? {
        return try {
            val batteryManager =
                context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (level in 0..100) level else null
        } catch (_: Exception) {
            null
        }
    }

    /** The sticky battery broadcast (temperature + plugged state), or null. */
    private fun readBatteryIntent(): Intent? {
        return try {
            context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
        } catch (_: Exception) {
            null
        }
    }
}
