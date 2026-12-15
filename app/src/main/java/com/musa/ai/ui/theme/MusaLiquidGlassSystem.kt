package com.musa.ai.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class LiquidGlassPalette(
    val canvasDeepArgb: Long = 0xFF050A14L,
    val panelBaseArgb: Long = 0xFF101929L,
    val elevatedPanelArgb: Long = 0xFF162238L,
    val textPrimaryArgb: Long = 0xFFF1F5F9L,
    val textSecondaryArgb: Long = 0xFF9BB0C9L,
    val successArgb: Long = 0xFF10B981L,
    val warningArgb: Long = 0xFFF59E0BL,
    val dangerArgb: Long = 0xFFFB7185L
)

object MusaLiquidDesignTokens {
    val Palette = LiquidGlassPalette()

    val PanelRadius: Dp = 22.dp
    val DockRadius: Dp = 26.dp
    val PillRadius: Dp = 14.dp
    val MinTouchTarget: Dp = 48.dp
    val BottomDockClearance: Dp = 96.dp
}

enum class GlassElevationLevel {
    BASE_CARD,
    FLOATING_HUD,
    MODAL_SHEET
}

/**
 * سطح Liquid Glass متكامل بحدود ضوئية عاكسة (Specular Rim):
 * - يعمل بثبات عالٍ على API 26+ وMagicOS والمحاكي الآمن دون استنزاف GPU.
 * - يحافظ على خلفية داكنة مضمونة التباين (WCAG AA >= 4.5:1) مع النصوص العربية.
 */
@Composable
fun MusaLiquidGlassPanel(
    modifier: Modifier = Modifier,
    level: GlassElevationLevel = GlassElevationLevel.BASE_CARD,
    shape: Shape = RoundedCornerShape(MusaLiquidDesignTokens.PanelRadius),
    accentOverride: Color? = null,
    isHighlighted: Boolean = false,
    isDanger: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val accent = accentOverride ?: LocalAccentColor.current
    val reducedMotion = LocalReducedMotion.current

    val topTint = when {
        isDanger -> Color(0xFF28121B)
        level == GlassElevationLevel.MODAL_SHEET -> Color(0xFF1A2842)
        level == GlassElevationLevel.FLOATING_HUD -> Color(0xFF142136)
        else -> Color(0xFF121C2E)
    }
    val bottomTint = when {
        isDanger -> Color(0xFF180C12)
        level == GlassElevationLevel.MODAL_SHEET -> Color(0xFF0E1728)
        else -> Color(0xFF0B1322)
    }

    val backgroundBrush = if (reducedMotion) {
        Brush.verticalGradient(listOf(topTint, topTint))
    } else {
        Brush.verticalGradient(listOf(topTint, bottomTint))
    }

    val borderBrush = when {
        isDanger -> Brush.linearGradient(
            listOf(Color(0xCCFB7185), Color(0x44FB7185))
        )
        isHighlighted -> Brush.linearGradient(
            listOf(accent.copy(alpha = 0.85f), Color.White.copy(alpha = 0.22f), accent.copy(alpha = 0.35f))
        )
        else -> Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.08f))
        )
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundBrush)
            .border(BorderStroke(1.dp, borderBrush), shape),
        content = content
    )
}

@Composable
fun MusaSpecularDivider(
    modifier: Modifier = Modifier,
    accentColor: Color = LocalAccentColor.current
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(
                        Color.Transparent,
                        accentColor.copy(alpha = 0.45f),
                        Color.White.copy(alpha = 0.20f),
                        Color.Transparent
                    )
                )
            )
    )
}
/**
 * Batch5 adaptation: LocalAccentColor / LocalReducedMotion /
 * MusaLiquidGlassTheme do not exist in the repo (Batch2/4b noted the
 * same). Defined here once so HUD/dock/dashboard/sheet and their
 * tests share them. Default accent = blueprint cyan; reduced motion
 * defaults false (animations stay ON per Mahmoud's rule) and is only
 * provided true explicitly (tests / future accessibility setting).
 */
val LocalAccentColor = compositionLocalOf { Color(0xFF00DEFF) }
val LocalReducedMotion = compositionLocalOf { false }

/** Liquid Glass theme = existing MusaTheme + accent/reduced-motion locals. */
@Composable
fun MusaLiquidGlassTheme(
    accent: Color = Color(0xFF00DEFF),
    reducedMotion: Boolean = false,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalAccentColor provides accent,
        LocalReducedMotion provides reducedMotion
    ) {
        MusaTheme(darkTheme = true, seed = accent, content = content)
    }
}
