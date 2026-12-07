package com.musa.ai.debate

/**
 * Pure foreground-window timeout handling for the Musa AI debate loop.
 *
 * Council Round 4, item C-035. Answers, with evidence, the question
 * Round 3 asked for: what does the system actually do when a dataSync
 * foreground service reaches its cap, and what must the app do about it.
 *
 * VERDICT (verified against the official Android documentation,
 * developer.android.com/develop/background-work/services/fgs/timeout,
 * read 2026-12-06 — do not take the older Round 2 wording on trust):
 *
 * 1. `Service.onTimeout(int, int)` — the two-argument callback that
 *    fires for dataSync (and mediaProcessing) at the 6h/24h cap — was
 *    introduced in Android 15 (API 35, VANILLA_ICE_CREAM). It does NOT
 *    exist in API 34. The app's compileSdk/targetSdk are 34
 *    (app/build.gradle.kts), so this method CANNOT be overridden here:
 *    adding the override would fail compilation. It becomes available
 *    only after a compileSdk + targetSdk bump to 35 (owned by C-032's
 *    build work, not by this item), AND only on a device running
 *    API 35+ whose app targets API 35+ (the docs: "If an app targets
 *    Android 15 or higher, the system places restrictions...").
 *    When it fires, the service is no longer considered foreground and
 *    has a few seconds to call `stopSelf()`; otherwise the system
 *    throws RemoteServiceException ("A foreground service of type
 *    [type] did not stop within its timeout").
 *
 * 2. `Service.onTimeout(int)` — the one-argument callback that DOES
 *    exist in API 34 — fires ONLY for FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
 *    (3-minute timeout). It never fires for dataSync. Overriding it in
 *    DebateForegroundService would be dead code, so it is deliberately
 *    NOT overridden.
 *
 * 3. Consequence for THIS app today (compileSdk/targetSdk 34): there is
 *    NO system callback the service can receive at the dataSync cap.
 *    The only in-app stop path is the app's own watchdog
 *    (DebateForegroundService.startWindowWatchdog: delay(windowMs) then
 *    [endForegroundWindow]-equivalent). Whether the system forcibly
 *    stops a dataSync service at 6h on an API-34 device, or only refuses
 *    the next start with ForegroundServiceStartNotAllowedException
 *    ("Time limit already exhausted for foreground service type
 *    dataSync"), is UNVERIFIED — Phase 0 of the C-035 device test
 *    records the device's actual Android version and what the system
 *    does at the cap; it is a measurement, not an assumption.
 *
 * 4. The future wiring is already prepared: when the SDK bump lands,
 *    add exactly this override to DebateForegroundService —
 *        override fun onTimeout(startId: Int, fgsType: Int) {
 *            serviceScope.launch { endForegroundWindow() }
 *        }
 *    — and NOTHING else: [endForegroundWindow] already pauses the loop,
 *    saves the PAUSED resume point marked WINDOW_EXHAUSTED_MARKER, logs
 *    the window end with the real item/round, and stops the service.
 *    The [windowEndResumePoint] / [windowEndLogEntry] builders below
 *    are the pure, unit-tested core of that path, shared by the
 *    watchdog today and by onTimeout after the bump.
 *
 * Purity rules (same as ForegroundWindowPolicy): no Android classes, no
 * clock access. Every function takes explicit inputs, so tests inject
 * everything. No placeholders, no stubs: every function here is complete.
 */
object ForegroundWindowTimeout {

    /** API level that introduced `Service.onTimeout(int, int)`. */
    const val ON_TIMEOUT_TWO_ARG_MIN_API: Int = 35

    /** API level that introduced `Service.onTimeout(int)` (shortService only). */
    const val ON_TIMEOUT_ONE_ARG_MIN_API: Int = 34

    /** dataSync cap: 6 hours of foreground run per rolling 24 hours. */
    const val DATA_SYNC_CAP_HOURS: Long = 6L

    /**
     * What the system does at the dataSync cap for a given device API
     * level and targetSdk.
     */
    enum class SystemTimeoutBehaviour {
        /**
         * Device API 35+ AND targetSdk 35+: the system calls
         * `Service.onTimeout(startId, fgsType)` at the 6h cap and the
         * service has a few seconds to stopSelf().
         */
        TWO_ARG_CALLBACK,

        /**
         * Anything else (including this app today: targetSdk 34): no
         * system callback exists for dataSync. The app's own watchdog
         * is the only stop path; what the system does at the cap is
         * observed on the device, not assumed.
         */
        NO_CALLBACK_WATCHDOG_ONLY
    }

    /**
     * True only when the two-argument dataSync timeout callback can
     * fire: the device runs API 35+ AND the app targets API 35+.
     * Both conditions come straight from the official timeout page.
     */
    fun dataSyncTimeoutCallbackApplies(deviceApiLevel: Int, targetSdk: Int): Boolean =
        deviceApiLevel >= ON_TIMEOUT_TWO_ARG_MIN_API &&
            targetSdk >= ON_TIMEOUT_TWO_ARG_MIN_API

    /** The one-argument onTimeout never applies to dataSync (shortService only). */
    fun oneArgTimeoutAppliesToDataSync(): Boolean = false

    /** [SystemTimeoutBehaviour] for a given device API level and targetSdk. */
    fun systemTimeoutBehaviour(deviceApiLevel: Int, targetSdk: Int): SystemTimeoutBehaviour =
        if (dataSyncTimeoutCallbackApplies(deviceApiLevel, targetSdk)) {
            SystemTimeoutBehaviour.TWO_ARG_CALLBACK
        } else {
            SystemTimeoutBehaviour.NO_CALLBACK_WATCHDOG_ONLY
        }

    /**
     * The lastError text written on a window end. Starts with
     * [DebateForegroundService.WINDOW_EXHAUSTED_MARKER] so DebateWorker
     * recognises it and waits out the cooldown before re-arming.
     */
    fun windowEndLastError(windowHours: Long, cooldownHours: Long): String =
        DebateForegroundService.WINDOW_EXHAUSTED_MARKER +
            ": foreground window of ${windowHours}h ended " +
            "(Android 14+ dataSync cap: 6h per 24h). WorkManager re-arms " +
            "the loop after the ${cooldownHours}h cooldown."

    /**
     * The resume point a window end must save: the loop is PAUSED (not
     * stopped — the owner did not ask for a stop), marked with
     * WINDOW_EXHAUSTED_MARKER, and the current item, the round inside
     * the item and the total rounds are carried over UNCHANGED from
     * [current]. Losing the round number here would make the worker
     * re-arm from the wrong round, so preservation is the property the
     * unit test pins down.
     */
    fun windowEndResumePoint(
        current: DebateResumePoint,
        windowHours: Long,
        cooldownHours: Long,
        nowMs: Long
    ): DebateResumePoint = current.copy(
        status = "PAUSED",
        updatedAtMs = nowMs,
        lastError = windowEndLastError(windowHours, cooldownHours)
    )

    /**
     * The debate-log entry for a window end. Unlike the pre-C-035
     * service code, which logged itemId "none" and round 0, this entry
     * carries the REAL item and round, so the device test can compare
     * the round in the log against the resume point (M5/M9).
     */
    fun windowEndLogEntry(
        itemId: String,
        round: Int,
        windowHours: Long,
        cooldownHours: Long,
        nowMs: Long
    ): DebateLogEntry = DebateLogEntry(
        timestampMs = nowMs,
        itemId = itemId,
        round = round,
        stage = "foreground-window-exhausted",
        summary = "Foreground window ended after ${windowHours}h " +
            "(Android 14+ dataSync cap is 6h per 24h). The loop is paused, " +
            "not stopped; WorkManager re-arms it after the " +
            "${cooldownHours}h cooldown.",
        geminiPosition = null,
        chatGptPosition = null,
        musaPosition = null,
        costUsd = null,
        detailJson = null
    )
}
