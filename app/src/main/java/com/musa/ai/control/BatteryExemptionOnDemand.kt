/*
 * C-024 — BatteryExemptionOnDemand: battery exemption only when a long task runs
 * ============================================================================
 * Item:        C-024
 * Title:       BatteryExemptionOnDemand — battery exemption on demand
 * Path:        app/src/main/java/com/musa/ai/control/BatteryExemptionOnDemand.kt
 * Problem:     Round 1 asked for the battery-optimisation exemption at
 *              setup, for every install. ChatGPT's critique item 7
 *              (adopted) points out the cost: the owner may notice bigger
 *              battery drain, background activity and heat — for a
 *              permission he may never need. The exemption is therefore
 *              requested ONLY when a long task actually runs, with a plain
 *              explanation, and the owner's choice is recorded.
 * Dependencies: NONE added. PowerManager + Settings
 *              ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS are Android
 *              framework APIs. minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. The ExecutionEngine (C-016) — or the UI before starting a plan
 *      the owner marked "long" — calls maybeRequest(activity): it does
 *      nothing when the exemption is already granted or when the owner
 *      already declined (recorded choice is respected; the owner is
 *      never nagged twice).
 *   2. When it asks, it shows the exact explanation string below first
 *      (in the app UI), then opens the system screen. The system screen
 *      is the authority: the owner can still say no there.
 *   3. The choice is recorded in SharedPreferences (granted / declined /
 *      never asked) and shown on the permission-status screen (C-023).
 * Test:       (a) Unit: with exemption already granted, maybeRequest
 *              returns ALREADY_GRANTED and opens nothing. (b) Unit: with
 *              a recorded decline, maybeRequest returns DECLINED_BEFORE
 *              and opens nothing (no nagging). (c) On-device: start a
 *              long plan without the exemption -> the explanation appears,
 *              the system screen opens on approval, and the plan then runs
 *              in the background without being killed.
 * Security / performance notes:
 *   - Requesting the exemption only for real long tasks keeps the
 *     battery/heat cost tied to actual use — the owner never pays it
 *     for a feature he never runs.
 *   - The recorded decline is respected forever (until the owner changes
 *     it from settings): asking again after a "no" would be nagging, and
 *     nagging is how owners start approving things without reading them.
 * Impact in numbers:
 *   - 0 prompts at setup (was: 1 prompt for every install).
 *   - 1 prompt per long task at most, and only until the owner answers.
 *   - 1 framework read (isIgnoringBatteryOptimizations) per check.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only stable framework APIs present since API 26 and
 *     should compile cleanly on compileSdk 34.
 *   - Whether MagicOS 11 honours the standard exemption Intent without
 *     an extra "app launch" setting on this device is unverified — the
 *     guide (C-023) flags the MagicOS autostart path as unverified too.
 */

package com.musa.ai.control

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/** Outcome of asking for the battery exemption. */
enum class BatteryExemptionOutcome {
    /** Already exempt — nothing was shown. */
    ALREADY_GRANTED,

    /** The system screen was opened (the owner decides there). */
    ASKED,

    /** The owner declined before — respected, nothing was shown. */
    DECLINED_BEFORE,

    /** The caller is not an Activity (cannot open the system screen). */
    NOT_AN_ACTIVITY
}

/**
 * Battery exemption, on-demand only. The exemption is never requested at
 * setup and never requested for a short task — only when a long task
 * actually runs.
 */
object BatteryExemptionOnDemand {

    /**
     * The exact explanation shown to the owner before the system screen
     * opens (ChatGPT critique item 7 wording, adopted verbatim).
     */
    const val EXPLANATION: String = "قد يتوقف التحكم في الخلفية إذا لم تسمح بهذا الإعداد"

    private const val PREFS_NAME = "musa_battery_exemption_prefs"
    private const val KEY_CHOICE = "owner_choice"

    private enum class OwnerChoice { NEVER_ASKED, GRANTED, DECLINED }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun ownerChoice(context: Context): OwnerChoice {
        val raw = prefs(context).getString(KEY_CHOICE, null) ?: return OwnerChoice.NEVER_ASKED
        return try {
            OwnerChoice.valueOf(raw)
        } catch (e: IllegalArgumentException) {
            OwnerChoice.NEVER_ASKED
        }
    }

    /** Records the owner's choice. Called only from the app UI. */
    fun recordChoice(context: Context, granted: Boolean) {
        prefs(context).edit()
            .putString(KEY_CHOICE, if (granted) OwnerChoice.GRANTED.name else OwnerChoice.DECLINED.name)
            .apply()
    }

    /** True when the owner previously declined (ask again is nagging). */
    fun wasDeclined(context: Context): Boolean =
        ownerChoice(context) == OwnerChoice.DECLINED

    /** True when the app is currently exempt from battery optimisation. */
    fun isExempt(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Requests the exemption ONLY when a long task actually runs.
     * Does nothing when already exempt or when the owner already
     * declined. Returns what happened; the caller shows [EXPLANATION]
     * in its own UI before calling this.
     */
    fun maybeRequest(activity: Activity): BatteryExemptionOutcome {
        if (isExempt(activity)) return BatteryExemptionOutcome.ALREADY_GRANTED
        if (wasDeclined(activity)) return BatteryExemptionOutcome.DECLINED_BEFORE
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${activity.packageName}")
        }
        return try {
            activity.startActivity(intent)
            BatteryExemptionOutcome.ASKED
        } catch (e: Exception) {
            MusaAccessibilityService.instance?.audit(
                "battery", "battery exemption intent threw ${e.javaClass.simpleName}", "failed"
            )
            BatteryExemptionOutcome.NOT_AN_ACTIVITY
        }
    }

    /** Re-checks the live state after the owner returns from the system screen. */
    fun refreshAfterSystemScreen(context: Context) {
        recordChoice(context, isExempt(context))
    }
}
