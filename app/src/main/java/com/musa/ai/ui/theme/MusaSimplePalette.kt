// Radical simple redesign (Gemini, Mahmoud verdict 2026-12-15):
// palette + compact typography only. LocalReducedMotion /
// MusaLiquidGlassTheme / MusaTypography already exist in this
// package (Batch5/Theme.kt) — redefining them would clash.
package com.musa.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object MusaPalette {
    val Background = Color(0xFF0B0E14)
    val SurfaceElevated = Color(0xFF131822)
    val GlassSurface = Color(0xCC171E2B)
    val GlassBorder = Color(0x29FFFFFF)
    val UserBubble = Color(0xFF1E3A5F)
    val AssistantBubble = Color(0xFF141A24)
    val Accent = Color(0xFF4DA3FF)
    val AccentSoft = Color(0x264DA3FF)
    val TextPrimary = Color(0xFFECEFF4)
    val TextSecondary = Color(0xFF9AA4B2)
    val TextMuted = Color(0xFF6E7787)
    val SafeGreen = Color(0xFF34C77B)
    val WarningAmber = Color(0xFFF2B34B)
    val DangerRed = Color(0xFFE55B5B)
}

val MusaSimpleDarkColors = darkColorScheme(
    primary = MusaPalette.Accent,
    onPrimary = Color(0xFF071320),
    background = MusaPalette.Background,
    onBackground = MusaPalette.TextPrimary,
    surface = MusaPalette.SurfaceElevated,
    onSurface = MusaPalette.TextPrimary,
    surfaceVariant = MusaPalette.GlassSurface,
    onSurfaceVariant = MusaPalette.TextSecondary,
    outline = MusaPalette.GlassBorder,
    error = MusaPalette.DangerRed,
    onError = Color.White
)

/**
 * مقياس خطوط عربي مضغوط ومريح للقراءة اليومية بدل الخطوط الضخمة.
 */
val MusaSimpleTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 18.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.SemiBold,
        color = MusaPalette.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        color = MusaPalette.TextPrimary
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        color = MusaPalette.TextPrimary
    ),
    bodyLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        color = MusaPalette.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        color = MusaPalette.TextPrimary
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Normal,
        color = MusaPalette.TextSecondary
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
        color = MusaPalette.TextPrimary
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        color = MusaPalette.TextSecondary
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Normal,
        color = MusaPalette.TextMuted
    )
)

