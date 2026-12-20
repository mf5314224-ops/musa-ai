package com.musa.ai.ui.home

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import com.musa.ai.control.MusaAccessibilityService

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.musa.ai.ui.components.HumanInTheLoopApprovalSheet
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.theme.MusaPalette
import kotlinx.coroutines.launch

private const val DRAWER_CHAT_BUTTON_LABEL = "الدردشة"
private const val SUBSCRIPTION_PILL_LABEL = "اشتراك"
private const val TASK_MODE_TITLE = "وضع المهمة"
private const val TASK_MODE_SUBTITLE = "اكتب الخطوة التي تريد إنجازها على جهازك، وسيطلب موسى موافقتك قبل أي إجراء مهم."
private const val MIC_CONTENT_DESC = "إدخال صوتي"

private val TASK_MODE_SUGGESTIONS: List<String> = listOf(
    "جهّز رسالة سريعة في واتساب قبل الإرسال",
    "تفقّد أهم إشعارات اليوم ولخّصها لي",
    "رتّب لي تذكيرًا بمواعيد اليوم"
)

private data class HomeColors(
    val background: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val drawerContainer: Color,
    val border: Color,
    val userBubble: Color,
    val userBubbleText: Color,
    val assistantBubble: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val voicePillBg: Color,
    val voicePillIcon: Color,
    val warning: Color,
    val danger: Color
)

@Composable
private fun rememberHomeColors(mode: AppAppearanceMode): HomeColors {
    val isDark = when (mode) {
        AppAppearanceMode.DARK -> true
        AppAppearanceMode.LIGHT -> false
        AppAppearanceMode.SYSTEM -> isSystemInDarkTheme()
    }
    return if (isDark) {
        HomeColors(
            background = MusaPalette.Background,
            surface = MusaPalette.GlassSurface,
            surfaceElevated = MusaPalette.SurfaceElevated,
            drawerContainer = Color(0xFF10151F),
            border = MusaPalette.GlassBorder,
            userBubble = MusaPalette.UserBubble,
            userBubbleText = MusaPalette.TextPrimary,
            assistantBubble = MusaPalette.AssistantBubble,
            textPrimary = MusaPalette.TextPrimary,
            textSecondary = MusaPalette.TextSecondary,
            textMuted = MusaPalette.TextMuted,
            accent = MusaPalette.Accent,
            accentSoft = MusaPalette.AccentSoft,
            voicePillBg = MusaPalette.TextPrimary,
            voicePillIcon = MusaPalette.Background,
            warning = MusaPalette.WarningAmber,
            danger = MusaPalette.DangerRed
        )
    } else {
        HomeColors(
            background = Color(0xFFF8F9FB),
            surface = Color(0xFFFFFFFF),
            surfaceElevated = Color(0xFFF1F4F8),
            drawerContainer = Color(0xFFFFFFFF),
            border = Color(0x1A111827),
            userBubble = Color(0xFF2563EB),
            userBubbleText = Color(0xFFFFFFFF),
            assistantBubble = Color(0xFFFFFFFF),
            textPrimary = Color(0xFF111827),
            textSecondary = Color(0xFF4B5563),
            textMuted = Color(0xFF9CA3AF),
            accent = Color(0xFF2563EB),
            accentSoft = Color(0x142563EB),
            voicePillBg = Color(0xFF111827),
            voicePillIcon = Color(0xFFFFFFFF),
            warning = Color(0xFFD97706),
            danger = Color(0xFFDC2626)
        )
    }
}

@Composable
fun MusaHomeScreen(
    uiState: MusaHomeUiState,
    onSendMessage: (String) -> Unit,
    onToggleAgentMode: () -> Unit = {},
    onSelectModel: (String) -> Unit = {},
    onSelectDrawerItem: (DrawerNavItem) -> Unit = {},
    onSelectHistory: (String) -> Unit = {},
    onRenameConversation: (String, String) -> Unit = { _, _ -> },
    onDeleteConversation: (String) -> Unit = {},
    onTogglePinConversation: (String) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onNewChat: () -> Unit,
    onApproveRequest: () -> Unit,
    onRejectRequest: () -> Unit,
    onOpenSubscription: () -> Unit = {},
    onMicClick: () -> Unit = {},
    onVoiceModeClick: () -> Unit = {},
    externalDraft: String? = null,
    onExternalDraftChange: ((String) -> Unit)? = null,
    statusNotice: String? = null,
    activeProjectName: String? = null,
    pendingAttachments: List<PendingAttachment> = emptyList(),
    onRemoveAttachment: (String) -> Unit = {},
    onReplaceAttachment: (String, String, String) -> Unit = { _, _, _ -> },
    onAttachImageClick: (() -> Unit)? = null,
    onAttachFileClick: (() -> Unit)? = null,
    onStopGeneration: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = rememberHomeColors(uiState.appearanceMode)
    var localDraft by rememberSaveable { mutableStateOf("") }
    val draft = externalDraft ?: localDraft
    val setDraft: (String) -> Unit = { value ->
        if (onExternalDraftChange != null) onExternalDraftChange(value) else localDraft = value
    }
    var drawerSearchQuery by rememberSaveable { mutableStateOf("") }
    var showModelPicker by rememberSaveable { mutableStateOf(false) }
    var showAttachMenu by rememberSaveable { mutableStateOf(false) }
    var cropTarget by remember { mutableStateOf<PendingAttachment?>(null) }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val displayedMessages = uiState.messages

    LaunchedEffect(displayedMessages.size, uiState.isAgentModeEnabled) {
        if (displayedMessages.isNotEmpty()) {
            listState.animateScrollToItem(displayedMessages.lastIndex)
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            scrimColor = Color.Black.copy(alpha = 0.42f),
            drawerContent = {
                MusaNavigationDrawerContent(
                    uiState = uiState,
                    colors = colors,
                    searchQuery = drawerSearchQuery,
                    onSearchQueryChange = { drawerSearchQuery = it },
                    onSelectDrawerItem = { item ->
                        coroutineScope.launch { drawerState.close() }
                        onSelectDrawerItem(item)
                    },
                    onSelectConversation = { historyId ->
                        coroutineScope.launch { drawerState.close() }
                        onSelectHistory(historyId)
                    },
                    onRenameConversation = onRenameConversation,
                    onDeleteConversation = onDeleteConversation,
                    onTogglePinConversation = onTogglePinConversation,
                    onOpenSettings = {
                        coroutineScope.launch { drawerState.close() }
                        onOpenSettings()
                    },
                    onNewChat = {
                        drawerSearchQuery = ""
                        coroutineScope.launch { drawerState.close() }
                        onNewChat()
                    }
                )
            }
        ) {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .background(colors.background)
                    .testTag("musa-home-screen")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    // شريط علوي نظيف ومرتّب: منيو + محادثة جديدة + اشتراك + زر وضع الوكيل وحده
                    CleanTopBar(
                        colors = colors,
                        isAgentModeEnabled = uiState.isAgentModeEnabled,
                        showQuickNewChat = uiState.messages.isNotEmpty(),
                        onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
                        onNewChat = onNewChat,
                        selectedModelTitle = uiState.selectedModel.title,
                        onOpenModelPicker = { showModelPicker = true },
                        onToggleAgentMode = onToggleAgentMode
                    )

                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.border
                    )

                    // شريط خفيف عند تفعيل وضع الوكيل يوضح التحول من محادثة إلى مهمة
                    if (false) {
                        AgentModeBanner(
                            colors = colors,
                            selectedModelTitle = uiState.selectedModel.title
                        )
                    }

                    // المساحة الوسطى: ترحيب واقتراحات مرتبة، أو قائمة المحادثة/المهام، أو الدردشة الصوتية
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        when {
                            uiState.isVoiceChatModeActive -> {
                                VoiceChatActiveView(
                                    colors = colors,
                                    selectedModelTitle = uiState.selectedModel.title,
                                    onEndVoiceChat = onVoiceModeClick,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            }

                            displayedMessages.isEmpty() && uiState.isAgentModeEnabled -> {
                                TaskModeWelcomeState(
                                    colors = colors,
                                    onSuggestionClick = onSendMessage,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            }

                            displayedMessages.isEmpty() -> {
                                CleanWelcomeState(
                                    colors = colors,
                                    selectedModelTitle = uiState.selectedModel.title,
                                    onOpenModelPicker = { showModelPicker = true },
                                    onSuggestionClick = onSendMessage,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            }

                            else -> {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag(
                                            if (uiState.isAgentModeEnabled) {
                                                "musa-task-list"
                                            } else {
                                                "musa-chat-list"
                                            }
                                        ),
                                    contentPadding = PaddingValues(
                                        horizontal = 16.dp,
                                        vertical = 16.dp
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(
                                        items = displayedMessages,
                                        key = { it.id }
                                    ) { message ->
                                        ChatBubbleRow(
                                            message = message,
                                            colors = colors
                                        )
                                    }
                                    if (uiState.isThinking) {
                                        item(key = "thinking_indicator") {
                                            ThinkingHintRow(colors = colors)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (uiState.pendingApproval != null) {
                        HumanInTheLoopApprovalSheet(
                            request = uiState.pendingApproval,
                            onApprove = onApproveRequest,
                            onReject = onRejectRequest
                        )
                    }


                    val context = LocalContext.current
                    if (uiState.isAgentModeEnabled && !MusaAccessibilityService.isServiceConnected()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MusaPalette.WarningAmber.copy(alpha = 0.14f))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "خدمة إمكانية الوصول غير مفعّلة؛ لن يتمكن الوكيل من تنفيذ الخطوات على الهاتف حتى تفعيلها.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MusaPalette.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(onClick = {
                                                    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    context.startActivity(intent)
                                                }),
                                shape = RoundedCornerShape(999.dp),
                                color = MusaPalette.WarningAmber
                            ) {
                                Text(
                                    text = "إعدادات الوصول",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.Black,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    if (statusNotice != null || activeProjectName != null || pendingAttachments.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                                .testTag("musa-home-status-strip"),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (activeProjectName != null) {
                                Text(
                                    text = "المشروع النشط: $activeProjectName",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent
                                )
                            }
                            pendingAttachments.forEach { attachment ->
                                AttachmentCard(
                                    colors = colors,
                                    attachment = attachment,
                                    onRemove = { onRemoveAttachment(attachment.id) },
                                    onCrop = { cropTarget = attachment }
                                )
                            }
                            if (statusNotice != null) {
                                Text(
                                    text = statusNotice,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    modifier = Modifier.testTag("musa-home-status-notice")
                                )
                            }
                        }
                    }
                    // مربع الرسالة السفلي النظيف بدون شريط الأيقونات الأربع: زائد + كتابة + ميكروفون + دردشة صوتية/إرسال
                    if (!uiState.isVoiceChatModeActive) {
                        CleanMessageComposer(
                            colors = colors,
                            value = draft,
                            onValueChange = setDraft,
                            placeholder = if (uiState.isAgentModeEnabled) {
                                SimpleArabicCopy.INPUT_PLACEHOLDER_AGENT
                            } else {
                                SimpleArabicCopy.INPUT_PLACEHOLDER_CHAT
                            },
                            enabled = !uiState.isThinking,
                            isGenerating = uiState.isThinking,
                            onStopGeneration = onStopGeneration,
                            isAgentModeEnabled = uiState.isAgentModeEnabled,
                            onOpenModelPicker = { showAttachMenu = true },
                            onMicClick = onMicClick,
                            onVoiceModeClick = onVoiceModeClick,
                            onSend = {
                                val trimmed = draft.trim()
                                if (trimmed.isNotEmpty()) {
                                    setDraft("")
                                    onSendMessage(trimmed)
                                }
                            }
                        )
                    }
                }

                cropTarget?.let { target ->
                    CropAttachmentDialog(
                        colors = colors,
                        attachment = target,
                        onDismiss = { cropTarget = null },
                        onCropped = { uri, name ->
                            onReplaceAttachment(target.id, uri, name)
                            cropTarget = null
                        }
                    )
                }
                if (showModelPicker) {
                    ModelPickerDialog(
                        colors = colors,
                        models = uiState.availableModels,
                        selectedModelId = uiState.selectedModelId,
                        onSelect = { modelId ->
                            val opt = uiState.availableModels.firstOrNull { it.id == modelId }
                            showModelPicker = false
                            if (opt != null && opt.id.startsWith("local:") && !opt.isDownloaded) {
                                onOpenSettings()
                            } else {
                                onSelectModel(modelId)
                            }
                        },
                        onAttachImageClick = onAttachImageClick,
                        onAttachFileClick = onAttachFileClick,
                        onDismiss = { showModelPicker = false }
                    )
                }
                if (showAttachMenu) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { showAttachMenu = false },
                        title = { Text("إرفاق") },
                        text = {
                            Column {
                                androidx.compose.material3.TextButton(onClick = {
                                    showAttachMenu = false; onAttachImageClick?.invoke()
                                }) { Text("إرفاق صورة") }
                                androidx.compose.material3.TextButton(onClick = {
                                    showAttachMenu = false; onAttachFileClick?.invoke()
                                }) { Text("إرفاق ملف") }
                            }
                        },
                        confirmButton = {},
                        dismissButton = {
                            androidx.compose.material3.TextButton(onClick = { showAttachMenu = false }) {
                                Text("إلغاء")
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CleanTopBar(
    colors: HomeColors,
    isAgentModeEnabled: Boolean,
    showQuickNewChat: Boolean,
    onOpenDrawer: () -> Unit,
    onNewChat: () -> Unit,
    selectedModelTitle: String,
    onOpenModelPicker: () -> Unit,
    onToggleAgentMode: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("musa-top-bar")
    ) {
        // بداية الشريط (يمين في العربية): أيقونة المنيو + أيقونة محادثة جديدة خفيفة عند الحاجة
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenDrawer)
                    .semantics { contentDescription = SimpleArabicCopy.MENU_CONTENT_DESC }
                    .testTag("musa-menu-btn"),
                shape = CircleShape,
                color = colors.surface,
                border = BorderStroke(0.75.dp, colors.border)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MenuLinesIcon(
                        tint = colors.textPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (showQuickNewChat) {
                Surface(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onNewChat)
                        .semantics { contentDescription = SimpleArabicCopy.NEW_CHAT_LABEL }
                        .testTag("musa-top-new-chat-btn"),
                    shape = CircleShape,
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.border)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        EditPenIcon(
                            tint = colors.textSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }

        // منتصف الشريط: مكان الاشتراك النظيف
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onOpenModelPicker)
                .testTag("musa-top-model-btn"),
            shape = RoundedCornerShape(999.dp),
            color = colors.accentSoft,
            border = BorderStroke(0.75.dp, colors.accent.copy(alpha = 0.35f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SparkIcon(
                    tint = colors.accent,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = selectedModelTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textPrimary
                )
            }
        }

        // وضع الوكيل مدمج في المحادثة: لا زر منفصل
        if (false) Surface(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onToggleAgentMode)
                .testTag("musa-agent-mode-btn"),
            shape = RoundedCornerShape(999.dp),
            color = if (isAgentModeEnabled) colors.accent else colors.surface,
            border = BorderStroke(
                width = 0.75.dp,
                color = if (isAgentModeEnabled) colors.accent else colors.border
            )
        ) {
            Text(
                text = SimpleArabicCopy.AGENT_MODE_LABEL,
                style = MaterialTheme.typography.labelMedium,
                color = if (isAgentModeEnabled) Color.White else colors.textPrimary,
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
            )
        }
    }
}

@Composable
private fun AgentModeBanner(
    colors: HomeColors,
    selectedModelTitle: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.accentSoft)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("musa-agent-mode-banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = SimpleArabicCopy.AGENT_BANNER_TEXT,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = selectedModelTitle,
            style = MaterialTheme.typography.labelSmall,
            color = colors.accent
        )
    }
}

@Composable
private fun CleanWelcomeState(
    colors: HomeColors,
    selectedModelTitle: String,
    onOpenModelPicker: () -> Unit,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .testTag("musa-welcome-state"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // علامة هادئة ونظيفة باسم التطبيق
        Surface(
            shape = CircleShape,
            color = colors.accentSoft,
            border = BorderStroke(0.75.dp, colors.accent.copy(alpha = 0.28f)),
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                SparkIcon(
                    tint = colors.accent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = SimpleArabicCopy.WELCOME_TITLE,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = SimpleArabicCopy.WELCOME_SUBTITLE,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(12.dp))

        // مؤشر خفيف للنموذج الحالي يمكن لمسه للتبديل أو استخدام زر + بالأسفل
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onOpenModelPicker)
                .testTag("musa-welcome-model-chip"),
            shape = RoundedCornerShape(999.dp),
            color = colors.surfaceElevated,
            border = BorderStroke(0.5.dp, colors.border)
        ) {
            Text(
                text = selectedModelTitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // اقتراحات مرتبة بهدوء ومسافات مريحة
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SimpleArabicCopy.STARTER_SUGGESTIONS.forEachIndexed { index, suggestion ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onSuggestionClick(suggestion) }
                        .testTag("musa-suggestion-$index"),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.border)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = suggestion,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        ChevronRtlIcon(
                            tint = colors.textMuted,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskModeWelcomeState(
    colors: HomeColors,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .testTag("musa-task-mode-state"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = colors.accentSoft,
            border = BorderStroke(0.75.dp, colors.accent.copy(alpha = 0.35f))
        ) {
            Text(
                text = TASK_MODE_TITLE,
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = TASK_MODE_SUBTITLE,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(22.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TASK_MODE_SUGGESTIONS.forEachIndexed { index, suggestion ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onSuggestionClick(suggestion) }
                        .testTag("musa-task-suggestion-$index"),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surface,
                    border = BorderStroke(0.75.dp, colors.accent.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = suggestion,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        ChevronRtlIcon(
                            tint = colors.accent,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceChatActiveView(
    colors: HomeColors,
    selectedModelTitle: String,
    onEndVoiceChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp)
            .testTag("musa-voice-chat-view"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = colors.accentSoft
        ) {
            Text(
                text = "${SimpleArabicCopy.STATUS_VOICE_CHAT_ACTIVE} • $selectedModelTitle",
                style = MaterialTheme.typography.labelSmall,
                color = colors.accent,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
            )
        }

        Spacer(modifier = Modifier.height(28.dp))

        Box(
            modifier = Modifier
                .size(116.dp)
                .clip(CircleShape)
                .background(colors.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
                contentAlignment = Alignment.Center
            ) {
                VoiceWaveformIcon(
                    tint = Color.White,
                    modifier = Modifier.size(30.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        Text(
            text = SimpleArabicCopy.VOICE_CHAT_LISTENING_TITLE,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.textPrimary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = SimpleArabicCopy.VOICE_CHAT_LISTENING_SUBTITLE,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(28.dp))

        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onEndVoiceChat)
                .testTag("musa-end-voice-btn"),
            shape = RoundedCornerShape(999.dp),
            color = colors.danger
        ) {
            Text(
                text = SimpleArabicCopy.VOICE_CHAT_END_LABEL,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 11.dp)
            )
        }
    }
}

@Composable
private fun AttachmentCard(
    colors: HomeColors,
    attachment: PendingAttachment,
    onRemove: () -> Unit,
    onCrop: () -> Unit
) {
    val context = LocalContext.current
    val thumb = remember(attachment.uriString) {
        if (!attachment.isImage) null else runCatching {
            context.contentResolver.openInputStream(Uri.parse(attachment.uriString))?.use {
                BitmapFactory.decodeStream(it)
            }
        }.getOrNull()
    }
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("musa-attachment-card-${attachment.id}"),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(0.7.dp, colors.border)
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = attachment.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
                )
            } else {
                Box(
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp))
                        .background(colors.surface),
                    contentAlignment = Alignment.Center
                ) { Text(if (attachment.isImage) "صورة" else "ملف", color = colors.textSecondary) }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (attachment.isImage) "صورة جاهزة للإرسال" else "ملف جاهز للإرسال",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
            }
            if (attachment.isImage) {
                Text(
                    text = "قص",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onCrop)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("musa-crop-attachment-${attachment.id}")
                )
            }
            Text(
                text = "إزالة",
                style = MaterialTheme.typography.labelMedium,
                color = colors.danger,
                modifier = Modifier.clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("musa-remove-attachment-${attachment.id}")
            )
        }
    }
}

@Composable
private fun CropAttachmentDialog(
    colors: HomeColors,
    attachment: PendingAttachment,
    onDismiss: () -> Unit,
    onCropped: (String, String) -> Unit
) {
    val context = LocalContext.current
    var aspect by remember { mutableStateOf(1f) }
    var offsetY by remember { mutableStateOf(0f) }
    val bitmap = remember(attachment.uriString) {
        runCatching {
            context.contentResolver.openInputStream(Uri.parse(attachment.uriString))?.use {
                BitmapFactory.decodeStream(it)
            }
        }.getOrNull()
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("قص الصورة") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = attachment.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(220.dp)
                            .clip(RoundedCornerShape(14.dp))
                    )
                } else {
                    Text("تعذّر فتح الصورة للقص.")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("مربع" to 1f, "٤:٣" to 4f / 3f, "١٦:٩" to 16f / 9f).forEach { (label, value) ->
                        Surface(
                            modifier = Modifier.clip(RoundedCornerShape(999.dp))
                                .clickable { aspect = value },
                            shape = RoundedCornerShape(999.dp),
                            color = if (aspect == value) colors.accent else colors.surfaceElevated
                        ) {
                            Text(
                                label,
                                color = if (aspect == value) Color.White else colors.textPrimary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                Text("حرّك مكان القص لفوق وتحت", style = MaterialTheme.typography.labelSmall)
                Slider(value = offsetY, onValueChange = { offsetY = it }, valueRange = -1f..1f)
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(
                enabled = bitmap != null,
                onClick = {
                    val src = bitmap ?: return@TextButton
                    val cropW: Int
                    val cropH: Int
                    if (src.width.toFloat() / src.height > aspect) {
                        cropH = src.height; cropW = (cropH * aspect).toInt().coerceAtLeast(1)
                    } else {
                        cropW = src.width; cropH = (cropW / aspect).toInt().coerceAtLeast(1)
                    }
                    val x = (src.width - cropW) / 2
                    val maxY = src.height - cropH
                    val y = ((maxY / 2f) + offsetY * (maxY / 2f)).toInt().coerceIn(0, maxY.coerceAtLeast(0))
                    val cropped = Bitmap.createBitmap(src, x, y, cropW, cropH)
                    val file = java.io.File(context.cacheDir, "musa-crop-${System.currentTimeMillis()}.jpg")
                    java.io.FileOutputStream(file).use {
                        cropped.compress(Bitmap.CompressFormat.JPEG, 92, it)
                    }
                    onCropped(Uri.fromFile(file).toString(), "صورة مقصوصة.jpg")
                }
            ) { Text("قص واستخدام") }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun CleanMessageComposer(
    colors: HomeColors,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    isGenerating: Boolean = false,
    onStopGeneration: () -> Unit = {},
    isAgentModeEnabled: Boolean,
    onOpenModelPicker: () -> Unit,
    onMicClick: () -> Unit,
    onVoiceModeClick: () -> Unit,
    onSend: () -> Unit
) {
    val canSend = enabled && value.isNotBlank()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("musa-input-bar"),
        shape = RoundedCornerShape(28.dp),
        color = colors.surface,
        border = BorderStroke(
            width = 0.85.dp,
            color = if (isAgentModeEnabled) {
                colors.accent.copy(alpha = 0.50f)
            } else {
                colors.border
            }
        ),
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 7.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // أثناء التوليد: زر إيقاف حقيقي يصل للمحرك، لا انتظار صامت.
            // وإلا زر الدردشة الصوتية، ويتحول لزر إرسال عند الكتابة.
            if (isGenerating) {
                Surface(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onStopGeneration)
                        .semantics { contentDescription = "إيقاف الرد" }
                        .testTag("musa-stop-btn"),
                    shape = CircleShape,
                    color = colors.danger
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White)
                        )
                    }
                }
            } else if (canSend) {
                Surface(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onSend)
                        .semantics { contentDescription = SimpleArabicCopy.SEND_LABEL }
                        .testTag("musa-send-btn"),
                    shape = CircleShape,
                    color = colors.accent
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        SendUpArrowIcon(
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            } else {
                Surface(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled, onClick = onVoiceModeClick)
                        .semantics { contentDescription = SimpleArabicCopy.VOICE_CHAT_MODE_LABEL }
                        .testTag("musa-voice-btn"),
                    shape = CircleShape,
                    color = colors.voicePillBg
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        VoiceWaveformIcon(
                            tint = colors.voicePillIcon,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            // حقل كتابة الرسالة النظيف
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = colors.textPrimary
                    ),
                    cursorBrush = SolidColor(colors.accent),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("musa-message-input")
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            // زر الميكروفون
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, onClick = onMicClick)
                    .semantics { contentDescription = MIC_CONTENT_DESC }
                    .testTag("musa-mic-btn"),
                contentAlignment = Alignment.Center
            ) {
                MicrophoneIcon(
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            // زر + السفلي لاختيار النموذج
            Surface(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, onClick = onOpenModelPicker)
                    .semantics { contentDescription = SimpleArabicCopy.MODEL_PICKER_CONTENT_DESC }
                    .testTag("musa-model-picker-btn"),
                shape = CircleShape,
                color = colors.surfaceElevated,
                border = BorderStroke(0.5.dp, colors.border)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = SimpleArabicCopy.MODEL_PICKER_SYMBOL,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.width(10.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MusaNavigationDrawerContent(
    uiState: MusaHomeUiState,
    colors: HomeColors,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelectDrawerItem: (DrawerNavItem) -> Unit,
    onSelectConversation: (String) -> Unit,
    onRenameConversation: (String, String) -> Unit = { _, _ -> },
    onDeleteConversation: (String) -> Unit = {},
    onTogglePinConversation: (String) -> Unit = {},
    onOpenSettings: () -> Unit,
    onNewChat: () -> Unit
) {
    val filteredConversations = uiState.filteredHistory(searchQuery)
    var renameTarget by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<ChatHistoryEntry?>(null)
    }
    var renameText by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf("")
    }
    var menuTarget by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<ChatHistoryEntry?>(null)
    }
    var deleteTarget by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<ChatHistoryEntry?>(null)
    }

    ModalDrawerSheet(
        modifier = Modifier
            .widthIn(max = 304.dp)
            .fillMaxHeight()
            .testTag("musa-navigation-drawer"),
        drawerContainerColor = colors.drawerContainer,
        drawerContentColor = colors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 14.dp)
        ) {
            // 1) شريط البحث النظيف أعلى الشريط الجانبي
            DrawerSearchField(
                colors = colors,
                value = searchQuery,
                onValueChange = onSearchQueryChange
            )

            Spacer(modifier = Modifier.height(14.dp))

            // 2) عناصر القائمة الأساسية ثم كل المحادثات بترتيب نظيف
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("musa-drawer-scroll-list"),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                items(
                    items = DrawerNavItem.entries,
                    key = { "drawer_nav_${it.name}" }
                ) { item ->
                    DrawerMenuItemRow(
                        colors = colors,
                        item = item,
                        selected = uiState.activeDrawerItem == item,
                        onClick = { onSelectDrawerItem(item) }
                    )
                }

                item(key = "drawer_conversations_divider") {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        thickness = 0.5.dp,
                        color = colors.border
                    )
                    Text(
                        text = SimpleArabicCopy.DRAWER_CONVERSATIONS_HEADER,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textMuted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                if (filteredConversations.isEmpty()) {
                    item(key = "drawer_empty_conversations") {
                        Text(
                            text = if (searchQuery.isBlank()) {
                                SimpleArabicCopy.DRAWER_EMPTY_CONVERSATIONS
                            } else {
                                SimpleArabicCopy.DRAWER_NO_SEARCH_RESULTS
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                                .testTag("musa-drawer-empty-conversations")
                        )
                    }
                } else {
                    items(
                        items = filteredConversations,
                        key = { "drawer_conv_${it.id}" }
                    ) { entry ->
                        val isActive = entry.id == uiState.activeConversationId
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = { onSelectConversation(entry.id) },
                                    onLongClick = { menuTarget = entry }
                                )
                                .testTag("musa-drawer-conv-${entry.id}"),
                            shape = RoundedCornerShape(12.dp),
                            color = if (isActive) colors.accentSoft else Color.Transparent
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = SimpleArabicCopy.cleanUserSummary(entry.title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isActive) colors.textPrimary else colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (entry.isPinned) "مثبّتة • " + entry.timeLabel else entry.timeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                thickness = 0.5.dp,
                color = colors.border
            )

            // 3) التذييل الثابت: الإعدادات/الملف الشخصي + زر الدردشة الأزرق بأيقونة القلم
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onOpenSettings)
                        .testTag("musa-drawer-settings-btn"),
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(0.5.dp, colors.border)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(colors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = uiState.profileDisplayName.firstOrNull()?.toString() ?: "م",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.accent
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = SimpleArabicCopy.cleanUserSummary(uiState.profileDisplayName),
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = SimpleArabicCopy.DRAWER_PROFILE_SETTINGS,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // زر الدردشة الأزرق بأيقونة قلم
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onNewChat)
                        .semantics { contentDescription = SimpleArabicCopy.NEW_CHAT_LABEL }
                        .testTag("musa-drawer-new-chat-btn"),
                    shape = RoundedCornerShape(14.dp),
                    color = colors.accent
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        EditPenIcon(
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = DRAWER_CHAT_BUTTON_LABEL,
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
    menuTarget?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { menuTarget = null },
            title = { Text(SimpleArabicCopy.cleanUserSummary(target.title)) },
            text = {
                Column {
                    androidx.compose.material3.TextButton(onClick = {
                        menuTarget = null; renameTarget = target; renameText = target.title
                    }) { Text("تغيير الاسم") }
                    androidx.compose.material3.TextButton(onClick = {
                        menuTarget = null; onTogglePinConversation(target.id)
                    }) { Text(if (target.isPinned) "إلغاء التثبيت" else "تثبيت في الأعلى") }
                    androidx.compose.material3.TextButton(onClick = {
                        menuTarget = null; deleteTarget = target
                    }) { Text("حذف المحادثة", color = colors.danger) }
                }
            },
            confirmButton = {},
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { menuTarget = null }) { Text("إلغاء") }
            }
        )
    }
    deleteTarget?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("حذف المحادثة؟") },
            text = { Text("هتتمسح «" + SimpleArabicCopy.cleanUserSummary(target.title) + "» نهائيًا.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    onDeleteConversation(target.id); deleteTarget = null
                }) { Text("حذف", color = colors.danger) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { deleteTarget = null }) { Text("إلغاء") }
            }
        )
    }
    renameTarget?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("تغيير اسم المحادثة") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    onRenameConversation(target.id, renameText)
                    renameTarget = null
                }) { Text("حفظ") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { renameTarget = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun DrawerSearchField(
    colors: HomeColors,
    value: String,
    onValueChange: (String) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(0.5.dp, colors.border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SearchLensIcon(
                tint = colors.textMuted,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        text = SimpleArabicCopy.DRAWER_SEARCH_PLACEHOLDER,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        color = colors.textPrimary
                    ),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("musa-drawer-search-input")
                )
            }
            if (value.isNotEmpty()) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .clickable { onValueChange("") }
                        .semantics { contentDescription = SimpleArabicCopy.SETTINGS_CLEAR_SEARCH_DESC }
                        .testTag("musa-drawer-search-clear"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "×",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerMenuItemRow(
    colors: HomeColors,
    item: DrawerNavItem,
    selected: Boolean,
    onClick: () -> Unit
) {
    val tint = if (selected) colors.accent else colors.textSecondary

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("musa-drawer-item-${item.name.lowercase()}"),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.accentSoft else Color.Transparent
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DrawerItemIcon(
                item = item,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = SimpleArabicCopy.drawerItemLabel(item),
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) colors.textPrimary else colors.textPrimary.copy(alpha = 0.92f)
            )
        }
    }
}

@Composable
private fun ModelPickerDialog(
    colors: HomeColors,
    models: List<ModelOption>,
    selectedModelId: String,
    onSelect: (String) -> Unit,
    onAttachImageClick: (() -> Unit)? = null,
    onAttachFileClick: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("musa-model-picker-dialog"),
                shape = RoundedCornerShape(22.dp),
                color = colors.drawerContainer,
                border = BorderStroke(0.75.dp, colors.border)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = SimpleArabicCopy.MODEL_SHEET_TITLE,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = SimpleArabicCopy.MODEL_SHEET_SUBTITLE,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )

                    Column(
                        modifier = Modifier
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                    models.forEachIndexed { index, model ->
                        if (index == 0 || models[index - 1].id.substringBefore(":") != model.id.substringBefore(":")) {
                            Text(
                                text = if (model.id.startsWith("local:")) "نماذج محلية" else "نماذج سحابية مجانية",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary
                            )
                        }
                        val isSelected = model.id == selectedModelId
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelect(model.id) }
                                .testTag("musa-model-option-${model.id}"),
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) colors.accentSoft else colors.surfaceElevated,
                            border = BorderStroke(
                                width = 0.75.dp,
                                color = if (isSelected) colors.accent else colors.border
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 13.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = model.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = if (model.id.startsWith("local:") && !model.isDownloaded)
                                            "غير محمّل — حمّله من الإعدادات" else model.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (model.id.startsWith("local:") && !model.isDownloaded)
                                            colors.danger else colors.textSecondary
                                    )
                                }
                                if (isSelected) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = SimpleArabicCopy.MODEL_SELECTED_BADGE,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accent
                                    )
                                }
                            }
                        }
                    }

                    }

                    if (onAttachImageClick != null || onAttachFileClick != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (onAttachImageClick != null) {
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            onDismiss()
                                            onAttachImageClick()
                                        }
                                        .testTag("musa-plus-attach-image"),
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.surfaceElevated,
                                    border = BorderStroke(0.5.dp, colors.border)
                                ) {
                                    Text(
                                        text = "إرفاق صورة",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.textPrimary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 10.dp)
                                    )
                                }
                            }
                            if (onAttachFileClick != null) {
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            onDismiss()
                                            onAttachFileClick()
                                        }
                                        .testTag("musa-plus-attach-file"),
                                    shape = RoundedCornerShape(12.dp),
                                    color = colors.surfaceElevated,
                                    border = BorderStroke(0.5.dp, colors.border)
                                ) {
                                    Text(
                                        text = "إرفاق ملف",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.textPrimary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 10.dp)
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Text(
                            text = SimpleArabicCopy.CLOSE_LABEL,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("musa-model-picker-close")
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatBubbleRow(
    message: SimpleChatMessage,
    colors: HomeColors
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isFromUser) Arrangement.Start else Arrangement.End
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 292.dp)
                .combinedClickable(
                    onClick = {},
                    onLongClick = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(message.text))
                    }
                )
                .semantics { contentDescription = "رسالة، ضغطة طويلة للنسخ" },
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (message.isFromUser) 5.dp else 18.dp,
                bottomEnd = if (message.isFromUser) 18.dp else 5.dp
            ),
            color = if (message.isFromUser) colors.userBubble else colors.assistantBubble,
            border = BorderStroke(
                width = 0.65.dp,
                color = when {
                    message.isFromUser -> colors.accent.copy(alpha = 0.25f)
                    else -> colors.border
                }
            )
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                // لا عنوان «وضع الوكيل» داخل الفقاعة: المحادثة والمهمة مكان واحد.
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (message.isFromUser) colors.userBubbleText else colors.textPrimary
                )
            }
        }
    }
}

@Composable
private fun ThinkingHintRow(colors: HomeColors) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.End
    ) {
        Text(
            text = SimpleArabicCopy.STATUS_THINKING,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )
    }
}

/* --- أيقونات خطّية خفيفة --- */

@Composable
private fun MenuLinesIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 1.8.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(tint, Offset(0f, h * 0.24f), Offset(w, h * 0.24f), sw, StrokeCap.Round)
        drawLine(tint, Offset(0f, h * 0.52f), Offset(w * 0.72f, h * 0.52f), sw, StrokeCap.Round)
        drawLine(tint, Offset(0f, h * 0.80f), Offset(w, h * 0.80f), sw, StrokeCap.Round)
    }
}

@Composable
private fun SparkIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.50f, h * 0.05f)
            lineTo(w * 0.62f, h * 0.38f)
            lineTo(w * 0.95f, h * 0.50f)
            lineTo(w * 0.62f, h * 0.62f)
            lineTo(w * 0.50f, h * 0.95f)
            lineTo(w * 0.38f, h * 0.62f)
            lineTo(w * 0.05f, h * 0.50f)
            lineTo(w * 0.38f, h * 0.38f)
            close()
        }
        drawPath(path = path, color = tint)
    }
}

@Composable
private fun ChevronRtlIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 1.6.dp.toPx()
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.65f, h * 0.18f)
            lineTo(w * 0.30f, h * 0.50f)
            lineTo(w * 0.65f, h * 0.82f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun MicrophoneIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 1.6.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height

        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.34f, h * 0.10f),
            size = Size(w * 0.32f, h * 0.46f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
            style = stroke
        )
        val arcPath = Path().apply {
            moveTo(w * 0.20f, h * 0.46f)
            cubicTo(w * 0.20f, h * 0.74f, w * 0.80f, h * 0.74f, w * 0.80f, h * 0.46f)
        }
        drawPath(arcPath, tint, style = stroke)
        drawLine(tint, Offset(w * 0.50f, h * 0.68f), Offset(w * 0.50f, h * 0.88f), sw, StrokeCap.Round)
        drawLine(tint, Offset(w * 0.34f, h * 0.88f), Offset(w * 0.66f, h * 0.88f), sw, StrokeCap.Round)
    }
}

@Composable
private fun VoiceWaveformIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 2.dp.toPx()
        val w = size.width
        val h = size.height
        val bars = listOf(
            0.18f to 0.26f,
            0.39f to 0.56f,
            0.61f to 0.72f,
            0.82f to 0.36f
        )
        bars.forEach { (xFraction, heightFraction) ->
            val top = h * (0.5f - heightFraction / 2f)
            val bottom = h * (0.5f + heightFraction / 2f)
            drawLine(
                color = tint,
                start = Offset(w * xFraction, top),
                end = Offset(w * xFraction, bottom),
                strokeWidth = sw,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun SendUpArrowIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(tint, Offset(w * 0.50f, h * 0.82f), Offset(w * 0.50f, h * 0.20f), sw, StrokeCap.Round)
        val arrowHead = Path().apply {
            moveTo(w * 0.24f, h * 0.44f)
            lineTo(w * 0.50f, h * 0.18f)
            lineTo(w * 0.76f, h * 0.44f)
        }
        drawPath(
            path = arrowHead,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun SearchLensIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 1.6.dp.toPx()
        val r = size.minDimension * 0.34f
        val center = Offset(size.width * 0.44f, size.height * 0.44f)
        drawCircle(color = tint, radius = r, center = center, style = Stroke(width = sw))
        drawLine(
            color = tint,
            start = Offset(center.x + r * 0.72f, center.y + r * 0.72f),
            end = Offset(size.width * 0.90f, size.height * 0.90f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun EditPenIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 1.6.dp.toPx()
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.16f, h * 0.84f)
            lineTo(w * 0.24f, h * 0.58f)
            lineTo(w * 0.72f, h * 0.10f)
            lineTo(w * 0.90f, h * 0.28f)
            lineTo(w * 0.42f, h * 0.76f)
            close()
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
private fun DrawerItemIcon(
    item: DrawerNavItem,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sw = 1.5.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height

        when (item) {
            DrawerNavItem.IMAGES -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.08f, h * 0.14f),
                    size = Size(w * 0.84f, h * 0.72f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke
                )
                drawCircle(
                    color = tint,
                    radius = w * 0.09f,
                    center = Offset(w * 0.34f, h * 0.38f)
                )
                val hills = Path().apply {
                    moveTo(w * 0.16f, h * 0.78f)
                    lineTo(w * 0.42f, h * 0.52f)
                    lineTo(w * 0.60f, h * 0.66f)
                    lineTo(w * 0.76f, h * 0.48f)
                    lineTo(w * 0.86f, h * 0.78f)
                }
                drawPath(hills, tint, style = stroke)
            }

            DrawerNavItem.LIBRARY -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.14f),
                    size = Size(w * 0.72f, h * 0.28f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.54f),
                    size = Size(w * 0.72f, h * 0.32f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke
                )
            }

            DrawerNavItem.CUSTOMIZE -> {
                drawLine(tint, Offset(w * 0.10f, h * 0.30f), Offset(w * 0.90f, h * 0.30f), sw, StrokeCap.Round)
                drawCircle(tint, w * 0.11f, Offset(w * 0.35f, h * 0.30f))
                drawLine(tint, Offset(w * 0.10f, h * 0.70f), Offset(w * 0.90f, h * 0.70f), sw, StrokeCap.Round)
                drawCircle(tint, w * 0.11f, Offset(w * 0.65f, h * 0.70f))
            }

            DrawerNavItem.PROJECTS -> {
                val folder = Path().apply {
                    moveTo(w * 0.10f, h * 0.24f)
                    lineTo(w * 0.42f, h * 0.24f)
                    lineTo(w * 0.52f, h * 0.36f)
                    lineTo(w * 0.90f, h * 0.36f)
                    lineTo(w * 0.90f, h * 0.82f)
                    lineTo(w * 0.10f, h * 0.82f)
                    close()
                }
                drawPath(folder, tint, style = stroke)
            }

            DrawerNavItem.TOOLS -> {
                drawCircle(tint, w * 0.16f, Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.10f), Offset(w * 0.50f, h * 0.26f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.74f), Offset(w * 0.50f, h * 0.90f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.10f, h * 0.50f), Offset(w * 0.26f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.74f, h * 0.50f), Offset(w * 0.90f, h * 0.50f), sw, StrokeCap.Round)
            }
        }
    }
}