package com.musa.ai.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Musa Conversational UI — calm identity (ChatGPT proposal, 2026-12-06).
 *
 * Light is the default (see Theme.kt): the older screens (Settings / Memory /
 * Dashboard / Voice / Download) still hardcode light surfaces, so the dark
 * palette is defined here and ready, but only switched on after those screens
 * are migrated. The new chat screen itself reads only these colors.
 */
object MusaColors {
    // Light.
    val BackgroundLight = Color(0xFFF7F7F8)
    val SurfaceLight = Color(0xFFFFFFFF)
    val SurfaceVariantLight = Color(0xFFEAF0FA)
    val TextPrimaryLight = Color(0xFF20242B)
    val TextSecondaryLight = Color(0xFF6B7280)
    val MusaBlue = Color(0xFF536F9B)
    val MusaBlueDark = Color(0xFF42597C)
    val AccentLight = Color(0xFFEAF0FA)
    val Success = Color(0xFF23845B)
    val Warning = Color(0xFFC17B24)
    val Error = Color(0xFFC34F4F)
    val OnDeviceGreen = Color(0xFF15803D)
    val UserBubble = Color(0xFF536F9B)
    val UserBubbleText = Color(0xFFFFFFFF)

    // Dark (defined, not yet enabled app-wide).
    val BackgroundDark = Color(0xFF17191D)
    val SurfaceDark = Color(0xFF202329)
    val SurfaceVariantDark = Color(0xFF2A2E36)
    val TextPrimaryDark = Color(0xFFF1F2F4)
    val TextSecondaryDark = Color(0xFF9AA0AB)
}
