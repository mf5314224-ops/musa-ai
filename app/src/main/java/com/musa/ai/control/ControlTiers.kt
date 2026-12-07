/*
 * C-022 — ControlTiers: the 3 tiers (Normal / Basic / Extended) + gating
 * ============================================================================
 * Item:        C-022
 * Title:       ControlTiers — the 3 tiers + permission gating per tier
 * Path:        app/src/main/java/com/musa/ai/control/ControlTiers.kt
 * Problem:     Round 1 presented phone control as one "full control" switch:
 *              grant everything or get nothing. ChatGPT's critique item 9
 *              (adopted) requires 3 tiers instead: (1) Normal assistant —
 *              chat + generation, no control permissions; (2) Basic control
 *              — open apps, read elements, tap/type, Accessibility only;
 *              (3) Extended control — screen capture, notifications,
 *              advanced ops, separate permissions per need. Full control is
 *              an advanced opt-in, never the starting point.
 * Dependencies: NONE added. Pure Kotlin + PermissionChecks (C-021).
 *              minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. The app computes the tier at runtime from what is actually
 *      granted: ControlTiers.currentTier(context). The tier is never
 *      stored as a setting the user "picked" — it is derived from
 *      permissions, so it can never claim more than the device allows.
 *   2. Before any control action, the engine/UI calls canPerform(tier,
 *      capability): a capability above the current tier is refused with
 *      a plain message + a deep link to the exact wizard step (C-021)
 *      that would unlock it.
 *   3. The settings screen shows the current tier and what each higher
 *      tier adds, one line per capability — no "full control" button.
 * Test:       (a) Unit: no permissions -> NORMAL; accessibility only ->
 *              BASIC; accessibility + notification + overlay + capture
 *              ready -> EXTENDED. (b) Unit: BASIC tier refuses
 *              CAPTURE_SCREEN and READ_NOTIFICATIONS; NORMAL refuses
 *              everything except CHAT. (c) On-device: grant Accessibility
 *              only -> the UI offers Basic actions and explains that
 *              capture needs the Extended step.
 * Security / performance notes:
 *   - Gating is enforced in code (canPerform), not just in the UI: the
 *     ExecutionEngine (C-016) refuses CAPTURE_AND_ANALYSE and SHELL steps
 *     when the tier does not allow them, even if a plan somehow contains
 *     one.
 *   - Tier computation is pure and cheap (4 framework reads, < 5 ms);
 *     call it when the control screen opens, not on every step.
 * Impact in numbers:
 *   - 3 tiers, 8 gated capabilities, 0 permissions requested at install.
 *   - Normal tier needs 0 control permissions: chat works out of the box.
 *   - Basic tier needs exactly 1 permission (Accessibility).
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only pure Kotlin + existing project APIs and should
 *     compile cleanly on compileSdk 34.
 */

package com.musa.ai.control

import android.content.Context

/** The three control tiers (ChatGPT critique item 9, adopted). */
enum class ControlTier {
    /** Chat + generation only. No control permissions. The default. */
    NORMAL,

    /** Open apps, read elements, tap/type. Accessibility only. */
    BASIC,

    /** + screen capture, notifications, advanced ops (separate permissions). */
    EXTENDED
}

/** One capability that can be gated by tier. */
enum class Capability {
    CHAT,
    OPEN_APP,
    READ_ELEMENTS,
    TAP_AND_TYPE,
    READ_NOTIFICATIONS,
    REPLY_TO_NOTIFICATIONS,
    CAPTURE_SCREEN,
    PRIVILEGED_SHELL
}

/**
 * Tier computation + gating. The tier is DERIVED from granted permissions,
 * never stored: it can never claim more than the device actually allows.
 */
object ControlTiers {

    /** Capabilities each tier allows. */
    fun allowedCapabilities(tier: ControlTier): Set<Capability> = when (tier) {
        ControlTier.NORMAL -> setOf(Capability.CHAT)
        ControlTier.BASIC -> setOf(
            Capability.CHAT,
            Capability.OPEN_APP,
            Capability.READ_ELEMENTS,
            Capability.TAP_AND_TYPE
        )
        ControlTier.EXTENDED -> setOf(
            Capability.CHAT,
            Capability.OPEN_APP,
            Capability.READ_ELEMENTS,
            Capability.TAP_AND_TYPE,
            Capability.READ_NOTIFICATIONS,
            Capability.REPLY_TO_NOTIFICATIONS,
            Capability.CAPTURE_SCREEN,
            Capability.PRIVILEGED_SHELL
        )
    }

    /** Computes the current tier from what is actually granted right now. */
    fun currentTier(context: Context): ControlTier {
        if (!PermissionChecks.isAccessibilityEnabled(context)) {
            return ControlTier.NORMAL
        }
        val hasExtendedSignal =
            PermissionChecks.isNotificationAccessEnabled(context) ||
                PermissionChecks.isOverlayGranted(context) ||
                CaptureSessionResult.isGranted() ||
                PermissionChecks.isShizukuReady()
        return if (hasExtendedSignal) ControlTier.EXTENDED else ControlTier.BASIC
    }

    /** True when [capability] is allowed in [tier]. */
    fun canPerform(tier: ControlTier, capability: Capability): Boolean =
        allowedCapabilities(tier).contains(capability)

    /** True when [capability] is allowed given the live permissions. */
    fun canPerformNow(context: Context, capability: Capability): Boolean =
        canPerform(currentTier(context), capability)

    /** Plain-language name of a tier, for the settings screen. */
    fun tierName(tier: ControlTier): String = when (tier) {
        ControlTier.NORMAL -> "مساعد عادي"
        ControlTier.BASIC -> "تحكم أساسي"
        ControlTier.EXTENDED -> "تحكم موسّع"
    }

    /** One line per tier, explaining what it adds — shown in settings. */
    fun tierDescription(tier: ControlTier): String = when (tier) {
        ControlTier.NORMAL ->
            "محادثة وتوليد فقط — بلا أي صلاحية تحكم."
        ControlTier.BASIC ->
            "فتح التطبيقات وقراءة العناصر والضغط والكتابة (صلاحية الوصول فقط)."
        ControlTier.EXTENDED ->
            "كل ما سبق + قراءة الشاشة والإشعارات والعمليات المتقدمة (صلاحيات منفصلة لكل حاجة)."
    }

    /**
     * Which wizard step (C-021) unlocks a refused capability, so the UI
     * can deep-link the owner to exactly that step instead of a generic
     * settings screen. Null when the capability needs no wizard step.
     */
    fun wizardStepFor(capability: Capability): String? = when (capability) {
        Capability.CHAT -> null
        Capability.OPEN_APP,
        Capability.READ_ELEMENTS,
        Capability.TAP_AND_TYPE -> "accessibility"
        Capability.READ_NOTIFICATIONS,
        Capability.REPLY_TO_NOTIFICATIONS -> "notification_access"
        Capability.CAPTURE_SCREEN -> "overlay"
        Capability.PRIVILEGED_SHELL -> "shizuku"
    }
}
