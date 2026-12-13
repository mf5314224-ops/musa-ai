package com.musa.ai.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.MusaColors

/**
 * Musa Conversational UI — shared icon buttons.
 *
 * RTL note (ChatGPT design review, 2026-12-06): Compose mirrors layout
 * direction automatically. Icons are NOT mirrored by hand: mic and send
 * never flip; only a back arrow is direction-sensitive, and for that the
 * auto-mirrored variant (Icons.AutoMirrored) must be used where it appears.
 */
@Composable
fun MusaIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String? = null,
    tint: Color = LocalContentColor.current
) {
    var lastClickMs by remember { mutableLongStateOf(0L) }
    IconButton(
        onClick = { val now = System.currentTimeMillis(); if (now - lastClickMs >= 350L) { lastClickMs = now; onClick() } },
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        enabled = enabled
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint)
    }
}

/** Round filled button (send arrow, mic active state). Blue is a *fill* here,
 * never small blue text on white. */
@Composable
fun MusaFilledIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String? = null,
    containerColor: Color = MusaColors.MusaBlue,
    contentColor: Color = Color.White
) {
    var lastClickMs by remember { mutableLongStateOf(0L) }
    FilledIconButton(
        onClick = { val now = System.currentTimeMillis(); if (now - lastClickMs >= 350L) { lastClickMs = now; onClick() } },
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        enabled = enabled,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
    ) {
        Icon(icon, contentDescription = contentDescription)
    }
}
