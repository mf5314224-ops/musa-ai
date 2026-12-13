package com.musa.ai.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Musa Conversational UI — calm identity (ChatGPT proposal, 2026-12-06),
 * extended 2026-12-07 with the OLED Dark & Glassmorphism identity
 * (Senior UI/UX Designer & Jetpack Compose Architect order).
 *
 * Fix 4 (2026-12-06): the dark palette is now enabled app-wide via the
 * user preference (Settings → المظهر). Both palettes are used: the chat
 * screen reads only theme colors, and the older screens were migrated
 * from hardcoded light colors to the same theme colors.
 *
 * The old light values are kept untouched: the Settings LIGHT choice
 * still renders the legacy calm light palette. The new identity lives
 * in the dark palette (Obsidian background, glass cards, electric
 * indigo→sky accent).
 */
object MusaColors {
    // Light (legacy calm palette — unchanged).
    val BackgroundLight = Color(0xFF050B11)
    val SurfaceLight = Color(0xFF0A141F)
    val SurfaceVariantLight = Color(0xFF101E2E)
    val TextPrimaryLight = Color(0xFFF8FAFC)
    val TextSecondaryLight = Color(0xFF94A3B8)
    val MusaBlue = Color(0xFF00DEFF)
    val MusaBlueDark = Color(0xFF42597C)
    val AccentLight = Color(0xFFEAF0FA)
    val Success = Color(0xFF23845B)
    val Warning = Color(0xFFC17B24)
    val Error = Color(0xFFC34F4F)
    val OnDeviceGreen = Color(0xFF15803D)
    val UserBubble = Color(0xFF536F9B)
    val UserBubbleText = Color(0xFFFFFFFF)

    // Dark — OLED Deep Obsidian & Glassmorphism identity (2026-12-07).
    /** Deep Obsidian background. */
    val Obsidian = Color(0xFF050B11) // blueprint deep navy
    val BackgroundDark = Obsidian
    /** Card surface. */
    val CardSurface = Color(0xE60A141F) // translucent glass navy
    val SurfaceDark = CardSurface
    /** Slightly lighter surface for inputs / nested cards. */
    val CardSurfaceVariant = Color(0xE6101E2E)
    val SurfaceVariantDark = CardSurfaceVariant
    val TextPrimaryDark = Color(0xFFF1F2F4)
    val TextSecondaryDark = Color(0xFF94A3B8)

    /** Hairline glass border: 1.dp, white at 8% alpha. */
    val GlassBorder = Color(0xFF00DEFF).copy(alpha = 0.35f)

    /** Electric calm accent — indigo end of the gradient. */
    val AccentIndigo = Color(0xFF00DEFF) // blueprint cyan
    /** Electric calm accent — sky end of the gradient. */
    val AccentSky = Color(0xFF10B981) // blueprint teal
    /** Accent gradient (indigo → sky), horizontal. */
    val AccentGradient: Brush = Brush.horizontalGradient(
        listOf(AccentIndigo, AccentSky)
    )
    /** Accent gradient (indigo → sky), vertical. */
    val AccentGradientVertical: Brush = Brush.verticalGradient(
        listOf(AccentIndigo, AccentSky)
    )

    /** Emerald success. */
    val SuccessEmerald = Color(0xFF2DFF7A)
    /** Amber — approval cards. */
    val ApprovalAmber = Color(0xFFF59E0B)
    /** Coral red — emergency stop / kill switch. */
    val EmergencyRed = Color(0xFFEF4444)
}
