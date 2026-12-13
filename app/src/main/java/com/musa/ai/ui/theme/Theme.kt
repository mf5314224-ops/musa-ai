package com.musa.ai.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

private val MusaLightColors = darkColorScheme( // blueprint dark-only, light pref renders same
    background = MusaColors.BackgroundLight,
    surface = MusaColors.SurfaceLight,
    surfaceVariant = MusaColors.SurfaceVariantLight,
    primary = MusaColors.MusaBlue,
    onPrimary = Color(0xFF04222B),
    secondary = MusaColors.MusaBlue,
    onSurface = MusaColors.TextPrimaryLight,
    onSurfaceVariant = MusaColors.TextSecondaryLight,
    error = MusaColors.Error
)

/** OLED Dark & Glassmorphism identity (2026-12-07): Obsidian background,
 * glass card surfaces, electric indigo→sky accent, emerald / amber /
 * coral-red state colors. */
private val MusaDarkColors = darkColorScheme(
    background = MusaColors.Obsidian,
    surface = MusaColors.CardSurface,
    surfaceVariant = MusaColors.CardSurfaceVariant,
    primary = MusaColors.AccentIndigo,
    onPrimary = Color(0xFF04222B),
    secondary = MusaColors.AccentSky,
    tertiary = MusaColors.AccentSky,
    onSurface = MusaColors.TextPrimaryDark,
    onSurfaceVariant = MusaColors.TextSecondaryDark,
    error = MusaColors.EmergencyRed,
    onError = Color.White,
    outline = MusaColors.GlassBorder,
    outlineVariant = MusaColors.GlassBorder
)

/**
 * Musa Conversational UI theme (Material3 wrapper).
 *
 * Fix 4 (2026-12-06): dark mode is now wired — [darkTheme] comes from
 * the user's preference (Settings → المظهر: system / light / dark),
 * resolved in MainActivity. The older screens were migrated from their
 * hardcoded light colors (MusaCard / MusaPrimary / Color.Gray) to theme
 * colors, so they render correctly in both modes. The old ChatScreen.kt
 * (revert reference, NOT modified) still hardcodes light colors: if it
 * is ever restored while dark mode is on, it will render light bubbles
 * on a dark background (readable, but inconsistent).
 *
 * 2026-12-07 (Agentic Design System): the theme is dark-first
 * ([darkTheme] defaults to true) and always applies full RTL
 * ([LocalLayoutDirection] = Rtl) so every screen, icon and navigation
 * reads right-to-left with the Cairo font.
 */
@Composable
fun MusaTheme(
    darkTheme: Boolean = true,
    seed: Color? = null,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = (if (darkTheme) MusaDarkColors else MusaLightColors).let { if (seed == null) it else it.copy(primary = seed, secondary = seed) },
            typography = MusaTypography,
            shapes = Shapes(extraSmall=RoundedCornerShape(8.dp), small=RoundedCornerShape(12.dp), medium=RoundedCornerShape(14.dp), large=RoundedCornerShape(16.dp), extraLarge=RoundedCornerShape(20.dp)),
            content = content
        )
    }
}

/** Convenience: current dark state if a caller ever wants system-following. */
@Composable
fun isMusaDarkTheme(): Boolean = isSystemInDarkTheme()
