package com.musa.ai.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.MusaColors

/**
 * Agentic Design System (2026-12-07) — interactive agent components.
 *
 * OLED Dark & Glassmorphism: every card uses the glass surface
 * ([MusaColors.CardSurface]) with the 1.dp hairline border
 * ([MusaColors.GlassBorder]) and the electric indigo→sky accent.
 *
 * Blur note: the floating bar's glass look comes from its translucent
 * surface (92% alpha) + hairline border. A plain `Modifier.blur()` on
 * the bar would blur the bar's own text and icons as well, so no blur
 * modifier is applied here — true backdrop blur belongs to the host
 * window, not to this composable.
 */

/** One live step inside [ThinkingAccordion]. */
data class ThinkingStep(
    val text: String,
    val done: Boolean = false
)

/** Execution state of one tool call, shown in [ToolExecutionPill]. */
enum class ToolStatus {
    RUNNING,
    DONE,
    FAILED
}

/** What the "+" button in [FloatingOmniInputBar] can attach. */
enum class AttachmentKind {
    IMAGE,
    CODE,
    SCREENSHOT
}

/** A sensitive action waiting for the owner's approval. */
data class ApprovalAction(
    val title: String,
    val description: String,
    val details: String? = null
)

/** Small pulsing dot (working indicator). */
@Composable
private fun PulsingDot(
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp
) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha))
    )
}

/**
 * Collapsible thinking card: shown while the agent works, listing its
 * live steps ("يقرأ شاشة الهاتف..." then "يحلل الأزرار...") with a
 * pulsing indicator. Tapping the header collapses / expands it; when
 * work starts it expands again automatically. After the task ends the
 * owner can fold it away.
 */
@Composable
fun ThinkingAccordion(
    steps: List<ThinkingStep>,
    isWorking: Boolean,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = true
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    LaunchedEffect(isWorking) {
        if (isWorking) expanded = true
    }
    MusaCard(
        modifier = modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, MusaColors.GlassBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Psychology,
                contentDescription = null,
                tint = MusaColors.AccentSky,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isWorking) "موسى يعمل الآن…" else "خطوات موسى",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (isWorking) {
                PulsingDot(color = MusaColors.SuccessEmerald)
                Spacer(modifier = Modifier.width(8.dp))
            }
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "طي" else "توسيع",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Column(modifier = Modifier.padding(top = 10.dp)) {
                if (steps.isEmpty()) {
                    LoadingIndicator(
                        text = if (isWorking) "يفكر…" else "لا توجد خطوات بعد"
                    )
                } else {
                    for (step in steps) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = 4.dp)
                        ) {
                            if (step.done) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "تم",
                                    tint = MusaColors.SuccessEmerald,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                PulsingDot(color = MusaColors.AccentSky)
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = step.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (step.done) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Small capsule showing the tool the agent used (e.g. "GitHub: Create PR"
 * or "FFmpeg: Clip Video") with its status: a spinner while running, a
 * green check when done, a red warning when failed.
 */
@Composable
fun ToolExecutionPill(
    toolName: String,
    status: ToolStatus,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MusaColors.GlassBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (status) {
                ToolStatus.RUNNING -> CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = MusaColors.AccentSky
                )
                ToolStatus.DONE -> Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "تم",
                    tint = MusaColors.SuccessEmerald,
                    modifier = Modifier.size(16.dp)
                )
                ToolStatus.FAILED -> Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = "فشل",
                    tint = MusaColors.EmergencyRed,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = toolName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

/**
 * Interactive approval card: the amber-bordered [ConfirmationBanner]
 * (Axis 2 gate) with "موافقة وتنفيذ" / "رفض". Shown before any
 * sensitive action — sending a WhatsApp message, editing a code file,
 * deleting, spending. No dismiss button by design: closing it must not
 * silently drop a pending approval.
 */
@Composable
fun ApprovalCard(
    action: ApprovalAction,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    ConfirmationBanner(
        title = action.title,
        actionDescription = action.description,
        actionDetails = action.details,
        onApprove = onApprove,
        onReject = onReject,
        modifier = modifier
    )
}

/** Convenience overload with plain parameters instead of [ApprovalAction]. */
@Composable
fun ApprovalCard(
    actionTitle: String,
    actionDescription: String,
    actionDetails: String?,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    ApprovalCard(
        action = ApprovalAction(actionTitle, actionDescription, actionDetails),
        onApprove = onApprove,
        onReject = onReject,
        modifier = modifier
    )
}

/** Live animated audio waveform (continuous talk mode). */
@Composable
private fun AudioWaveform(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "waveform")
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        for (i in 0 until 5) {
            val barHeight by transition.animateFloat(
                initialValue = 4f,
                targetValue = 18f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 350 + i * 90,
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "waveBar$i"
            )
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(barHeight.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MusaColors.AccentSky)
            )
        }
    }
}

/**
 * Floating omni-input bar: a glass capsule at the bottom of the screen
 * that rises smoothly with the keyboard ([imePadding]).
 *
 * Contents: "+" attach button (image / code / screenshot menu), a
 * multi-line text field, an interactive mic button that turns into a
 * live animated waveform while continuous talk mode is on, and a
 * gradient send button (enabled only when there is text and nothing
 * is generating).
 *
 * The mic button only toggles the listening state — the host wires
 * [onMicToggle] to the existing voice screen. Attachment actions have
 * no backend yet: [onAttach] fires with the chosen kind and the host
 * decides what to do with it.
 */
@Composable
fun FloatingOmniInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    onAttach: (AttachmentKind) -> Unit = {},
    isListening: Boolean = false,
    onMicToggle: () -> Unit = {},
    isGenerating: Boolean = false
) {
    var showAttachMenu by remember { mutableStateOf(false) }
    val canSend = value.isNotBlank() && !isGenerating
    Box(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = MusaColors.CardSurface.copy(alpha = 0.92f),
            border = BorderStroke(1.dp, MusaColors.GlassBorder),
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    IconButton(
                        onClick = { showAttachMenu = true }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "إرفاق",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = showAttachMenu,
                        onDismissRequest = { showAttachMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("صورة") },
                            leadingIcon = {
                                Icon(Icons.Filled.Image, contentDescription = null)
                            },
                            onClick = {
                                showAttachMenu = false
                                onAttach(AttachmentKind.IMAGE)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("كود") },
                            leadingIcon = {
                                Icon(Icons.Filled.Code, contentDescription = null)
                            },
                            onClick = {
                                showAttachMenu = false
                                onAttach(AttachmentKind.CODE)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("لقطة شاشة") },
                            leadingIcon = {
                                Icon(Icons.Filled.PhotoCamera, contentDescription = null)
                            },
                            onClick = {
                                showAttachMenu = false
                                onAttach(AttachmentKind.SCREENSHOT)
                            }
                        )
                    }
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MusaColors.AccentSky),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = { if (canSend) onSend() }
                    ),
                    decorationBox = { innerTextField ->
                        Box(modifier = Modifier.padding(vertical = 10.dp)) {
                            if (value.isEmpty()) {
                                Text(
                                    text = "اكتب رسالتك لموسى…",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            innerTextField()
                        }
                    }
                )
                if (isListening) {
                    AudioWaveform(modifier = Modifier.padding(horizontal = 4.dp))
                    IconButton(onClick = onMicToggle) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = "إيقاف التحدث",
                            tint = MusaColors.EmergencyRed
                        )
                    }
                } else {
                    IconButton(onClick = onMicToggle) {
                        Icon(
                            imageVector = Icons.Filled.Mic,
                            contentDescription = "التحدث",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            brush = MusaColors.AccentGradient,
                            alpha = if (canSend) 1f else 0.4f
                        )
                        .clickable(enabled = canSend) { onSend() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowUpward,
                        contentDescription = "إرسال",
                        tint = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

/**
 * Artifacts bottom sheet / canvas: when the agent writes long code or
 * builds a content plan, it opens here as an expandable sheet with
 * copy, live preview and export actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactSheet(
    title: String,
    content: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isCode: Boolean = true,
    onCopy: () -> Unit = {},
    onPreview: () -> Unit = {},
    onExport: () -> Unit = {}
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "إغلاق",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Text(
                    text = content,
                    style = if (isCode) {
                        MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCopy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("نسخ")
                }
                OutlinedButton(
                    onClick = onPreview,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("معاينة حية")
                }
                OutlinedButton(
                    onClick = onExport,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("تصدير")
                }
            }
        }
    }
}
