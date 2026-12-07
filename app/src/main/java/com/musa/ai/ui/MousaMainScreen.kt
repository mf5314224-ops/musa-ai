package com.musa.ai.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.musa.ai.ChatUiState
import com.musa.ai.ModelInfo
import com.musa.ai.cloud.CloudModels
import com.musa.ai.ui.chat.ModelPickerSheet
import com.musa.ai.ui.chat.MusaChatScreen
import com.musa.ai.ui.components.FloatingOmniInputBar
import com.musa.ai.ui.components.MusaIconButton
import com.musa.ai.ui.navigation.ChatDrawer
import com.musa.ai.ui.theme.MusaColors
import java.time.LocalTime
import kotlinx.coroutines.launch

/**
 * Agentic Design System (2026-12-07) — Command Center home + live chat.
 *
 * The home is the agent's command center: a minimal floating top bar
 * (history drawer on the RIGHT, glass Model Pill in the CENTER, new
 * chat on the LEFT — RTL), a dynamic greeting with the agent status,
 * and a Bento grid of the four modes with a soft glow + haptic
 * feedback on touch. A smooth [AnimatedVisibility] transition switches
 * between the welcome mode and the live chat mode; chat mode EMBEDS
 * the existing [MusaChatScreen] — the chat UI itself is not rewritten.
 *
 * SAME-VIEWMODEL RULE (as in MusaChatScreen): this screen creates no
 * ViewModel, engine, voice session or agent of its own. All state
 * lives in [ChatUiState] from the Activity's ChatViewModel; every
 * callback is a parameter with a no-op default so the screen also
 * compiles standalone (pass `state = ChatUiState()`).
 *
 * Drawer note: this screen hosts the outer [ModalNavigationDrawer]
 * (opened from the home top bar). [MusaChatScreen] keeps its own
 * inner drawer for chat mode, so both modes open the same [ChatDrawer]
 * content.
 */
enum class MusaMode {
    PHONE_CONTROL,
    CODING,
    CONTENT,
    MEMORY
}

private fun defaultPromptForMode(mode: MusaMode): String = when (mode) {
    MusaMode.PHONE_CONTROL -> "ما المهام التي تستطيع تنفيذها على هاتفي؟"
    MusaMode.CODING -> "ساعدني في البرمجة"
    MusaMode.CONTENT -> "حوّل فكرة إلى محتوى"
    MusaMode.MEMORY -> "ما الذي تتعلمه من تصحيحاتي؟"
}

private fun greetingForHour(hour: Int): String = when (hour) {
    in 5..11 -> "صباح الخير"
    in 12..16 -> "طاب يومك"
    in 17..22 -> "مساء الخير"
    else -> "ليلة سعيدة"
}

@Composable
fun MousaMainScreen(
    state: ChatUiState = ChatUiState(),
    onInputChange: (String) -> Unit = {},
    onSend: () -> Unit = {},
    onNewChat: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenMemory: () -> Unit = {},
    onOpenVoice: () -> Unit = {},
    onOpenDashboard: () -> Unit = {},
    onCorrect: (Long, String) -> Unit = { _, _ -> },
    onSelectModel: (ModelInfo) -> Unit = {},
    onThinkingChange: (Boolean) -> Unit = {},
    onSuggestion: (String) -> Unit = {},
    onSelectCloudModel: (String) -> Unit = {},
    onModeClick: (MusaMode) -> Unit = { mode -> onSuggestion(defaultPromptForMode(mode)) },
    isAccessibilityEnabled: Boolean = false,
    lastRepoName: String? = null,
    memoryCount: Int = 0,
    modifier: Modifier = Modifier
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showModelSheet by remember { mutableStateOf(false) }
    var homeDraft by remember { mutableStateOf("") }

    val inChat = state.messages.isNotEmpty()
    val modelLabel = if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
        CloudModels.byId(state.selectedCloudModelId)?.displayName ?: "Gemini"
    } else {
        state.selectedModel.displayName.substringBefore(" —")
    }
    val statusText = if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
        "متصل بالسحابة • جاهز للتحكم"
    } else {
        "على الجهاز • جاهز للتحكم"
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ChatDrawer(
                onNewChat = onNewChat,
                onOpenMemory = onOpenMemory,
                onOpenDashboard = onOpenDashboard,
                onPhoneControl = {
                    onSuggestion("ما المهام التي تستطيع تنفيذها على هاتفي؟")
                },
                onOpenSettings = onOpenSettings,
                onClose = { scope.launch { drawerState.close() } }
            )
        }
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MusaColors.Obsidian)
        ) {
            AnimatedVisibility(
                visible = !inChat,
                enter = fadeIn() + slideInVertically { -it / 4 },
                exit = fadeOut() + slideOutVertically { -it / 4 }
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Floating top bar: drawer (right) • Model Pill (center) • new chat (left).
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MusaIconButton(
                            icon = Icons.Filled.Menu,
                            contentDescription = "القائمة",
                            onClick = { scope.launch { drawerState.open() } },
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(20.dp),
                            color = MusaColors.CardSurface.copy(alpha = 0.85f),
                            border = BorderStroke(1.dp, MusaColors.GlassBorder),
                            onClick = { showModelSheet = true }
                        ) {
                            Row(
                                modifier = Modifier.padding(
                                    horizontal = 14.dp,
                                    vertical = 8.dp
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = "موسى • $modelLabel",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Filled.KeyboardArrowDown,
                                    contentDescription = "تغيير النموذج",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        MusaIconButton(
                            icon = Icons.Filled.Add,
                            contentDescription = "محادثة جديدة",
                            onClick = onNewChat,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Dynamic greeting + agent status.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .padding(top = 8.dp)
                    ) {
                        Text(
                            text = "${greetingForHour(LocalTime.now().hour)}، أنا موسى",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(MusaColors.SuccessEmerald)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))

                    // Bento grid of the four modes.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        BentoCard(
                            icon = Icons.Filled.PhoneAndroid,
                            title = "تحكم في الهاتف",
                            subtitle = "نفّذ مهام على جهازك خطوة بخطوة",
                            badgeText = if (isAccessibilityEnabled) {
                                "مفعّل"
                            } else {
                                "فعّل Accessibility"
                            },
                            badgeColor = if (isAccessibilityEnabled) {
                                MusaColors.SuccessEmerald
                            } else {
                                MusaColors.ApprovalAmber
                            },
                            onClick = { onModeClick(MusaMode.PHONE_CONTROL) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(132.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BentoCard(
                                icon = Icons.Filled.Code,
                                title = "ساعدني في البرمجة",
                                subtitle = "اكتب وحلّل الكود مع السحابة",
                                badgeText = lastRepoName?.let { "آخر مستودع: $it" }
                                    ?: "آخر مستودع GitHub",
                                badgeColor = MusaColors.AccentSky,
                                onClick = { onModeClick(MusaMode.CODING) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(128.dp)
                            )
                            BentoCard(
                                icon = Icons.Filled.Article,
                                title = "إدارة المحتوى",
                                subtitle = "حوّل فكرة إلى منشورات وفيديو",
                                badgeText = "أفكار وجدولة",
                                badgeColor = MusaColors.AccentSky,
                                onClick = { onModeClick(MusaMode.CONTENT) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(128.dp)
                            )
                        }
                        BentoCard(
                            icon = Icons.Filled.Memory,
                            title = "استكشف ذاكرتي",
                            subtitle = "تفضيلاتك وأكوادك وتاريخك",
                            badgeText = if (memoryCount > 0) {
                                "$memoryCount ذكرى محفوظة"
                            } else {
                                "لا ذكريات بعد"
                            },
                            badgeColor = MusaColors.AccentIndigo,
                            onClick = { onModeClick(MusaMode.MEMORY) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(108.dp)
                        )
                    }

                    Spacer(modifier = Modifier.weight(1f))
                    FloatingOmniInputBar(
                        value = homeDraft,
                        onValueChange = { homeDraft = it },
                        onSend = {
                            if (homeDraft.isBlank()) return@FloatingOmniInputBar
                            val text = homeDraft
                            homeDraft = ""
                            onInputChange(text)
                            onSend()
                        },
                        onMicToggle = onOpenVoice,
                        isGenerating = state.isGenerating
                    )
                }
            }

            AnimatedVisibility(
                visible = inChat,
                enter = fadeIn() + slideInVertically { it / 4 },
                exit = fadeOut() + slideOutVertically { it / 4 }
            ) {
                MusaChatScreen(
                    state = state,
                    onInputChange = onInputChange,
                    onSend = onSend,
                    onNewChat = onNewChat,
                    onOpenSettings = onOpenSettings,
                    onOpenMemory = onOpenMemory,
                    onOpenVoice = onOpenVoice,
                    onOpenDashboard = onOpenDashboard,
                    onCorrect = onCorrect,
                    onSelectModel = onSelectModel,
                    onThinkingChange = onThinkingChange,
                    onSuggestion = onSuggestion,
                    onSelectCloudModel = onSelectCloudModel
                )
            }
        }
    }

    if (showModelSheet) {
        ModelPickerSheet(
            state = state,
            onDismiss = { showModelSheet = false },
            onSelectModel = { onSelectModel(it); showModelSheet = false },
            onOpenSettings = onOpenSettings,
            onSelectCloudModel = onSelectCloudModel
        )
    }
}

/**
 * One Bento grid card: glass surface, hairline border, gradient-tinted
 * icon, title, subtitle and a status/shortcut badge. On touch the
 * border glows sky-blue, the card scales to 0.98 and a haptic tick
 * fires.
 */
@Composable
private fun BentoCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String?,
    badgeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        label = "bentoScale"
    )
    val borderColor by animateColorAsState(
        targetValue = if (pressed) MusaColors.AccentSky else MusaColors.GlassBorder,
        label = "bentoBorder"
    )
    Surface(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        modifier = modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        },
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, borderColor),
        interactionSource = interactionSource
    ) {
        Column(
            modifier = Modifier.padding(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MusaColors.AccentGradient),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (badgeText != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor
                    )
                }
            }
        }
    }
}
