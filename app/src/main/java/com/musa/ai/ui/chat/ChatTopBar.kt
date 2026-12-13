package com.musa.ai.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.musa.ai.CollapsingTitle
import com.musa.ai.ui.components.MusaIconButton
import com.musa.ai.ui.components.MusaTestTags
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.testTag

/**
 * Musa Conversational UI — top bar (Phase 1 skeleton).
 *
 * Only three things live here: the drawer button, the title + current-model
 * indicator, and new chat. Everything else (Memory / Proof / Settings /
 * Voice) moved to the drawer or the composer — the old bar's five actions
 * are what made the screen feel like a control panel.
 *
 * The model indicator is a small tappable label (not a big control). Small
 * text uses onSurfaceVariant (grey), never the Musa blue, per the contrast
 * caution in the ChatGPT design review.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatTopBar(
    modelLabel: String,
    onOpenDrawer: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onNewChat: () -> Unit,
    // Nav batch1 #1/#161: shrink model bar + title while scrolling history.
    shrunk: Boolean = false
) {
    TopAppBar(
        title = {
            // Nav batch2 #161: large title collapses to one line on scroll.
            val collapse by animateFloatAsState(
                targetValue = if (shrunk) 1f else 0f, label = "collapseTitle"
            )
            Column(modifier = Modifier.animateContentSize()) {
                CollapsingTitle(title = "موسى", collapseFraction = collapse)
                TextButton(
                    onClick = onOpenModelPicker,
                    modifier = Modifier.heightIn(min = 48.dp).testTag(MusaTestTags.MODEL_PICKER),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = modelLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = "تغيير النموذج",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(if (shrunk) 12.dp else 16.dp)
                        )
                    }
                }
            }
        },
        navigationIcon = {
            MusaIconButton(
                icon = Icons.Filled.Menu,
                contentDescription = "القائمة",
                testTag = MusaTestTags.CHAT_MENU,
                onClick = onOpenDrawer
            )
        },
        actions = {
            MusaIconButton(
                icon = Icons.Filled.Add,
                contentDescription = "محادثة جديدة",
                testTag = MusaTestTags.CHAT_NEW,
                onClick = onNewChat
            )
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    )
}
