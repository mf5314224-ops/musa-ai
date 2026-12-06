package com.musa.ai.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val MusaLightColors = lightColorScheme(
    background = MusaColors.BackgroundLight,
    surface = MusaColors.SurfaceLight,
    surfaceVariant = MusaColors.SurfaceVariantLight,
    primary = MusaColors.MusaBlue,
    onPrimary = MusaColors.UserBubbleText,
    secondary = MusaColors.MusaBlue,
    onSurface = MusaColors.TextPrimaryLight,
    onSurfaceVariant = MusaColors.TextSecondaryLight,
    error = MusaColors.Error
)

private val MusaDarkColors = darkColorScheme(
    background = MusaColors.BackgroundDark,
    surface = MusaColors.SurfaceDark,
    surfaceVariant = MusaColors.SurfaceVariantDark,
    primary = MusaColors.MusaBlue,
    onPrimary = MusaColors.UserBubbleText,
    secondary = MusaColors.MusaBlue,
    onSurface = MusaColors.TextPrimaryDark,
    onSurfaceVariant = MusaColors.TextSecondaryDark,
    error = MusaColors.Error
)

/**
 * Musa Conversational UI theme (Material3 wrapper).
 *
 * NOTE: [darkTheme] defaults to false on purpose. The dark palette is fully
 * defined in Color.kt, but the older screens (Settings / Memory / Dashboard /
 * Voice / Download) hardcode light surfaces, so following the system dark
 * mode app-wide would render them inconsistently. The new chat screen reads
 * only this theme and is dark-ready; flip the default once the old screens
 * are migrated to the theme.
 */
@Composable
fun MusaTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) MusaDarkColors else MusaLightColors,
        typography = MusaTypography,
        content = content
    )
}

/** Convenience: current dark state if a caller ever wants system-following. */
@Composable
fun isMusaDarkTheme(): Boolean = isSystemInDarkTheme()
