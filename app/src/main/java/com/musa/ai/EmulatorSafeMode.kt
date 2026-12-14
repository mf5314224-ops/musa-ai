package com.musa.ai

import android.os.Build

/**
 * Emulator safe mode (Gemini hard-problems batch 1, H001-H032).
 *
 * Why: on the CI emulator (no KVM, TCG software CPU + swiftshader)
 * the Liquid Glass surfaces — blueprint grid drawBehind, multi-stop
 * gradients, radial glow orb — are the most expensive first-frame
 * work, and system_server ANRs ("Process system isn't responding")
 * repeatedly hid the onboarding/model screen (CI 308/313/326/329/332:
 * build green, emulator red). Safe mode renders the SAME screens,
 * texts, buttons and testTags with flat solid surfaces so the first
 * frame is cheap; nothing is hidden and no feature is removed.
 *
 * Activation, in order:
 *  1. Explicit intent extra [EXTRA] wins both ways — the smoke script
 *     passes `true`; `false` forces full UI even on an emulator.
 *  2. Otherwise, strong emulator signals only (goldfish/ranchu/
 *     sdk_gphone/...). A real phone (e.g. Honor VKP-NX9) never matches,
 *     and neither does Robolectric (fingerprint/model "robolectric"),
 *     so Roborazzi screenshots keep the full Liquid Glass look.
 *
 * Pure functions ([isEmulator], [resolve], [policy]) are JVM-unit-
 * tested; [current] is the only Android-touching entry point.
 */
object EmulatorSafeMode {
    const val EXTRA = "musa_emulator_safe_mode"

    data class Signals(
        val fingerprint: String = "",
        val model: String = "",
        val manufacturer: String = "",
        val brand: String = "",
        val device: String = "",
        val product: String = "",
        val hardware: String = "",
    )

    /** What safe mode turns off. All false = full Liquid Glass. */
    data class Policy(
        val flatSurfaces: Boolean,
        val disableGrid: Boolean,
        val disableGlow: Boolean,
    )

    fun isEmulator(s: Signals): Boolean {
        val fp = s.fingerprint.lowercase()
        val model = s.model.lowercase()
        val hardware = s.hardware.lowercase()
        val product = s.product.lowercase()
        val device = s.device.lowercase()
        return fp.startsWith("generic") ||
            fp.contains("emulator") ||
            hardware.contains("goldfish") ||
            hardware.contains("ranchu") ||
            product.contains("sdk_gphone") ||
            product.contains("sdk_google") ||
            device.contains("generic") ||
            model.contains("emulator") ||
            model.contains("android sdk built for")
    }

    /** Explicit extra wins; null extra falls back to detection. */
    fun resolve(extra: Boolean?, signals: Signals): Boolean =
        extra ?: isEmulator(signals)

    fun policy(safeMode: Boolean): Policy =
        if (safeMode) Policy(flatSurfaces = true, disableGrid = true, disableGlow = true)
        else Policy(flatSurfaces = false, disableGrid = false, disableGlow = false)

    fun current(extra: Boolean?): Boolean = resolve(
        extra,
        Signals(
            fingerprint = Build.FINGERPRINT ?: "",
            model = Build.MODEL ?: "",
            manufacturer = Build.MANUFACTURER ?: "",
            brand = Build.BRAND ?: "",
            device = Build.DEVICE ?: "",
            product = Build.PRODUCT ?: "",
            hardware = Build.HARDWARE ?: "",
        ),
    )
}
