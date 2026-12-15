package com.musa.ai.ui.pip

// Gemini Batch4b block 6. Adapted: LiquidGlassSurface(tier/shape/
// isHighlighted), LiquidGlassTier, LocalAccentColor and MusaColors.
// CanvasDeep/TextPrimary do not exist in repo -> MaterialTheme colors
// + plain Box. Orb/progress/testTags unchanged. Complements (does not
// replace) Batch4a MusaPipCompactOverlay honest still-card.

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musa.ai.runtime.PipUiState
import com.musa.ai.ui.components.MusaOrbCompanion
import com.musa.ai.ui.components.MusaOrbState

@Composable
fun MusaPipSurface(
    pipState: PipUiState,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.primary
    val orbState = when {
        pipState.isPaused -> MusaOrbState.IDLE
        pipState.activeStatusAr.contains("إيقاف") -> MusaOrbState.ERROR
        pipState.totalSteps > 0 -> MusaOrbState.EXECUTING
        else -> MusaOrbState.THINKING
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(6.dp)
            .testTag("musa-pip-surface")
            .semantics(mergeDescendants = true) {
                contentDescription = "نافذة موسى AI المصغّرة: ${pipState.activeStatusAr}"
            }
    ) {
        Box(Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MusaOrbCompanion(state = orbState, size = 26.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "موسى AI",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = pipState.activeStatusAr,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("musa-pip-status-text")
                        )
                    }
                    if (pipState.totalSteps > 0) {
                        Text(
                            text = "${pipState.completedSteps}/${pipState.totalSteps}",
                            style = MaterialTheme.typography.labelSmall,
                            color = accent,
                            modifier = Modifier.testTag("musa-pip-step-badge")
                        )
                    }
                }

                if (pipState.totalSteps > 0) {
                    val progress = (pipState.completedSteps.toFloat() / pipState.totalSteps.toFloat())
                        .coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { progress },
                        color = accent,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .testTag("musa-pip-progress")
                    )
                }
            }
        }
    }
}