package com.musa.ai

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Musa AI design system — 18 components, original code.
 *
 * Safety trio (deliberate friction for dangerous actions):
 *  1. HoldToFillButton   — press-and-hold, fill bar completes the action
 *  2. SlideToConfirm     — drag the thumb across to confirm
 *  3. SaysWhyGray        — disabled-looking block that always says WHY
 *
 * Feedback / motion:
 *  4. SpinnerCheck       — spinner morphs into a check when done
 *  5. InstantCopyButton  — copy with instant check feedback
 *  6. Modifier.shake     — error shake
 *  7. BouncyButton       — springy press scale
 *  8. LiquidGlassCard    — translucent gradient glass surface
 *
 * Everyday building blocks:
 *  9. PulseDot  10. CountBadge  11. MusaSectionHeader  12. MusaChip
 * 13. ProgressRingLabel  14. MusaEmptyState  15. MusaConfirmDialog
 * 16. SegmentedControl  17. SkeletonLine  18. StatusBanner
 *
 * Rules: RTL-aware, haptic on completion, semantics labels in Arabic,
 * never colour-only meaning (icon/text always present).
 */

// ------------------------------------------------------------------ 1
/** Press and hold until the fill completes; releasing early cancels. */
@Composable
fun HoldToFillButton(
    text: String,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    holdMillis: Int = 1200,
    containerColor: Color = MaterialTheme.colorScheme.error,
    contentColor: Color = MaterialTheme.colorScheme.onError,
) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var fired by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(containerColor.copy(alpha = 0.25f))
            .semantics {
                role = Role.Button
                contentDescription = "$text — اضغط مطولاً للتأكيد"
                onClick(label = text) { onConfirmed(); true }
            }
            .pointerInput(holdMillis) {
                detectTapGestures(onPress = {
                    fired = false
                    val job = scope.launch {
                        progress.animateTo(1f, tween(holdMillis))
                        if (progress.value >= 1f && !fired) {
                            fired = true
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onConfirmed()
                        }
                    }
                    tryAwaitRelease()
                    job.cancel()
                    scope.launch { progress.animateTo(0f, tween(200)) }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(progress.value)
                .align(Alignment.CenterStart)
                .background(containerColor)
        )
        Text(text, color = contentColor, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}

// ------------------------------------------------------------------ 2
/** Drag the thumb to the far end to confirm. RTL-aware. */
@Composable
fun SlideToConfirm(
    text: String,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    trackColor: Color = MaterialTheme.colorScheme.primaryContainer,
    thumbColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    var trackWidthPx by remember { mutableFloatStateOf(0f) }
    var dragPx by remember { mutableFloatStateOf(0f) }
    var done by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val thumbPx = with(density) { 48.dp.toPx() }
    val maxDrag = (trackWidthPx - thumbPx).coerceAtLeast(0f)
    val shownDrag by animateFloatAsState(
        targetValue = if (done) maxDrag else dragPx,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "slideThumb",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(trackColor)
            .onSizeChanged { trackWidthPx = it.width.toFloat() }
            .semantics {
                role = Role.Button
                contentDescription = "$text — اسحب للتأكيد"
                onClick(label = text) { if (!done) { done = true; onConfirmed() }; true }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (done) "تم ✓" else text,
            color = contentColor, fontWeight = FontWeight.Bold, fontSize = 14.sp,
            modifier = Modifier.alpha(1f - 0.6f * (if (maxDrag > 0) shownDrag / maxDrag else 0f)),
        )
        Box(
            Modifier
                .align(if (rtl) Alignment.CenterEnd else Alignment.CenterStart)
                .offset { IntOffset((if (rtl) -shownDrag else shownDrag).roundToInt(), 0) }
                .size(48.dp)
                .clip(CircleShape)
                .background(thumbColor)
                .pointerInput(maxDrag, rtl) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (!done && maxDrag > 0 && dragPx >= maxDrag * 0.85f) {
                                done = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onConfirmed()
                            } else if (!done) {
                                dragPx = 0f
                            }
                        },
                        onDragCancel = { if (!done) dragPx = 0f },
                    ) { change, amount ->
                        change.consume()
                        if (!done) {
                            val delta = if (rtl) -amount else amount
                            dragPx = (dragPx + delta).coerceIn(0f, maxDrag)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (done) Icons.Filled.Check
                else if (rtl) Icons.Filled.KeyboardArrowLeft
                else Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

// ------------------------------------------------------------------ 3
/** Grayed-out block that always explains why it is unavailable. */
@Composable
fun SaysWhyGray(
    title: String,
    reason: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(12.dp)
            .semantics { contentDescription = "$title. غير متاح: $reason" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Info, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                title, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                reason, fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ------------------------------------------------------------------ 4
/** Spinner while working, morphs to a check when done. */
@Composable
fun SpinnerCheck(done: Boolean, modifier: Modifier = Modifier, size: Int = 24) {
    AnimatedContent(
        targetState = done,
        transitionSpec = { (fadeIn() + scaleIn()) togetherWith fadeOut() },
        label = "spinnerCheck",
        modifier = modifier,
    ) { isDone ->
        if (isDone) {
            Icon(
                Icons.Filled.Check, contentDescription = "تم",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(size.dp),
            )
        } else {
            CircularProgressIndicator(Modifier.size(size.dp), strokeWidth = 2.5.dp)
        }
    }
}

// ------------------------------------------------------------------ 5
/** Copies text and instantly shows a check for ~1.5 s. */
@Composable
fun InstantCopyButton(textToCopy: String, modifier: Modifier = Modifier, label: String = "نسخ") {
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) { delay(1500); copied = false }
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable {
                clipboard.setText(AnnotatedString(textToCopy))
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                copied = true
            }
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .semantics { role = Role.Button; contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            targetState = copied,
            transitionSpec = { (fadeIn() + scaleIn()) togetherWith fadeOut() },
            label = "copyIcon",
        ) { isCopied ->
            Icon(
                if (isCopied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(if (copied) "اتنسخ ✓" else label, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
    }
}

// ------------------------------------------------------------------ 6
/** Horizontal error shake; bump [trigger] to replay. */
@Composable
fun Modifier.shake(trigger: Int): Modifier {
    val offset = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        if (trigger > 0) {
            offset.animateTo(0f, keyframes {
                durationMillis = 400
                0f at 0; -14f at 60; 12f at 130; -8f at 200; 6f at 270; 0f at 400
            })
        }
    }
    return this.graphicsLayer { translationX = offset.value }
}

// ------------------------------------------------------------------ 7
/** Button with a springy press-down scale. */
@Composable
fun BouncyButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.primary,
    contentColor: Color = MaterialTheme.colorScheme.onPrimary,
) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "bouncy",
    )
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(16.dp))
            .background(containerColor)
            .semantics { role = Role.Button; contentDescription = text }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    pressed = true
                    val released = tryAwaitRelease()
                    pressed = false
                    if (released) onClick()
                })
            }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = contentColor, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

// ------------------------------------------------------------------ 8
/**
 * Liquid-glass surface: translucent gradient + bright rim.
 * (No platform backdrop-blur dependency; reads as glass over any bg.)
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                    )
                )
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.55f),
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                    )
                ),
                shape,
            )
            .padding(14.dp),
    ) { content() }
}

// ------------------------------------------------------------------ 9
/** Pulsing status dot (alive = pulsing, dead = still gray). */
@Composable
fun PulseDot(alive: Boolean, modifier: Modifier = Modifier) {
    val scale = remember { Animatable(1f) }
    LaunchedEffect(alive) {
        if (alive) {
            while (true) {
                scale.animateTo(1.35f, tween(700))
                scale.animateTo(1f, tween(700))
            }
        } else scale.snapTo(1f)
    }
    Box(
        modifier
            .size(10.dp)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(CircleShape)
            .background(
                if (alive) Color(0xFF2E9E4F)
                else MaterialTheme.colorScheme.outline
            )
            .semantics { contentDescription = if (alive) "متصل" else "غير متصل" }
    )
}

// ----------------------------------------------------------------- 10
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    Box(
        modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.error)
            .padding(horizontal = 7.dp, vertical = 2.dp)
            .semantics { contentDescription = "$count عنصر منتظر" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            color = MaterialTheme.colorScheme.onError,
            fontSize = 11.sp, fontWeight = FontWeight.Bold,
        )
    }
}

// ----------------------------------------------------------------- 11
@Composable
fun MusaSectionHeader(title: String, modifier: Modifier = Modifier, trailing: String? = null) {
    Row(
        modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        if (trailing != null) {
            Text(trailing, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ----------------------------------------------------------------- 12
@Composable
fun MusaChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(if (selected) 1.05f else 1f, label = "chip")
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .semantics { role = Role.Button; contentDescription = label },
    ) {
        Text(
            label, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ----------------------------------------------------------------- 13
@Composable
fun ProgressRingLabel(progress: Float, label: String, modifier: Modifier = Modifier) {
    Box(modifier.size(56.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.size(56.dp),
            strokeWidth = 5.dp,
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${(progress * 100).roundToInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(label, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ----------------------------------------------------------------- 14
@Composable
fun MusaEmptyState(title: String, hint: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(hint, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ----------------------------------------------------------------- 15
/** Confirm dialog whose confirm action uses HoldToFill (safety trio). */
@Composable
fun MusaConfirmDialog(
    title: String,
    body: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(body, fontSize = 14.sp)
                Spacer(Modifier.height(14.dp))
                HoldToFillButton(text = confirmText, onConfirmed = onConfirm)
            }
        },
        confirmButton = {},
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text("إلغاء") }
        },
    )
}

// ----------------------------------------------------------------- 16
@Composable
fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        options.forEachIndexed { index, option ->
            val selected = index == selectedIndex
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.surface else Color.Transparent
                    )
                    .clickable { onSelect(index) }
                    .padding(vertical = 8.dp)
                    .semantics { role = Role.Button; contentDescription = option },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    option, fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}

// ----------------------------------------------------------------- 17
@Composable
fun SkeletonLine(modifier: Modifier = Modifier, widthFraction: Float = 1f) {
    val alpha = remember { Animatable(0.35f) }
    LaunchedEffect(Unit) {
        while (true) {
            alpha.animateTo(0.7f, tween(650))
            alpha.animateTo(0.35f, tween(650))
        }
    }
    Box(
        modifier
            .fillMaxWidth(widthFraction)
            .height(14.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha.value))
    )
}

// ----------------------------------------------------------------- 18
enum class BannerKind { INFO, SUCCESS, WARNING, ERROR }

@Composable
fun StatusBanner(text: String, kind: BannerKind, modifier: Modifier = Modifier) {
    val (bg, fg) = when (kind) {
        BannerKind.INFO -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        BannerKind.SUCCESS -> Color(0xFFDFF2E2) to Color(0xFF14532D)
        BannerKind.WARNING -> Color(0xFFFFF1CC) to Color(0xFF6B4E00)
        BannerKind.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = bg,
    ) {
        Text(
            text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}
