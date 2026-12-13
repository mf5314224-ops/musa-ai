package com.musa.ai

import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.platform.testTag
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

/**
 * Navigation patterns batch 1 (Mahmoud's 200 examples, 2026-12-10).
 * Original reimplementation of the ideas; no external code copied.
 *  - #21/#22/#25/#26 floating pill bottom nav + agent status + stop + queue badge
 *  - #83 animated send -> stop icon
 *  - #143 hold-for-shortcuts on a message (copy)
 * Shrink-on-scroll (#1/#161) lives in ChatTopBar(shrunk=...);
 * bottom search (#101) lives at the bottom of ChatDrawer.
 */

enum class PillDestination { CHAT, AGENTS, LIVE, SETTINGS }

@Composable
fun FloatingPillNav(
    selected: PillDestination,
    isGenerating: Boolean,
    queuedCount: Int,
    onSelect: (PillDestination) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shadowElevation = 6.dp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).animateContentSize()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PillItem(Icons.Filled.ChatBubble, "الدردشة", selected == PillDestination.CHAT) { onSelect(PillDestination.CHAT) }
                PillItem(Icons.Filled.SmartToy, "الوكلاء", selected == PillDestination.AGENTS) { onSelect(PillDestination.AGENTS) }
                PillItem(Icons.Filled.LiveTv, "النافذة الحية", selected == PillDestination.LIVE) { onSelect(PillDestination.LIVE) }
                PillItem(Icons.Filled.Settings, "الإعدادات", selected == PillDestination.SETTINGS) { onSelect(PillDestination.SETTINGS) }
                if (queuedCount > 0) {
                    BadgedBox(badge = { Badge { Text(queuedCount.toString()) } }) {
                        Text("في الانتظار", style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 4.dp))
                    }
                }
                if (isGenerating) {
                    Text("ينفّذ…", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                    FilledIconButton(onClick = onStop, modifier = Modifier.size(48.dp).testTag(com.musa.ai.ui.components.MusaTestTags.PILL_STOP)) {
                        Icon(Icons.Filled.Stop, contentDescription = "إيقاف فوري")
                    }
                }
            }
        }
    }
}

@Composable
private fun PillItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.animateContentSize()
    ) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = label,
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                       else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** #83 — send arrow morphs to stop square while generating. */
@Composable
fun AnimatedSendStopButton(
    isGenerating: Boolean,
    canSend: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilledIconButton(
        onClick = { if (isGenerating) onStop() else onSend() },
        enabled = isGenerating || canSend,
        modifier = modifier.size(48.dp).testTag(com.musa.ai.ui.components.MusaTestTags.COMPOSER_SEND_STOP)
    ) {
        AnimatedContent(
            targetState = isGenerating,
            transitionSpec = {
                (fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.6f)) togetherWith
                    (fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.6f))
            },
            label = "sendStop"
        ) { generating ->
            Icon(
                if (generating) Icons.Filled.Stop else Icons.Filled.ArrowUpward,
                contentDescription = if (generating) "إيقاف" else "إرسال"
            )
        }
    }
}

/** #143 — long-press a message for shortcuts (copy now; menu is extensible). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HoldShortcutBox(
    text: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    Box(
        modifier = modifier.combinedClickable(
            onClick = { if (text.isNotBlank()) expanded = true },
            onLongClick = { if (text.isNotBlank()) expanded = true }
        )
    ) {
        content()
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("نسخ الرسالة") },
                leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                onClick = {
                    clipboard.setText(AnnotatedString(text))
                    expanded = false
                }
            )
        }
    }
}
