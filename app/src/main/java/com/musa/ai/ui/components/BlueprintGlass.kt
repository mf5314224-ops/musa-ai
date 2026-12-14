package com.musa.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.MusaColors

/** True only on the CI emulator / explicit safe-mode extra
 *  (EmulatorSafeMode). Flat solid surfaces, no grid/glow/gradients:
 *  same layout, texts and testTags, cheaper first frame on TCG. */
val LocalEmulatorSafeMode = staticCompositionLocalOf { false }

/** Mahmoud blueprint EXACT (2026-12-13, a6da871): navy #050B11 + grid,
 * compact glass cards 14dp #0A141F thin cyan border, gradient buttons. */
@Composable
fun Modifier.blueprintGrid(): Modifier {
    if (LocalEmulatorSafeMode.current) return this.background(MusaColors.Obsidian)
    return this
    .background(Brush.verticalGradient(listOf(Color(0xFF071826), MusaColors.Obsidian, Color(0xFF04121E))))
    .drawBehind {
        val step = 28.dp.toPx()
        val line = Color(0xFF12303F).copy(alpha = 0.55f)
        var x = step
        while (x < size.width) { drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
        var y = step
        while (y < size.height) { drawLine(line, Offset(0f, y), Offset(size.width, y), 1f); y += step }
    }
}

@Composable
fun BlueprintGlassCard(modifier: Modifier = Modifier, testTag: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val safe = LocalEmulatorSafeMode.current
    CompositionLocalProvider(LocalContentColor provides MusaColors.TextPrimaryDark) {
        Column(
            modifier.heightIn(min = 48.dp)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .clip(shape)
                .then(
                    if (safe) Modifier.background(Color(0xFF0A1826))
                        .border(1.dp, MusaColors.AccentIndigo.copy(alpha=0.65f), shape)
                    else Modifier
                        .background(Brush.verticalGradient(listOf(Color(0xE6142A3D), Color(0xE60A1826), Color(0xE605101C))))
                        .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha=0.45f), MusaColors.AccentIndigo.copy(alpha=0.65f), Color(0xFF7C3AED).copy(alpha=0.45f), Color(0xFF10B981).copy(alpha=0.5f))), shape)
                )
                .padding(12.dp),
            content = content
        )
    }
}

@Composable
fun BlueprintGradientButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String? = null,
    content: @Composable RowScope.() -> Unit
) {
    val shape = RoundedCornerShape(999.dp)
    CompositionLocalProvider(LocalContentColor provides Color(0xFF04222B)) {
        Row(
            modifier.heightIn(min = 48.dp)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .clip(shape)
                .background(
                    if (enabled) Brush.horizontalGradient(listOf(MusaColors.AccentIndigo, MusaColors.AccentSky))
                    else Brush.horizontalGradient(listOf(Color(0xFF1E293B), Color(0xFF1E293B)))
                )
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

@Composable
fun BlueprintGlowOrb(modifier: Modifier = Modifier) {
    if (LocalEmulatorSafeMode.current) {
        Box(modifier.size(84.dp).clip(CircleShape)
            .background(MusaColors.AccentIndigo.copy(alpha = 0.35f))
            .border(1.dp, MusaColors.AccentIndigo.copy(alpha = 0.7f), CircleShape))
        return
    }
    Box(
        modifier.size(84.dp).clip(CircleShape)
            .background(
                Brush.radialGradient(
                    listOf(
                        Color.White.copy(alpha = 0.9f),
                        MusaColors.AccentIndigo.copy(alpha = 0.55f),
                        Color(0xFF2563EB).copy(alpha = 0.35f),
                        Color.Transparent
                    )
                )
            )
            .border(1.dp, MusaColors.AccentIndigo.copy(alpha = 0.7f), CircleShape)
    )
}

/** Liquid Glass surface (blueprint b06ffa + Gemini): faux-glass, specular rim,
 * iridescent edge, no Modifier.blur on text, no shadow on transparent. */
@Composable
fun LiquidGlassSurface(modifier: Modifier = Modifier, testTag: String? = null, content: @Composable ColumnScope.() -> Unit) =
    BlueprintGlassCard(modifier, testTag, content)
