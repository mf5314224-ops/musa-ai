package com.musa.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.MusaColors

/** Mahmoud blueprint 2026-12-13: dark glassmorphic cards + cyan/teal glow orb, for all 8 screens. */
@Composable
fun BlueprintGlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        modifier.shadow(18.dp, shape, ambientColor = MusaColors.AccentIndigo, spotColor = MusaColors.AccentSky)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xCC12263D), Color(0x9908121F))))
            .border(1.dp, Brush.horizontalGradient(listOf(MusaColors.GlassBorder, MusaColors.AccentSky.copy(alpha = 0.18f))), shape)
            .padding(16.dp),
        content = content
    )
}

@Composable
fun BlueprintGlowOrb(modifier: Modifier = Modifier) {
    Box(
        modifier.size(120.dp).shadow(40.dp, CircleShape, ambientColor = MusaColors.AccentIndigo, spotColor = MusaColors.AccentSky)
            .clip(CircleShape)
            .background(Brush.radialGradient(listOf(Color.White, MusaColors.AccentSky, MusaColors.AccentIndigo, Color(0xFF6D28D9), Color.Transparent)))
    )
}
