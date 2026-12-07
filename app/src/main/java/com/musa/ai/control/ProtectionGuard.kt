/*
 * C-025 — ProtectionGuard: Advanced Protection guard (never ask to disable it)
 * ============================================================================
 * Item:        C-025
 * Title:       ProtectionGuard — Advanced Protection guard
 * Path:        app/src/main/java/com/musa/ai/control/ProtectionGuard.kt
 * Problem:     Round 1 told the owner to keep Advanced Protection OFF as a
 *              setup step. That is a large security trade for an extra
 *              feature, and ChatGPT's critique item 6 calls it a RED LINE
 *              (adopted by the council): never ask the owner to disable
 *              device protection. What the app needs instead is a guard
 *              that detects when protection blocks the service, says so
 *              plainly, keeps chat and local AI working, and offers manual
 *              ADB control as the alternative — without ever making
 *              disabling protection a condition for installing or using
 *              the app.
 * Dependencies: NONE added. Settings.Secure reads + the C-011
 *              protection hook (controlStatus/setProtectionBlocked) are
 *              Android framework / project APIs. minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. Call ProtectionGuard.assess(context) when the control screen opens
 *      and after any unexpected service disconnect: it returns whether
 *      control is blocked and why, and syncs the C-011 protection flag
 *      so ExecutionEngine (C-016) refuses new plans with the same reason.
 *   2. When blocked, the UI shows BLOCKED_MESSAGE verbatim, keeps the
 *      chat screen fully working, and offers MANUAL_ADB_ALTERNATIVE.
 *      There is no button, link, or text anywhere that asks the owner to
 *      turn protection off.
 *   3. Record events: recordEnablementAttempt() when the owner tries to
 *      enable the service, recordServiceDisconnectedUnexpectedly() when
 *      the service dies without the owner stopping it. Repeated
 *      disconnects after enablement attempts are the observable symptom
 *      of a protection block (see the note below).
 * Test:       (a) Unit: with the service enabled and no disconnects,
 *              assess() returns NOT_BLOCKING. (b) Unit: after 2
 *              enablement attempts followed by unexpected disconnects,
 *              assess() returns BLOCKING_SUSPECTED and the C-011 flag is
 *              set. (c) On-device: enable the service, verify control
 *              works; if the device blocks it, verify the app shows the
 *              blocked message, chat still works, and no screen asks to
 *              disable protection.
 * Security / performance notes:
 *   - This guard NEVER asks the owner to disable Advanced Protection, in
 *     any screen, message, or guide. That is the adopted red line.
 *   - The guard detects the EFFECT (the service cannot stay enabled),
 *     not the toggle: there is NO public Android API on API 34 that
 *     exposes the Advanced Protection toggle, so any code claiming to
 *     read it directly would be invented. The assessment is honest
 *     about that (UNKNOWN when there is no evidence either way).
 *   - Assessment is a few SharedPreferences + Settings.Secure reads
 *     (< 5 ms); no polling, no background work.
 * Impact in numbers:
 *   - 0 prompts to disable protection (was: 1 setup step demanding it).
 *   - 1 blocked message, shown exactly when blocking is observed.
 *   - Chat + local AI keep working at 100% when control is blocked.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No public API on API 34 exposes the Advanced Protection toggle;
 *     the BLOCKING_SUSPECTED verdict is inference from observed
 *     behaviour (enablement attempts followed by unexpected disconnects),
 *     not a direct read — and it is labelled as such.
 *   - Whether Advanced Protection is currently on or off on the Honor
 *     600 Pro was never checked (Round 1 §12 item 8, still open); the
 *     guard reports UNKNOWN until it observes evidence.
 *   - No Gradle build was run in this round and no on-device test was run.
 */

package com.musa.ai.control

import android.content.Context
import android.content.SharedPreferences

/** What the guard concluded about device protection vs control. */
enum class ProtectionState {
    /** No evidence of blocking; control can run (or is not enabled yet). */
    NOT_BLOCKING,

    /** Observed behaviour suggests protection is blocking the service. */
    BLOCKING_SUSPECTED,

    /** No evidence either way (e.g. service never enabled yet). */
    UNKNOWN
}

/** Assessment result, with the plain-language reason for the UI. */
data class ProtectionAssessment(
    val state: ProtectionState,
    /** True when control must be treated as blocked right now. */
    val blocksControl: Boolean,
    /** Plain-language reason (Arabic), or null when not blocking. */
    val reasonText: String?
)

/**
 * Guards phone control against device-protection blocks — without ever
 * asking the owner to lower protection.
 */
object ProtectionGuard {

    /**
     * The exact message shown when protection blocks the service
     * (ChatGPT critique item 6 wording, adopted verbatim).
     */
    const val BLOCKED_MESSAGE: String = "ميزة التحكم غير متاحة مع إعدادات الحماية الحالية"

    /** The alternative offered when control is blocked (manual, no protection change). */
    const val MANUAL_ADB_ALTERNATIVE: String =
        "يمكنك التحكم في الهاتف يدوياً من الكمبيوتر عبر ADB " +
            "(مثل: adb shell input tap x y) بينما تستمر المحادثة والذكاء المحلي داخل التطبيق بشكل طبيعي."

    private const val PREFS_NAME = "musa_protection_guard_prefs"
    private const val KEY_ENABLEMENT_ATTEMPTS = "enablement_attempts"
    private const val KEY_UNEXPECTED_DISCONNECTS = "unexpected_disconnects"

    /** Disconnects-after-attempts threshold for BLOCKING_SUSPECTED. */
    const val BLOCKING_DISCONNECT_THRESHOLD = 2

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Records that the owner tried to enable the service (wizard step). */
    fun recordEnablementAttempt(context: Context) {
        val current = prefs(context).getInt(KEY_ENABLEMENT_ATTEMPTS, 0)
        prefs(context).edit().putInt(KEY_ENABLEMENT_ATTEMPTS, current + 1).apply()
    }

    /** Records that the service died without the owner stopping it. */
    fun recordServiceDisconnectedUnexpectedly(context: Context) {
        val current = prefs(context).getInt(KEY_UNEXPECTED_DISCONNECTS, 0)
        prefs(context).edit().putInt(KEY_UNEXPECTED_DISCONNECTS, current + 1).apply()
    }

    /** Clears the disconnect history (e.g. after control is observed working). */
    fun recordControlWorking(context: Context) {
        prefs(context).edit().putInt(KEY_UNEXPECTED_DISCONNECTS, 0).apply()
        MusaAccessibilityService.instance?.setProtectionBlocked(false, null)
    }

    /**
     * Assesses whether device protection blocks control, from observable
     * evidence only. Syncs the C-011 protection flag so the engine and
     * the status screen agree. Never asks the owner to change anything.
     */
    fun assess(context: Context): ProtectionAssessment {
        val serviceEnabled = PermissionChecks.isAccessibilityEnabled(context)
        val attempts = prefs(context).getInt(KEY_ENABLEMENT_ATTEMPTS, 0)
        val disconnects = prefs(context).getInt(KEY_UNEXPECTED_DISCONNECTS, 0)
        val suspected =
            attempts > 0 && disconnects >= BLOCKING_DISCONNECT_THRESHOLD && !serviceEnabled
        return when {
            suspected -> {
                MusaAccessibilityService.instance?.setProtectionBlocked(true, BLOCKED_MESSAGE)
                ProtectionAssessment(
                    state = ProtectionState.BLOCKING_SUSPECTED,
                    blocksControl = true,
                    reasonText = BLOCKED_MESSAGE
                )
            }
            serviceEnabled -> {
                MusaAccessibilityService.instance?.setProtectionBlocked(false, null)
                ProtectionAssessment(
                    state = ProtectionState.NOT_BLOCKING,
                    blocksControl = false,
                    reasonText = null
                )
            }
            else -> ProtectionAssessment(
                state = ProtectionState.UNKNOWN,
                blocksControl = false,
                reasonText = null
            )
        }
    }
}
