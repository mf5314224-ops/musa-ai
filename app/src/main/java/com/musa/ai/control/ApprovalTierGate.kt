package com.musa.ai.control

/**
 * Round 10 — tier enforcement in approvals.
 *
 * An approval request may declare "capability" and/or "tier" in its JSON.
 * When it declares neither, the capability is inferred from the command
 * text and unknown commands fail closed as PRIVILEGED_SHELL (EXTENDED).
 * Approving is allowed only when the live tier allows the capability;
 * rejecting is always allowed (safe direction).
 */
object ApprovalTierGate {

    data class Decision(
        val capability: Capability,
        val requiredTier: ControlTier,
        val allowed: Boolean,
        val reasonAr: String
    )

    fun parseCapability(raw: String): Capability? =
        Capability.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }

    fun parseTier(raw: String): ControlTier? =
        ControlTier.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }

    fun requiredTierFor(capability: Capability): ControlTier = when (capability) {
        Capability.CHAT -> ControlTier.NORMAL
        Capability.OPEN_APP, Capability.READ_ELEMENTS,
        Capability.TAP_AND_TYPE -> ControlTier.BASIC
        Capability.READ_NOTIFICATIONS, Capability.REPLY_TO_NOTIFICATIONS,
        Capability.CAPTURE_SCREEN, Capability.PRIVILEGED_SHELL -> ControlTier.EXTENDED
    }

    /** Fail-closed inference when the request declares no capability. */
    fun inferCapability(command: String): Capability {
        val c = command.lowercase()
        return when {
            listOf("screenshot", "capture", "لقطة شاشة", "صور الشاشة").any { it in c } ->
                Capability.CAPTURE_SCREEN
            listOf("notification", "إشعار", "اشعار").any { it in c } ->
                Capability.READ_NOTIFICATIONS
            listOf("tap", "click", "type", "اضغط", "اكتب").any { it in c } ->
                Capability.TAP_AND_TYPE
            listOf("open app", "launch", "افتح تطبيق").any { it in c } ->
                Capability.OPEN_APP
            listOf("read screen", "dump", "اقرأ الشاشة").any { it in c } ->
                Capability.READ_ELEMENTS
            // Shell-like or unknown: never guess down.
            else -> Capability.PRIVILEGED_SHELL
        }
    }

    fun decide(
        currentTier: ControlTier,
        declaredCapability: String,
        declaredTier: String,
        command: String
    ): Decision {
        val capability = parseCapability(declaredCapability) ?: inferCapability(command)
        val declared = parseTier(declaredTier)
        val required = maxOf(requiredTierFor(capability), declared ?: ControlTier.NORMAL)
        val allowed = currentTier.ordinal >= required.ordinal &&
            ControlTiers.canPerform(currentTier, capability)
        val reason = if (allowed) {
            "مسموح في مستوى ${ControlTiers.tierName(currentTier)}"
        } else {
            "محتاج مستوى ${ControlTiers.tierName(required)}، والمستوى الحالي " +
                "${ControlTiers.tierName(currentTier)}. فعّل الصلاحية من الإعدادات الأول."
        }
        return Decision(capability, required, allowed, reason)
    }
}
