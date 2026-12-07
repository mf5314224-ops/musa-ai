package com.musa.ai.debate

/**
 * Pure hourly window telemetry for the Musa AI debate loop.
 *
 * Council Round 5, item C-040 (builds on C-035's M11–M15 measurements).
 * During a foreground window the tester records, once per hour, the
 * battery level, the approximate temperature, the charger state and the
 * rounds counter — the hourly slope is what reveals a leak or heat
 * build-up before it kills the test, which a single reading at window
 * end cannot do. This file is the pure, unit-tested core of that
 * measurement: sample validation, hourly indexing, per-window summary,
 * safety-stop thresholds, the screen-off test result, and the debate-log
 * entries that carry the readings (stage "fgs-hourly-telemetry" and
 * "fgs-screen-off-test"). It reads nothing from the device itself: the
 * caller supplies battery/temperature/charger/rounds values observed
 * from the phone's settings and the notification (see the C-040 device
 * plan for where each value is read).
 *
 * Safety thresholds (from the C-035 plan §5, unchanged): battery below
 * 15% or temperature at or above 45.0°C means pause the test for the
 * device's safety — a safety pause, not a design verdict.
 *
 * Purity rules (same as ForegroundWindowPolicy): no Android classes, no
 * clock access. Every function takes explicit inputs. No placeholders,
 * no stubs: every function here is complete.
 */
object HourlyWindowTelemetry {

    /** Stage of the debate-log entry that carries one hourly sample. */
    const val STAGE: String = "fgs-hourly-telemetry"

    /** Stage of the debate-log entry that carries a screen-off test result. */
    const val SCREEN_OFF_STAGE: String = "fgs-screen-off-test"

    /** One hour in milliseconds. */
    const val HOUR_MS: Long = 3_600_000L

    /** Battery safety floor: pause the test below this level (C-035 §5). */
    const val BATTERY_SAFETY_MIN_PERCENT: Int = 15

    /**
     * Temperature safety ceiling in tenths of a degree Celsius: 450 =
     * 45.0°C. Pause the test at or above this temperature (C-035 §5).
     */
    const val TEMP_SAFETY_MAX_C_TENTHS: Int = 450

    /** Length of the screen-off probe inside a window, in minutes. */
    const val SCREEN_OFF_TEST_MINUTES: Int = 10

    /**
     * One hourly reading inside a foreground window.
     *
     * @param hourIndex 0 for the reading at window start, 1 after one
     *   hour, and so on; a 5h window has readings 0..5.
     * @param batteryPercent battery level 0..100 at this hour.
     * @param temperatureCelsiusTenths approximate temperature in tenths
     *   of a degree Celsius (450 = 45.0°C), or null when the phone's
     *   settings show no temperature — a missing reading is recorded as
     *   missing, never invented.
     * @param isCharging true when the phone is plugged into a charger
     *   at this hour (changes the battery reading's meaning entirely).
     * @param roundsCompleted rounds counter from the notification at
     *   this hour; must never go backwards within a window.
     * @param notificationVisible true when the ongoing notification is
     *   still shown at this hour.
     */
    data class HourlySample(
        val hourIndex: Int,
        val batteryPercent: Int,
        val temperatureCelsiusTenths: Int?,
        val isCharging: Boolean,
        val roundsCompleted: Long,
        val notificationVisible: Boolean
    ) {
        init {
            require(hourIndex >= 0) { "hourIndex must be >= 0, was $hourIndex" }
            require(batteryPercent in 0..100) {
                "batteryPercent must be 0..100, was $batteryPercent"
            }
            require(temperatureCelsiusTenths == null || temperatureCelsiusTenths in -200..1000) {
                "temperatureCelsiusTenths out of plausible range: $temperatureCelsiusTenths"
            }
            require(roundsCompleted >= 0) {
                "roundsCompleted must be >= 0, was $roundsCompleted"
            }
        }

        /** Temperature in whole degrees Celsius, or null when unmeasured. */
        val temperatureCelsius: Int? get() = temperatureCelsiusTenths?.div(10)
    }

    /**
     * Which whole hour of the window [nowMs] falls in: 0 during the
     * first hour after [windowStartMs], 1 during the second, and so on.
     */
    fun hourIndexFor(nowMs: Long, windowStartMs: Long): Int {
        require(nowMs >= windowStartMs) {
            "nowMs ($nowMs) is before windowStartMs ($windowStartMs)"
        }
        return ((nowMs - windowStartMs) / HOUR_MS).toInt()
    }

    /**
     * True when this sample means the test must pause for the device's
     * safety: battery below [BATTERY_SAFETY_MIN_PERCENT], or temperature
     * at or above [TEMP_SAFETY_MAX_C_TENTHS] (45.0°C). A safety pause is
     * a pause, not a verdict on the design.
     */
    fun safetyStop(sample: HourlySample): Boolean =
        sample.batteryPercent < BATTERY_SAFETY_MIN_PERCENT ||
            (sample.temperatureCelsiusTenths != null &&
                sample.temperatureCelsiusTenths >= TEMP_SAFETY_MAX_C_TENTHS)

    /** Summary of one window's hourly samples. All fields are measured, never targets. */
    data class HourlyTelemetrySummary(
        /** Battery drop over the window in percentage points (first − last; negative means the charger added charge). */
        val batteryDropPercent: Int,
        /** Lowest battery level seen in the window. */
        val minBatteryPercent: Int,
        /** Highest temperature seen in tenths of °C, or null when no hour had a temperature. */
        val maxTemperatureCelsiusTenths: Int?,
        /** Hours in which the phone was charging. */
        val chargingHours: Int,
        /** Rounds completed between the first and the last sample. */
        val roundsCompletedInWindow: Long,
        /** Hours (after hour 0) in which the rounds counter did not move — a stall signal, not a verdict by itself. */
        val stalledHours: Int,
        /** Hours in which the ongoing notification was not visible. */
        val notificationMissingHours: Int
    )

    /**
     * Summarises one window's hourly samples. The list must be
     * non-empty and in hour order (hourIndex strictly increasing, rounds
     * never decreasing); anything else is a recording error and is
     * rejected rather than silently summarised.
     */
    fun summarize(samples: List<HourlySample>): HourlyTelemetrySummary {
        require(samples.isNotEmpty()) { "summarize needs at least one sample" }
        for (i in 1 until samples.size) {
            require(samples[i].hourIndex > samples[i - 1].hourIndex) {
                "samples must be in strictly increasing hour order: " +
                    "hour ${samples[i - 1].hourIndex} followed by hour ${samples[i].hourIndex}"
            }
            require(samples[i].roundsCompleted >= samples[i - 1].roundsCompleted) {
                "roundsCompleted must never go backwards within a window: " +
                    "${samples[i - 1].roundsCompleted} then ${samples[i].roundsCompleted}"
            }
        }
        val first = samples.first()
        val last = samples.last()
        val temperatures = samples.mapNotNull { it.temperatureCelsiusTenths }
        var stalled = 0
        for (i in 1 until samples.size) {
            if (samples[i].roundsCompleted == samples[i - 1].roundsCompleted) stalled++
        }
        return HourlyTelemetrySummary(
            batteryDropPercent = first.batteryPercent - last.batteryPercent,
            minBatteryPercent = samples.minOf { it.batteryPercent },
            maxTemperatureCelsiusTenths = temperatures.maxOrNull(),
            chargingHours = samples.count { it.isCharging },
            roundsCompletedInWindow = last.roundsCompleted - first.roundsCompleted,
            stalledHours = stalled,
            notificationMissingHours = samples.count { !it.notificationVisible }
        )
    }

    /**
     * The debate-log entry for one hourly sample. The reading goes in
     * BOTH the human-readable summary and the machine-readable
     * detailJson, so the device-test record can be rebuilt from the
     * exported log alone. Pass the current item and round when the
     * caller knows them (the service does); the "none"/0 defaults exist
     * only for a caller that has no resume point at all, and must never
     * be used to hide a known item/round.
     */
    fun logEntry(
        sample: HourlySample,
        windowStartMs: Long,
        nowMs: Long,
        itemId: String = "none",
        round: Int = 0
    ): DebateLogEntry {
        val tempText = sample.temperatureCelsiusTenths?.let {
            val sign = if (it < 0 && it / 10 == 0) "-" else ""
            "$sign${it / 10}.${kotlin.math.abs(it % 10)}°C"
        } ?: "unmeasured"
        val chargerText = if (sample.isCharging) "charging" else "not charging"
        val notificationText = if (sample.notificationVisible) "shown" else "MISSING"
        return DebateLogEntry(
            timestampMs = nowMs,
            itemId = itemId,
            round = round,
            stage = STAGE,
            summary = "FGS window hour ${sample.hourIndex} (window started $windowStartMs): " +
                "battery ${sample.batteryPercent}%, temperature $tempText, $chargerText, " +
                "rounds ${sample.roundsCompleted}, notification $notificationText.",
            geminiPosition = null,
            chatGptPosition = null,
            musaPosition = null,
            costUsd = null,
            detailJson = "{\"hourIndex\":${sample.hourIndex}," +
                "\"batteryPercent\":${sample.batteryPercent}," +
                "\"temperatureCelsiusTenths\":${sample.temperatureCelsiusTenths}," +
                "\"isCharging\":${sample.isCharging}," +
                "\"roundsCompleted\":${sample.roundsCompleted}," +
                "\"notificationVisible\":${sample.notificationVisible}}"
        )
    }

    /**
     * Result of the screen-off probe: the screen is turned off for
     * [SCREEN_OFF_TEST_MINUTES] minutes mid-window, then turned back on.
     * The service survives the probe when the notification is still
     * shown afterwards and the rounds counter has not gone backwards.
     * Whether the counter advanced during the probe is recorded
     * separately ([roundsAdvanced]) — a long round can legitimately
     * span the whole 10 minutes, so "did not advance" is an observation
     * to note, not a failure.
     */
    data class ScreenOffCheck(
        val screenOffMinutes: Int,
        val notificationVisibleAfter: Boolean,
        val roundsBefore: Long,
        val roundsAfter: Long
    ) {
        init {
            require(screenOffMinutes > 0) {
                "screenOffMinutes must be > 0, was $screenOffMinutes"
            }
            require(roundsBefore >= 0 && roundsAfter >= 0) {
                "rounds must be >= 0: before=$roundsBefore after=$roundsAfter"
            }
        }

        /** True when the rounds counter moved during the screen-off probe. */
        val roundsAdvanced: Boolean get() = roundsAfter > roundsBefore

        /**
         * True when the service survived the probe: notification still
         * shown and the counter did not go backwards. A counter that
         * did not advance is NOT a failure here (see above).
         */
        val passed: Boolean get() = notificationVisibleAfter && roundsAfter >= roundsBefore
    }

    /** The debate-log entry for a screen-off probe result. */
    fun screenOffLogEntry(
        check: ScreenOffCheck,
        itemId: String,
        round: Int,
        nowMs: Long
    ): DebateLogEntry {
        val notificationText =
            if (check.notificationVisibleAfter) "still shown" else "MISSING"
        val roundsText = if (check.roundsAdvanced) {
            "(advanced during screen-off)"
        } else {
            "(did not advance during screen-off)"
        }
        val resultText = if (check.passed) "PASSED" else "FAILED"
        return DebateLogEntry(
            timestampMs = nowMs,
            itemId = itemId,
            round = round,
            stage = SCREEN_OFF_STAGE,
            summary = "Screen-off probe (${check.screenOffMinutes} min): notification " +
                "$notificationText after screen-on; rounds ${check.roundsBefore} → " +
                "${check.roundsAfter} $roundsText. Result: $resultText.",
            geminiPosition = null,
            chatGptPosition = null,
            musaPosition = null,
            costUsd = null,
            detailJson = "{\"screenOffMinutes\":${check.screenOffMinutes}," +
                "\"notificationVisibleAfter\":${check.notificationVisibleAfter}," +
                "\"roundsBefore\":${check.roundsBefore}," +
                "\"roundsAfter\":${check.roundsAfter}," +
                "\"passed\":${check.passed}}"
        )
    }

    // ------------------------------------------------------------------
    // C-046 (Round 6) — real battery drain per hour, from MEASURED
    // samples (WindowBatterySampler on device), never estimates.
    // A charging hour changes the battery reading's meaning entirely:
    // a plugged-in hour can show a battery RISE while the loop still
    // burns power, so charging intervals are reported separately and
    // NEVER averaged into the drain rate. When every interval was
    // charging, there is no drain measurement at all — the report
    // says so instead of inventing a number.
    // ------------------------------------------------------------------

    /**
     * Battery change over one hour interval: from the sample at
     * [fromHourIndex] to the next sample. [drainPercentPerHour] is
     * positive when the battery fell (the loop consumed charge),
     * zero when it held, negative when it rose (charger adding more
     * than the loop burned). [charging] is true when the phone was
     * plugged in at either end of the interval — such an interval
     * must not enter the drain average.
     */
    data class HourlyDrainRate(
        val fromHourIndex: Int,
        val drainPercentPerHour: Int,
        val charging: Boolean
    )

    /**
     * One drain rate per consecutive pair of samples. Requires at
     * least two samples in strictly increasing hour order (the same
     * order rule as [summarize]); a single sample has no interval
     * to measure. Rounds are not involved here — this is purely the
     * battery slope between two hourly readings.
     */
    fun drainRates(samples: List<HourlySample>): List<HourlyDrainRate> {
        require(samples.size >= 2) { "drainRates needs at least two samples" }
        for (i in 1 until samples.size) {
            require(samples[i].hourIndex > samples[i - 1].hourIndex) {
                "samples must be in strictly increasing hour order: " +
                    "hour ${samples[i - 1].hourIndex} followed by hour ${samples[i].hourIndex}"
            }
        }
        val rates = mutableListOf<HourlyDrainRate>()
        for (i in 1 until samples.size) {
            val prev = samples[i - 1]
            val next = samples[i]
            val hours = (next.hourIndex - prev.hourIndex).coerceAtLeast(1)
            rates += HourlyDrainRate(
                fromHourIndex = prev.hourIndex,
                // Whole-percent readings: divide the drop by the
                // number of hours the interval spans.
                drainPercentPerHour = (prev.batteryPercent - next.batteryPercent) / hours,
                charging = prev.isCharging || next.isCharging
            )
        }
        return rates
    }

    /** Measured battery report for one window. All fields are measured, never targets. */
    data class WindowBatteryReport(
        /** Mean drain over the non-charging intervals, %/hour — null when every interval was charging. */
        val meanDrainPercentPerHour: Double?,
        /** Non-charging intervals that entered the mean. */
        val measuredIntervals: Int,
        /** Charging intervals, reported separately, never averaged in. */
        val chargingIntervals: Int,
        /** Total battery drop over the window in points (first − last; negative means the charger added charge). */
        val totalDropPercent: Int
    )

    /**
     * Summarises the window's battery cost from measured samples.
     * The mean drain covers ONLY non-charging intervals; when there
     * are none, [WindowBatteryReport.meanDrainPercentPerHour] is null
     * — "unmeasurable because the phone was charging", never 0.
     */
    fun batteryReport(samples: List<HourlySample>): WindowBatteryReport {
        require(samples.isNotEmpty()) { "batteryReport needs at least one sample" }
        val rates = if (samples.size >= 2) drainRates(samples) else emptyList()
        val measured = rates.filter { !it.charging }
        val mean = if (measured.isEmpty()) {
            null
        } else {
            measured.sumOf { it.drainPercentPerHour }.toDouble() / measured.size
        }
        return WindowBatteryReport(
            meanDrainPercentPerHour = mean,
            measuredIntervals = measured.size,
            chargingIntervals = rates.count { it.charging },
            totalDropPercent = samples.first().batteryPercent - samples.last().batteryPercent
        )
    }
}
