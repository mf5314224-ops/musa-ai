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

    // Dark — OLED Deep Obsidian & Glassmorphism identity (2026-12-07).
    /** Deep Obsidian background. */
    val Obsidian = Color(0xFF0D0E12)
    val BackgroundDark = Obsidian
    /** Card surface. */
    val CardSurface = Color(0xFF16181F)
    val SurfaceDark = CardSurface
    /** Slightly lighter surface for inputs / nested cards. */
    val CardSurfaceVariant = Color(0xFF1E212B)
    val SurfaceVariantDark = CardSurfaceVariant
    val TextPrimaryDark = Color(0xFFF1F2F4)
    val TextSecondaryDark = Color(0xFF9AA0AB)

    /** Hairline glass border: 1.dp, white at 8% alpha. */
    val GlassBorder = Color.White.copy(alpha = 0.08f)

    /** Electric calm accent — indigo end of the gradient. */
    val AccentIndigo = Color(0xFF6366F1)
    /** Electric calm accent — sky end of the gradient. */
    val AccentSky = Color(0xFF38BDF8)
    /** Accent gradient (indigo → sky), horizontal. */
    val AccentGradient: Brush = Brush.horizontalGradient(
        listOf(AccentIndigo, AccentSky)
    )
    /** Accent gradient (indigo → sky), vertical. */
    val AccentGradientVertical: Brush = Brush.verticalGradient(
        listOf(AccentIndigo, AccentSky)
    )

    /** Emerald success. */
    val SuccessEmerald = Color(0xFF10B981)
    /** Amber — approval cards. */
    val ApprovalAmber = Color(0xFFF59E0B)
    /** Coral red — emergency stop / kill switch. */
    val EmergencyRed = Color(0xFFEF4444)
}
