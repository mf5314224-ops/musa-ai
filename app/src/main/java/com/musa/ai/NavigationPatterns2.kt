package com.musa.ai

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Navigation patterns batches 2-3 (Mahmoud's 200 examples, 2026-12-10).
 * Original reimplementation of the ideas; no external code copied.
 *  - #41-#60 grows into a menu: [GrowMenu]
 *  - #61-#80 swipe between tabs: [SwipeTabs]
 *  - #121-#140 push-over drawer: [PushDrawerLayout]
 *  - #161-#180 collapsing title: [CollapsingTitle]
 *  - #181-#200 swipe back anywhere: [swipeBackAnywhere]
 * Animations stay ON (Mahmoud's standing rule).
 */

data class GrowMenuItem(
    val label: String,
    val hint: String = "",
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

/**
 * #41/#42/#44/#46 — a compact control that grows (animated size) into its
 * menu in place, instead of jumping to a separate sheet. Tapping an item
 * runs it and collapses the menu; tapping the header collapses it.
 */
@Composable
fun GrowMenu(
    title: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    items: List<GrowMenuItem>,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.animateContentSize(tween(220))
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = if (expanded) "$title ▾" else "$title ▸",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable { onExpandedChange(!expanded) }
                    .padding(vertical = 4.dp)
            )
            if (expanded) {
                items.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = item.enabled) {
                                item.onClick()
                                onExpandedChange(false)
                            }
                            .alpha(if (item.enabled) 1f else 0.4f)
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(item.label, style = MaterialTheme.typography.bodyLarge)
                        if (item.hint.isNotBlank()) {
                            Text(
                                item.hint,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * #61/#63/#66/#72 — swipe horizontally anywhere on the page area to move
 * between tabs (also tappable tab chips). Direction follows layout
 * direction so RTL swipes feel natural. Vertical scrolling inside a page
 * is untouched: only horizontal drags past the threshold switch tabs.
 */
@Composable
fun SwipeTabs(
    tabs: List<String>,
    modifier: Modifier = Modifier,
    initialIndex: Int = 0,
    page: @Composable (Int) -> Unit
) {
    var index by remember { mutableIntStateOf(initialIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0))) }
    var dragTotal by remember { mutableFloatStateOf(0f) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val thresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            tabs.forEachIndexed { i, label ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (i == index) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clickable { index = i }.animateContentSize()
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(tabs.size, rtl) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragTotal = 0f },
                        onHorizontalDrag = { _, amount -> dragTotal += amount },
                        onDragEnd = {
                            // In RTL, dragging right reveals the next tab.
                            val forward = if (rtl) dragTotal > thresholdPx else dragTotal < -thresholdPx
                            val backward = if (rtl) dragTotal < -thresholdPx else dragTotal > thresholdPx
                            if (forward && index < tabs.lastIndex) index++
                            else if (backward && index > 0) index--
                            dragTotal = 0f
                        }
                    )
                }
        ) {
            AnimatedContent(
                targetState = index,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    val sign = if (rtl) -dir else dir
                    (slideInHorizontally(tween(220)) { w -> sign * w / 3 } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(220)) { w -> -sign * w / 3 } + fadeOut(tween(220)))
                },
                label = "swipeTabs"
            ) { pageIndex -> page(pageIndex) }
        }
    }
}

/**
 * #121/#122/#130 — push-over drawer: opening the drawer pushes the main
 * content sideways (it stays partly visible) instead of covering it with
 * a modal scrim. Tapping the pushed content closes the drawer.
 */
@Composable
fun PushDrawerLayout(
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    drawer: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    drawerWidthDp: Int = 300,
    content: @Composable () -> Unit
) {
    val fraction by animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = tween(260),
        label = "pushDrawer"
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val drawerWidthPx = with(LocalDensity.current) { drawerWidthDp.dp.toPx() }
    Box(modifier = modifier.fillMaxSize()) {
        // Drawer sits at the start edge, revealed as content is pushed.
        // Not composed at all when fully closed (no hidden tap targets).
        if (fraction > 0.01f) Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .width(drawerWidthDp.dp)
                .fillMaxHeight()
                .alpha(fraction.coerceIn(0f, 1f))
        ) { drawer() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset {
                    val push = (fraction * drawerWidthPx).roundToInt()
                    IntOffset(x = if (rtl) -push else push, y = 0)
                }
                .background(MaterialTheme.colorScheme.background)
        ) {
            content()
            if (open) {
                // Tap the pushed-aside content to close (#121 behaviour).
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { onOpenChange(false) }
                )
            }
        }
    }
}

/**
 * #161-#180 — a large title that collapses to one compact line as
 * [collapseFraction] goes 0 -> 1 (driven by scroll in the caller).
 * Subtitle fades out; the title itself shrinks smoothly.
 */
@Composable
fun CollapsingTitle(
    title: String,
    subtitle: String = "",
    collapseFraction: Float,
    modifier: Modifier = Modifier
) {
    val f = collapseFraction.coerceIn(0f, 1f)
    Column(modifier = modifier.animateContentSize(tween(200))) {
        Text(
            text = title,
            fontSize = (24f - 6f * f).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (subtitle.isNotBlank() && f < 0.9f) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier
                    .alpha(1f - f)
                    .graphicsLayer { scaleY = 1f - 0.5f * f }
            )
        }
    }
}

/**
 * #181-#200 — swipe back from anywhere on the screen (not only the edge):
 * a clear horizontal drag in the "back" direction for the current layout
 * direction triggers [onBack] once. Small/vertical movements are ignored,
 * so normal scrolling and tapping keep working.
 */
@Composable
fun Modifier.swipeBackAnywhere(
    enabled: Boolean = true,
    onBack: () -> Unit
): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val thresholdPx = with(LocalDensity.current) { 96.dp.toPx() }
    val currentOnBack by rememberUpdatedState(onBack)
    if (!enabled) return this
    return this.pointerInput(rtl, thresholdPx) {
        var total = 0f
        var fired = false
        detectHorizontalDragGestures(
            onDragStart = { total = 0f; fired = false },
            onHorizontalDrag = { _, amount ->
                total += amount
                // RTL: back is towards the right; LTR: towards the left edge
                // direction of travel is reversed, so accept either clear
                // horizontal sweep past the threshold in back direction.
                val backDrag = if (rtl) total else -total
                if (!fired && backDrag > thresholdPx) {
                    fired = true
                    currentOnBack()
                }
            },
            onDragEnd = { total = 0f }
        )
    }
}
