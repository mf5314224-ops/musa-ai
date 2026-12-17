package com.musa.ai.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.AgentTaskEntry
import com.musa.ai.ui.home.AgentTaskStatus
import com.musa.ai.ui.home.AgentCouncilMessage
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.ChatHistoryEntry
import com.musa.ai.ui.home.CloudModelEntry
import com.musa.ai.ui.home.ConnectionEntry
import com.musa.ai.ui.home.DefaultCloudModels
import com.musa.ai.ui.home.DefaultConnections
import com.musa.ai.ui.home.DefaultDownloadableModels
import com.musa.ai.ui.home.DefaultExtensions
import com.musa.ai.ui.home.DownloadableModelEntry
import com.musa.ai.ui.home.ExtensionEntry
import com.musa.ai.ui.home.MemoryNoteEntry
import com.musa.ai.ui.home.ModelDownloadStatus
import com.musa.ai.ui.home.PhoneControlLevel
import com.musa.ai.ui.home.SettingsSection
import com.musa.ai.ui.home.ToolOption
import com.musa.ai.ui.theme.MusaPalette

private enum class SettingsRowIconType {
    SUBSCRIPTION,
    DOWNLOAD_MODEL,
    CLOUD_MODEL,
    PHONE_CONTROL,
    MEMORY,
    HISTORY,
    TASKS,
    TOOLS,
    CONNECTIONS,
    EXTENSIONS,
    APPEARANCE,
    VOICE,
    BELL,
    LANGUAGE
}

@Composable
fun MusaSettingsScreen(
    historyEntries: List<ChatHistoryEntry>,
    taskEntries: List<AgentTaskEntry>,
    toolOptions: List<ToolOption>,
    initialSection: SettingsSection = SettingsSection.OVERVIEW,
    onSelectHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onStopTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit = {},
    onToggleTool: (toolId: String, enabled: Boolean) -> Unit,
    onNewChat: () -> Unit,
    onBack: () -> Unit,
    profileDisplayName: String = SimpleArabicCopy.DRAWER_PROFILE_SUBTITLE,
    accountPlanLabel: String = SimpleArabicCopy.ACCOUNT_PLAN_FREE,
    downloadableModels: List<DownloadableModelEntry> = DefaultDownloadableModels,
    cloudModels: List<CloudModelEntry> = DefaultCloudModels,
    selectedCloudModelId: String = DefaultCloudModels.first().id,
    connections: List<ConnectionEntry> = DefaultConnections,
    extensions: List<ExtensionEntry> = DefaultExtensions,
    memoryEntries: List<MemoryNoteEntry> = emptyList(),
    isMemoryEnabled: Boolean = true,
    isPhoneControlEnabled: Boolean = true,
    phoneControlLevel: PhoneControlLevel = PhoneControlLevel.ASK_EVERY_STEP,
    appearanceMode: AppAppearanceMode = AppAppearanceMode.DARK,
    isVoiceRepliesEnabled: Boolean = true,
    isNotificationsEnabled: Boolean = true,
    onOpenSubscription: () -> Unit = {},
    onDownloadModel: (String) -> Unit = {},
    onCancelDownloadModel: (String) -> Unit = {},
    onActivateDownloadedModel: (String) -> Unit = {},
    onDeleteDownloadedModel: (String) -> Unit = {},
    onSelectCloudModel: (String) -> Unit = {},
    onSetCloudKey: (String, String) -> Unit = { _, _ -> },
    onTogglePhoneControl: (Boolean) -> Unit = {},
    onSelectPhoneControlLevel: (PhoneControlLevel) -> Unit = {},
    onToggleMemory: (Boolean) -> Unit = {},
    onDeleteMemory: (String) -> Unit = {},
    onClearMemory: () -> Unit = {},
    onToggleConnection: (connectionId: String, connected: Boolean) -> Unit = { _, _ -> },
    onToggleExtension: (extensionId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onSelectAppearanceMode: (AppAppearanceMode) -> Unit = {},
    onToggleVoiceReplies: (Boolean) -> Unit = {},
    onToggleNotifications: (Boolean) -> Unit = {},
    onOpenAccessibilitySettings: () -> Unit = {},
    councilMessages: List<AgentCouncilMessage> = emptyList(),
    isCouncilLoading: Boolean = false,
    councilSourceLabel: String = "لم يُختر ملف مجلس بعد",
    councilErrorMessage: String? = null,
    onRefreshCouncil: () -> Unit = {},
    onPickCouncilFile: () -> Unit = {},
    onSendCouncilMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var activeSection by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(activeSection) {
        if (activeSection == SettingsSection.AGENTS_COUNCIL) {
            onRefreshCouncil()
        }
    }

    BackHandler(enabled = activeSection != SettingsSection.OVERVIEW) {
        searchQuery = ""
        activeSection = SettingsSection.OVERVIEW
    }

    val handleTopBack: () -> Unit = {
        if (activeSection != SettingsSection.OVERVIEW) {
            searchQuery = ""
            activeSection = SettingsSection.OVERVIEW
        } else {
            onBack()
        }
    }

    val activeCloudTitle = cloudModels.firstOrNull { it.id == selectedCloudModelId }?.title
        ?: cloudModels.firstOrNull()?.title.orEmpty()

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0E1420),
                            MusaPalette.Background,
                            Color(0xFF090C11)
                        )
                    )
                )
                .testTag("musa-settings-screen")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                SettingsTopBar(
                    title = SimpleArabicCopy.settingsSectionLabel(activeSection),
                    onBack = handleTopBack,
                    onNewChat = onNewChat
                )

                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MusaPalette.GlassBorder
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    when (activeSection) {
                        SettingsSection.OVERVIEW -> UnifiedSettingsOverviewList(
                            query = searchQuery,
                            profileDisplayName = profileDisplayName,
                            accountPlanLabel = accountPlanLabel,
                            downloadedModelsCount = downloadableModels.count {
                                it.status == ModelDownloadStatus.DOWNLOADED
                            },
                            activeCloudModelTitle = activeCloudTitle,
                            isPhoneControlEnabled = isPhoneControlEnabled,
                            phoneControlLevel = phoneControlLevel,
                            memoryCount = memoryEntries.size,
                            historyCount = historyEntries.size,
                            tasksCount = taskEntries.size,
                            enabledToolsCount = toolOptions.count { it.isEnabled },
                            connectedConnectionsCount = connections.count { it.isConnected },
                            enabledExtensionsCount = extensions.count { it.isEnabled },
                            councilMessagesCount = councilMessages.size,
                            isMemoryEnabled = isMemoryEnabled,
                            appearanceMode = appearanceMode,
                            isVoiceRepliesEnabled = isVoiceRepliesEnabled,
                            isNotificationsEnabled = isNotificationsEnabled,
                            onOpenSubscription = onOpenSubscription,
                            onOpenSection = { section ->
                                searchQuery = ""
                                activeSection = section
                            },
                            onToggleMemory = onToggleMemory,
                            onSelectAppearanceMode = onSelectAppearanceMode,
                            onToggleVoiceReplies = onToggleVoiceReplies,
                            onToggleNotifications = onToggleNotifications
                        )

                        SettingsSection.DOWNLOADABLE_MODELS -> DownloadableModelsSectionList(
                            models = downloadableModels,
                            query = searchQuery,
                            onDownload = onDownloadModel,
                            onActivate = onActivateDownloadedModel,
                            onDelete = onDeleteDownloadedModel,
                            onCancelDownload = onCancelDownloadModel
                        )

                        SettingsSection.CLOUD_MODELS -> CloudModelsSectionList(
                            models = cloudModels,
                            selectedModelId = selectedCloudModelId,
                            query = searchQuery,
                            onSelect = onSelectCloudModel,
                            onSetKey = onSetCloudKey
                        )

                        SettingsSection.PHONE_CONTROL -> PhoneControlSectionList(
                            isPhoneControlEnabled = isPhoneControlEnabled,
                            selectedLevel = phoneControlLevel,
                            query = searchQuery,
                            onTogglePhoneControl = onTogglePhoneControl,
                            onSelectLevel = onSelectPhoneControlLevel,
                            onOpenAccessibilitySettings = onOpenAccessibilitySettings
                        )

                        SettingsSection.AGENTS_COUNCIL -> AgentCouncilSectionView(
                            messages = councilMessages,
                            sourceLabel = councilSourceLabel,
                            isLoading = isCouncilLoading,
                            errorMessage = councilErrorMessage,
                            searchQuery = searchQuery,
                            onRefresh = onRefreshCouncil,
                            onPickFile = onPickCouncilFile,
                            onSendDirective = onSendCouncilMessage
                        )

                        SettingsSection.MEMORY -> MemorySectionList(
                            entries = memoryEntries,
                            query = searchQuery,
                            isMemoryEnabled = isMemoryEnabled,
                            onToggleMemory = onToggleMemory,
                            onDeleteMemory = onDeleteMemory,
                            onClearAll = onClearMemory
                        )

                        SettingsSection.CONNECTIONS -> ConnectionsSectionList(
                            connections = connections,
                            query = searchQuery,
                            onToggleConnection = onToggleConnection
                        )

                        SettingsSection.EXTENSIONS -> ExtensionsSectionList(
                            extensions = extensions,
                            query = searchQuery,
                            onToggleExtension = onToggleExtension
                        )

                        SettingsSection.HISTORY -> HistorySectionList(
                            entries = historyEntries,
                            query = searchQuery,
                            onSelect = onSelectHistory,
                            onClearAll = onClearHistory
                        )

                        SettingsSection.TASKS -> TasksSectionList(
                            tasks = taskEntries,
                            query = searchQuery,
                            onStopTask = onStopTask,
                            onDeleteTask = onDeleteTask
                        )

                        SettingsSection.TOOLS -> ToolsSectionList(
                            tools = toolOptions,
                            query = searchQuery,
                            onToggleTool = onToggleTool
                        )
                    }
                }

                if (activeSection == SettingsSection.OVERVIEW) {
                    BottomSettingsSearchBar(
                        value = searchQuery,
                        onValueChange = { searchQuery = it }
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsTopBar(
    title: String,
    onBack: () -> Unit,
    onNewChat: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("musa-settings-top-bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onBack)
                    .testTag("musa-settings-back-btn"),
                shape = RoundedCornerShape(999.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(0.75.dp, MusaPalette.GlassBorder)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    BackArrowRtlIcon(
                        tint = MusaPalette.TextPrimary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = SimpleArabicCopy.BACK_LABEL,
                        style = MaterialTheme.typography.labelMedium,
                        color = MusaPalette.TextPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MusaPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

    }
}

@Composable
private fun UnifiedSettingsOverviewList(
    query: String,
    profileDisplayName: String,
    accountPlanLabel: String,
    downloadedModelsCount: Int,
    activeCloudModelTitle: String,
    isPhoneControlEnabled: Boolean,
    phoneControlLevel: PhoneControlLevel,
    memoryCount: Int,
    historyCount: Int,
    tasksCount: Int,
    enabledToolsCount: Int,
    connectedConnectionsCount: Int,
    enabledExtensionsCount: Int,
    councilMessagesCount: Int = 0,
    isMemoryEnabled: Boolean,
    appearanceMode: AppAppearanceMode,
    isVoiceRepliesEnabled: Boolean,
    isNotificationsEnabled: Boolean,
    onOpenSubscription: () -> Unit,
    onOpenSection: (SettingsSection) -> Unit,
    onToggleMemory: (Boolean) -> Unit,
    onSelectAppearanceMode: (AppAppearanceMode) -> Unit,
    onToggleVoiceReplies: (Boolean) -> Unit,
    onToggleNotifications: (Boolean) -> Unit
) {
    val q = query.trim().lowercase()
    fun matches(vararg fields: String): Boolean {
        if (q.isEmpty()) return true
        return fields.any { it.lowercase().contains(q) }
    }

    val showProfile = matches(SimpleArabicCopy.SETTINGS_GROUP_ACCOUNT, profileDisplayName, accountPlanLabel)
    val showSubscription = matches(
        SimpleArabicCopy.SETTINGS_GROUP_ACCOUNT,
        SimpleArabicCopy.SETTINGS_SUBSCRIPTION_TITLE,
        SimpleArabicCopy.SETTINGS_SUBSCRIPTION_SUBTITLE
    )

    val showDownloadableModels = matches(
        SimpleArabicCopy.SETTINGS_GROUP_MODELS,
        SimpleArabicCopy.SETTINGS_DOWNLOADABLE_MODELS_TITLE,
        SimpleArabicCopy.SETTINGS_DOWNLOADABLE_MODELS_SUBTITLE,
        "تحميل",
        "محلي"
    )
    val showCloudModels = matches(
        SimpleArabicCopy.SETTINGS_GROUP_MODELS,
        SimpleArabicCopy.SETTINGS_CLOUD_MODELS_TITLE,
        SimpleArabicCopy.SETTINGS_CLOUD_MODELS_SUBTITLE,
        activeCloudModelTitle
    )

    val phoneControlSummary = if (isPhoneControlEnabled) {
        SimpleArabicCopy.phoneControlLevelTitle(phoneControlLevel)
    } else {
        SimpleArabicCopy.TOOL_DISABLED_LABEL
    }
    val showPhoneControl = matches(
        SimpleArabicCopy.SETTINGS_GROUP_PHONE_CONTROL,
        SimpleArabicCopy.SETTINGS_PHONE_CONTROL_TITLE,
        SimpleArabicCopy.SETTINGS_PHONE_CONTROL_SUBTITLE,
        SimpleArabicCopy.SETTINGS_CONTROL_LEVEL_TITLE,
        phoneControlSummary
    )

    val showMemoryToggle = matches(
        SimpleArabicCopy.SETTINGS_GROUP_MEMORY_AND_DATA,
        SimpleArabicCopy.SETTINGS_MEMORY_TITLE,
        SimpleArabicCopy.SETTINGS_MEMORY_SUBTITLE
    )
    val showMemoryManage = matches(
        SimpleArabicCopy.SETTINGS_MEMORY_TITLE,
        SimpleArabicCopy.SETTINGS_MEMORY_MANAGE
    )
    val showHistory = matches(
        SimpleArabicCopy.SETTINGS_GROUP_MEMORY_AND_DATA,
        SimpleArabicCopy.SETTINGS_TAB_HISTORY,
        SimpleArabicCopy.SETTINGS_HISTORY_SUBTITLE
    )

    val showTasks = matches(
        SimpleArabicCopy.SETTINGS_GROUP_WORKSPACE,
        SimpleArabicCopy.SETTINGS_TAB_TASKS,
        SimpleArabicCopy.SETTINGS_TASKS_SUBTITLE,
        SimpleArabicCopy.AGENT_MODE_LABEL
    )
    val showTools = matches(
        SimpleArabicCopy.SETTINGS_GROUP_WORKSPACE,
        SimpleArabicCopy.SETTINGS_TAB_TOOLS,
        SimpleArabicCopy.SETTINGS_TOOLS_SUBTITLE
    )
    val showCouncil = matches(
        SimpleArabicCopy.SETTINGS_GROUP_WORKSPACE,
        SimpleArabicCopy.SETTINGS_COUNCIL_TITLE,
        SimpleArabicCopy.SETTINGS_COUNCIL_SUBTITLE,
        "دردشة الوكلاء",
        "مجلس"
    )

    val showConnections = matches(
        SimpleArabicCopy.SETTINGS_GROUP_CONNECTIONS_AND_ADDONS,
        SimpleArabicCopy.SETTINGS_CONNECTIONS_TITLE,
        SimpleArabicCopy.SETTINGS_CONNECTIONS_SUBTITLE
    )
    val showExtensions = matches(
        SimpleArabicCopy.SETTINGS_GROUP_CONNECTIONS_AND_ADDONS,
        SimpleArabicCopy.SETTINGS_EXTENSIONS_TITLE,
        SimpleArabicCopy.SETTINGS_EXTENSIONS_SUBTITLE
    )

    val showAppearance = matches(
        SimpleArabicCopy.SETTINGS_GROUP_PREFERENCES,
        SimpleArabicCopy.SETTINGS_APPEARANCE_TITLE,
        SimpleArabicCopy.SETTINGS_APPEARANCE_SUBTITLE,
        SimpleArabicCopy.appearanceModeLabel(appearanceMode)
    )
    val showVoice = matches(
        SimpleArabicCopy.SETTINGS_GROUP_PREFERENCES,
        SimpleArabicCopy.SETTINGS_VOICE_TITLE,
        SimpleArabicCopy.SETTINGS_VOICE_SUBTITLE
    )
    val showNotifications = matches(
        SimpleArabicCopy.SETTINGS_GROUP_PREFERENCES,
        SimpleArabicCopy.SETTINGS_NOTIFICATIONS_TITLE,
        SimpleArabicCopy.SETTINGS_NOTIFICATIONS_SUBTITLE
    )
    val showLanguage = matches(
        SimpleArabicCopy.SETTINGS_GROUP_PREFERENCES,
        SimpleArabicCopy.SETTINGS_LANGUAGE_TITLE,
        SimpleArabicCopy.SETTINGS_LANGUAGE_VALUE
    )

    val hasAnyAccount = showProfile || showSubscription
    val hasAnyModels = showDownloadableModels || showCloudModels
    val hasAnyPhoneControl = showPhoneControl
    val hasAnyMemoryOrHistory = showMemoryToggle || showMemoryManage || showHistory
    val hasAnyWorkspace = showTasks || showTools || showCouncil
    val hasAnyConnectionsOrAddons = showConnections || showExtensions
    val hasAnyPreferences = showAppearance || showVoice || showNotifications || showLanguage

    if (
        !hasAnyAccount &&
        !hasAnyModels &&
        !hasAnyPhoneControl &&
        !hasAnyMemoryOrHistory &&
        !hasAnyWorkspace &&
        !hasAnyConnectionsOrAddons &&
        !hasAnyPreferences
    ) {
        EmptySettingsState(
            title = SimpleArabicCopy.SETTINGS_SEARCH_EMPTY,
            subtitle = SimpleArabicCopy.SETTINGS_SEARCH_PLACEHOLDER,
            tag = "musa-settings-search-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-settings-overview-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1) الحساب
        if (hasAnyAccount) {
            item(key = "group_account") {
                SettingsGroupCard(title = SimpleArabicCopy.SETTINGS_GROUP_ACCOUNT) {
                    if (showProfile) {
                        AccountHeaderRow(
                            displayName = profileDisplayName,
                            planLabel = accountPlanLabel
                        )
                    }
                    if (showProfile && showSubscription) {
                        SettingsRowDivider()
                    }
                    if (showSubscription) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.SUBSCRIPTION,
                            title = SimpleArabicCopy.SETTINGS_SUBSCRIPTION_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_SUBSCRIPTION_SUBTITLE,
                            trailingText = accountPlanLabel,
                            onClick = onOpenSubscription,
                            tag = "musa-settings-row-subscription"
                        )
                    }
                }
            }
        }

        // 2) النماذج (المحمّلة على الهاتف + النماذج السحابية)
        if (hasAnyModels) {
            item(key = "group_models") {
                SettingsGroupCard(title = SimpleArabicCopy.SETTINGS_GROUP_MODELS) {
                    if (showDownloadableModels) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.DOWNLOAD_MODEL,
                            title = SimpleArabicCopy.SETTINGS_DOWNLOADABLE_MODELS_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_DOWNLOADABLE_MODELS_SUBTITLE,
                            trailingBadgeCount = downloadedModelsCount,
                            onClick = { onOpenSection(SettingsSection.DOWNLOADABLE_MODELS) },
                            tag = "musa-settings-row-downloadable-models"
                        )
                    }
                    if (showDownloadableModels && showCloudModels) {
                        SettingsRowDivider()
                    }
                    if (showCloudModels) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.CLOUD_MODEL,
                            title = SimpleArabicCopy.SETTINGS_CLOUD_MODELS_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_CLOUD_MODELS_SUBTITLE,
                            trailingText = activeCloudModelTitle.ifBlank { null },
                            onClick = { onOpenSection(SettingsSection.CLOUD_MODELS) },
                            tag = "musa-settings-row-cloud-models"
                        )
                    }
                }
            }
        }

        // 3) التحكم بالهاتف ومستوى التحكم
        if (hasAnyPhoneControl) {
            item(key = "group_phone_control") {
                SettingsGroupCard(title = SimpleArabicCopy.SETTINGS_GROUP_PHONE_CONTROL) {
                    SettingsNavigationRow(
                        icon = SettingsRowIconType.PHONE_CONTROL,
                        title = SimpleArabicCopy.SETTINGS_PHONE_CONTROL_TITLE,
                        subtitle = SimpleArabicCopy.SETTINGS_PHONE_CONTROL_SUBTITLE,
                        trailingText = phoneControlSummary,
                        onClick = { onOpenSection(SettingsSection.PHONE_CONTROL) },
                        tag = "musa-settings-row-phone-control"
                    )
                }
            }
        }

        // 4) الذاكرة والسجل
        if (hasAnyMemoryOrHistory) {
            item(key = "group_memory_history") {
                SettingsGroupCard(title = SimpleArabicCopy.SETTINGS_GROUP_MEMORY_AND_DATA) {
                    if (showMemoryToggle) {
                        SettingsToggleRow(
                            icon = SettingsRowIconType.MEMORY,
                            title = SimpleArabicCopy.SETTINGS_MEMORY_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_MEMORY_SUBTITLE,
                            checked = isMemoryEnabled,
                            onCheckedChange = onToggleMemory,
                            tag = "musa-settings-row-memory-toggle"
                        )
                    }
                    if (showMemoryToggle && showMemoryManage) {
                        SettingsRowDivider()
                    }
                    if (showMemoryManage) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.MEMORY,
                            title = SimpleArabicCopy.SETTINGS_MEMORY_MANAGE,
                            subtitle = null,
                            trailingBadgeCount = memoryCount,
                            onClick = { onOpenSection(SettingsSection.MEMORY) },
                            tag = "musa-settings-row-memory-manage"
                        )
                    }
                    if ((showMemoryToggle || showMemoryManage) && showHistory) {
                        SettingsRowDivider()
                    }
                    if (showHistory) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.HISTORY,
                            title = SimpleArabicCopy.SETTINGS_TAB_HISTORY,
                            subtitle = SimpleArabicCopy.SETTINGS_HISTORY_SUBTITLE,
                            trailingBadgeCount = historyCount,
                            onClick = { onOpenSection(SettingsSection.HISTORY) },
                            tag = "musa-settings-row-history"
                        )
                    }
                }
            }
        }

        // 5) المهام والأدوات
        if (hasAnyWorkspace) {
            item(key = "group_workspace") {
                SettingsGroupCard(title = SimpleArabicCopy.SETTINGS_GROUP_WORKSPACE) {
                    if (showTasks) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.TASKS,
                            title = SimpleArabicCopy.SETTINGS_TAB_TASKS,
                            subtitle = SimpleArabicCopy.SETTINGS_TASKS_SUBTITLE,
                            trailingBadgeCount = tasksCount,
                            onClick = { onOpenSection(SettingsSection.TASKS) },
                            tag = "musa-settings-row-tasks"
                        )
                    }
                    if (showTasks && showTools) {
                        SettingsRowDivider()
                    }
                    if (showTools) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.TOOLS,
                            title = SimpleArabicCopy.SETTINGS_TAB_TOOLS,
                            subtitle = SimpleArabicCopy.SETTINGS_TOOLS_SUBTITLE,
                            trailingBadgeCount = enabledToolsCount,
                            onClick = { onOpenSection(SettingsSection.TOOLS) },
                            tag = "musa-settings-row-tools"
                        )
                    }
                    if (showCouncil) {
                        if (showTasks || showTools) SettingsRowDivider()
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.CONNECTIONS,
                            title = SimpleArabicCopy.SETTINGS_COUNCIL_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_COUNCIL_SUBTITLE,
                            trailingBadgeCount = councilMessagesCount,
                            onClick = { onOpenSection(SettingsSection.AGENTS_COUNCIL) },
                            tag = "musa-settings-row-agents-council"
                        )
                    }
                }
            }
        }

        // 6) الوصلات والإضافات
        if (hasAnyConnectionsOrAddons) {
            item(key = "group_connections_addons") {
                SettingsGroupCard(title = SimpleArabicCopy.SETTINGS_GROUP_CONNECTIONS_AND_ADDONS) {
                    if (showConnections) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.CONNECTIONS,
                            title = SimpleArabicCopy.SETTINGS_CONNECTIONS_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_CONNECTIONS_SUBTITLE,
                            trailingBadgeCount = connectedConnectionsCount,
                            onClick = { onOpenSection(SettingsSection.CONNECTIONS) },
                            tag = "musa-settings-row-connections"
                        )
                    }
                    if (showConnections && showExtensions) {
                        SettingsRowDivider()
                    }
                    if (showExtensions) {
                        SettingsNavigationRow(
                            icon = SettingsRowIconType.EXTENSIONS,
                            title = SimpleArabicCopy.SETTINGS_EXTENSIONS_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_EXTENSIONS_SUBTITLE,
                            trailingBadgeCount = enabledExtensionsCount,
                            onClick = { onOpenSection(SettingsSection.EXTENSIONS) },
                            tag = "musa-settings-row-extensions"
                        )
                    }
                }
            }
        }

        // 7) مظهر التطبيق والتفضيلات
        if (hasAnyPreferences) {
            item(key = "group_preferences") {
                SettingsGroupCard(title = SimpleArabicCopy.SETTINGS_GROUP_PREFERENCES) {
                    var needsDivider = false

                    if (showAppearance) {
                        AppearanceModeRow(
                            selectedMode = appearanceMode,
                            onSelectMode = onSelectAppearanceMode
                        )
                        needsDivider = true
                    }
                    if (showVoice) {
                        if (needsDivider) SettingsRowDivider()
                        SettingsToggleRow(
                            icon = SettingsRowIconType.VOICE,
                            title = SimpleArabicCopy.SETTINGS_VOICE_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_VOICE_SUBTITLE,
                            checked = isVoiceRepliesEnabled,
                            onCheckedChange = onToggleVoiceReplies,
                            tag = "musa-settings-row-voice"
                        )
                        needsDivider = true
                    }
                    if (showNotifications) {
                        if (needsDivider) SettingsRowDivider()
                        SettingsToggleRow(
                            icon = SettingsRowIconType.BELL,
                            title = SimpleArabicCopy.SETTINGS_NOTIFICATIONS_TITLE,
                            subtitle = SimpleArabicCopy.SETTINGS_NOTIFICATIONS_SUBTITLE,
                            checked = isNotificationsEnabled,
                            onCheckedChange = onToggleNotifications,
                            tag = "musa-settings-row-notifications"
                        )
                        needsDivider = true
                    }
                    if (showLanguage) {
                        if (needsDivider) SettingsRowDivider()
                        SettingsInfoRow(
                            icon = SettingsRowIconType.LANGUAGE,
                            title = SimpleArabicCopy.SETTINGS_LANGUAGE_TITLE,
                            value = SimpleArabicCopy.SETTINGS_LANGUAGE_VALUE,
                            tag = "musa-settings-row-language"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AppearanceModeRow(
    selectedMode: AppAppearanceMode,
    onSelectMode: (AppAppearanceMode) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("musa-settings-row-appearance")
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SettingsRowIcon(
                type = SettingsRowIconType.APPEARANCE,
                tint = MusaPalette.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = SimpleArabicCopy.SETTINGS_APPEARANCE_TITLE,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MusaPalette.TextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = SimpleArabicCopy.SETTINGS_APPEARANCE_SUBTITLE,
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaPalette.TextSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppAppearanceMode.entries.forEach { mode ->
                val isSelected = mode == selectedMode
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectMode(mode) }
                        .testTag("musa-appearance-${mode.name.lowercase()}"),
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MusaPalette.Accent else MusaPalette.SurfaceElevated,
                    border = BorderStroke(
                        width = 0.75.dp,
                        color = if (isSelected) MusaPalette.Accent else MusaPalette.GlassBorder
                    )
                ) {
                    Text(
                        text = SimpleArabicCopy.appearanceModeLabel(mode),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) Color.White else MusaPalette.TextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    )
                }
            }
        }
    }
}

/* --- الأقسام الفرعية الجديدة: النماذج المحمّلة، النماذج السحابية، التحكم بالهاتف، الوصلات، الإضافات --- */

@Composable
private fun DownloadableModelsSectionList(
    models: List<DownloadableModelEntry>,
    query: String,
    onDownload: (String) -> Unit,
    onActivate: (String) -> Unit,
    onDelete: (String) -> Unit,
    onCancelDownload: (String) -> Unit = {}
) {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) {
        models
    } else {
        models.filter {
            it.title.lowercase().contains(q) ||
                it.description.lowercase().contains(q) ||
                it.sizeLabel.lowercase().contains(q)
        }
    }

    if (filtered.isEmpty()) {
        EmptySettingsState(
            title = if (q.isEmpty()) {
                SimpleArabicCopy.DOWNLOADABLE_MODELS_EMPTY_TITLE
            } else {
                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
            },
            subtitle = SimpleArabicCopy.DOWNLOADABLE_MODELS_EMPTY_SUBTITLE,
            tag = "musa-downloadable-models-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-downloadable-models-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items = filtered, key = { it.id }) { model ->
            val statusTint = when (model.status) {
                ModelDownloadStatus.DOWNLOADED -> MusaPalette.SafeGreen
                ModelDownloadStatus.DOWNLOADING -> MusaPalette.Accent
                ModelDownloadStatus.NOT_DOWNLOADED -> MusaPalette.TextMuted
                ModelDownloadStatus.PAUSED -> MusaPalette.Accent
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("musa-downloadable-model-${model.id}"),
                shape = RoundedCornerShape(16.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (model.isActive) MusaPalette.Accent.copy(alpha = 0.55f) else MusaPalette.GlassBorder
                )
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = SimpleArabicCopy.cleanUserSummary(model.title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MusaPalette.TextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            label = if (model.isActive) {
                                SimpleArabicCopy.MODEL_STATUS_ACTIVE
                            } else {
                                SimpleArabicCopy.modelDownloadStatusLabel(model.status)
                            },
                            tint = if (model.isActive) MusaPalette.Accent else statusTint
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = SimpleArabicCopy.cleanUserSummary(model.description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MusaPalette.TextSecondary
                    )

                    if (model.status == ModelDownloadStatus.DOWNLOADING) {
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { (model.downloadProgressPercent.coerceIn(0, 100)) / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = MusaPalette.Accent,
                            trackColor = MusaPalette.SurfaceElevated
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = model.sizeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MusaPalette.TextMuted
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            when (model.status) {
                                ModelDownloadStatus.NOT_DOWNLOADED -> {
                                    ActionChip(
                                        label = SimpleArabicCopy.MODEL_ACTION_DOWNLOAD,
                                        background = MusaPalette.Accent,
                                        contentColor = Color.White,
                                        onClick = { onDownload(model.id) },
                                        tag = "musa-download-model-btn-${model.id}"
                                    )
                                }

                                ModelDownloadStatus.DOWNLOADING -> {
                                    Text(
                                        text = "${model.downloadProgressPercent}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MusaPalette.Accent
                                    )
                                    ActionChip(
                                        label = "إيقاف مؤقت",
                                        background = MusaPalette.AccentSoft,
                                        contentColor = MusaPalette.Accent,
                                        onClick = { onCancelDownload(model.id) },
                                        tag = "musa-pause-model-btn-${model.id}"
                                    )
                                    ActionChip(
                                        label = "إلغاء",
                                        background = MusaPalette.DangerRed.copy(alpha = 0.14f),
                                        contentColor = MusaPalette.DangerRed,
                                        onClick = { onCancelDownload(model.id) },
                                        tag = "musa-cancel-model-btn-${model.id}"
                                    )
                                }

                                ModelDownloadStatus.PAUSED -> {
                                    ActionChip(
                                        label = "استئناف",
                                        background = MusaPalette.Accent,
                                        contentColor = Color.White,
                                        onClick = { onDownload(model.id) },
                                        tag = "musa-resume-model-btn-${model.id}"
                                    )
                                }

                                ModelDownloadStatus.DOWNLOADED -> {
                                    if (!model.isActive) {
                                        ActionChip(
                                            label = SimpleArabicCopy.MODEL_ACTION_USE,
                                            background = MusaPalette.AccentSoft,
                                            contentColor = MusaPalette.Accent,
                                            onClick = { onActivate(model.id) },
                                            tag = "musa-use-model-btn-${model.id}"
                                        )
                                    }
                                    ActionChip(
                                        label = SimpleArabicCopy.MODEL_ACTION_DELETE,
                                        background = MusaPalette.DangerRed.copy(alpha = 0.14f),
                                        contentColor = MusaPalette.DangerRed,
                                        onClick = { onDelete(model.id) },
                                        tag = "musa-delete-model-btn-${model.id}"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudModelsSectionList(
    models: List<CloudModelEntry>,
    selectedModelId: String,
    query: String,
    onSelect: (String) -> Unit,
    onSetKey: (String, String) -> Unit = { _, _ -> }
) {
    var keyTarget by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<CloudModelEntry?>(null)
    }
    var keyText by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf("")
    }
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) {
        models
    } else {
        models.filter {
            it.title.lowercase().contains(q) ||
                it.description.lowercase().contains(q) ||
                it.speedLabel.lowercase().contains(q)
        }
    }

    if (filtered.isEmpty()) {
        EmptySettingsState(
            title = if (q.isEmpty()) {
                SimpleArabicCopy.CLOUD_MODELS_EMPTY_TITLE
            } else {
                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
            },
            subtitle = SimpleArabicCopy.CLOUD_MODELS_EMPTY_SUBTITLE,
            tag = "musa-cloud-models-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-cloud-models-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items = filtered, key = { it.id }) { model ->
            val isSelected = model.id == selectedModelId
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onSelect(model.id) }
                    .testTag("musa-cloud-model-${model.id}"),
                shape = RoundedCornerShape(16.dp),
                color = if (isSelected) MusaPalette.AccentSoft else MusaPalette.GlassSurface,
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (isSelected) MusaPalette.Accent else MusaPalette.GlassBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = SimpleArabicCopy.cleanUserSummary(model.title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MusaPalette.TextPrimary
                            )
                            StatusPill(
                                label = model.speedLabel,
                                tint = MusaPalette.TextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = SimpleArabicCopy.cleanUserSummary(model.description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MusaPalette.TextSecondary
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        StatusPill(
                            label = if (model.hasKey) "جاهز • " + model.maskedKey else "محتاج مفتاح",
                            tint = if (model.hasKey) MusaPalette.SafeGreen else MusaPalette.DangerRed
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ActionChip(
                                label = if (model.hasKey) "تغيير المفتاح" else "إضافة مفتاح",
                                background = MusaPalette.AccentSoft,
                                contentColor = MusaPalette.Accent,
                                onClick = { keyTarget = model; keyText = "" },
                                tag = "musa-cloud-key-btn-${model.id}"
                            )
                            if (model.hasKey) {
                                ActionChip(
                                    label = "حذف المفتاح",
                                    background = MusaPalette.DangerRed.copy(alpha = 0.14f),
                                    contentColor = MusaPalette.DangerRed,
                                    onClick = { onSetKey(model.id, "") },
                                    tag = "musa-cloud-key-del-${model.id}"
                                )
                            }
                        }
                        if (isSelected) {
                            Spacer(modifier = Modifier.height(6.dp))
                            StatusPill(
                                label = SimpleArabicCopy.MODEL_SELECTED_BADGE,
                                tint = MusaPalette.Accent
                            )
                        }
                    }
                }
            }
        }
    }
    keyTarget?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { keyTarget = null },
            title = { Text("مفتاح " + target.speedLabel) },
            text = {
                Column {
                    Text(
                        text = if (target.hasKey) "المفتاح الحالي: " + target.maskedKey else "لا يوجد مفتاح محفوظ.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = keyText,
                        onValueChange = { keyText = it },
                        singleLine = true,
                        label = { Text("المفتاح الجديد") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    if (keyText.isNotBlank()) onSetKey(target.id, keyText.trim())
                    keyTarget = null; keyText = ""
                }) { Text("حفظ") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { keyTarget = null; keyText = "" }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun PhoneControlSectionList(
    isPhoneControlEnabled: Boolean,
    selectedLevel: PhoneControlLevel,
    query: String,
    onTogglePhoneControl: (Boolean) -> Unit,
    onSelectLevel: (PhoneControlLevel) -> Unit,
    onOpenAccessibilitySettings: () -> Unit = {}
) {
    val q = query.trim().lowercase()
    val levels = PhoneControlLevel.entries.filter { level ->
        q.isEmpty() ||
            SimpleArabicCopy.phoneControlLevelTitle(level).lowercase().contains(q) ||
            SimpleArabicCopy.phoneControlLevelDescription(level).lowercase().contains(q)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-phone-control-screen"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "phone_control_master_toggle") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
            ) {
                SettingsToggleRow(
                    icon = SettingsRowIconType.PHONE_CONTROL,
                    title = SimpleArabicCopy.SETTINGS_PHONE_CONTROL_TOGGLE_TITLE,
                    subtitle = SimpleArabicCopy.SETTINGS_PHONE_CONTROL_TOGGLE_SUBTITLE,
                    checked = isPhoneControlEnabled,
                    onCheckedChange = onTogglePhoneControl,
                    tag = "musa-phone-control-toggle"
                )
            }
        }


        item(key = "phone_control_permissions") {
            val context = LocalContext.current
            fun openSettings(action: String) {
                runCatching {
                    val intent = android.content.Intent(action).apply {
                        if (action == android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                            putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                        } else {
                            data = android.net.Uri.parse("package:" + context.packageName)
                        }
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }
            }
            val rows = listOf(
                Triple("النافذة العائمة", "السماح لموسى بالظهور فوق التطبيقات الأخرى.", android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
                Triple("الإشعارات", "السماح لموسى بإرسال الإشعارات والتنبيهات.", android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                Triple("الميكروفون", "السماح لموسى باستخدام الميكروفون للمحادثة الصوتية.", android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
                Triple("البطارية", "السماح لموسى بالعمل في الخلفية دون توقف.", android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.forEach { (title, subtitle, action) ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .clickable { openSettings(action) },
                        shape = RoundedCornerShape(16.dp),
                        color = MusaPalette.GlassSurface,
                        border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                            Text(title, style = MaterialTheme.typography.titleSmall, color = MusaPalette.TextPrimary)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MusaPalette.TextSecondary)
                        }
                    }
                }
            }
        }

        item(key = "phone_control_level_header") {
            Column(modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(
                    text = SimpleArabicCopy.SETTINGS_CONTROL_LEVEL_TITLE,
                    style = MaterialTheme.typography.titleSmall,
                    color = MusaPalette.TextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = SimpleArabicCopy.SETTINGS_CONTROL_LEVEL_SUBTITLE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MusaPalette.TextSecondary
                )
            }
        }

        if (levels.isEmpty()) {
            item(key = "phone_control_search_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 36.dp)
                ) {
                    EmptySettingsState(
                        title = SimpleArabicCopy.SETTINGS_SEARCH_EMPTY,
                        subtitle = SimpleArabicCopy.SETTINGS_CONTROL_LEVEL_SUBTITLE,
                        tag = "musa-phone-control-empty"
                    )
                }
            }
        } else {
            items(items = levels, key = { it.name }) { level ->
                val isSelected = isPhoneControlEnabled && level == selectedLevel
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(enabled = isPhoneControlEnabled) { onSelectLevel(level) }
                        .testTag("musa-phone-control-level-${level.name.lowercase()}"),
                    shape = RoundedCornerShape(16.dp),
                    color = if (isSelected) MusaPalette.AccentSoft else MusaPalette.GlassSurface,
                    border = BorderStroke(
                        width = 0.75.dp,
                        color = if (isSelected) MusaPalette.Accent else MusaPalette.GlassBorder
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = SimpleArabicCopy.phoneControlLevelTitle(level),
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isPhoneControlEnabled) {
                                    MusaPalette.TextPrimary
                                } else {
                                    MusaPalette.TextMuted
                                }
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = SimpleArabicCopy.phoneControlLevelDescription(level),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isPhoneControlEnabled) {
                                    MusaPalette.TextSecondary
                                } else {
                                    MusaPalette.TextMuted
                                }
                            )
                        }
                        if (isSelected) {
                            Spacer(modifier = Modifier.width(8.dp))
                            StatusPill(
                                label = SimpleArabicCopy.MODEL_SELECTED_BADGE,
                                tint = MusaPalette.Accent
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionsSectionList(
    connections: List<ConnectionEntry>,
    query: String,
    onToggleConnection: (connectionId: String, connected: Boolean) -> Unit
) {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) {
        connections
    } else {
        connections.filter {
            it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
        }
    }

    if (filtered.isEmpty()) {
        EmptySettingsState(
            title = if (q.isEmpty()) {
                SimpleArabicCopy.CONNECTIONS_EMPTY_TITLE
            } else {
                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
            },
            subtitle = SimpleArabicCopy.CONNECTIONS_EMPTY_SUBTITLE,
            tag = "musa-connections-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-connections-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items = filtered, key = { it.id }) { item ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("musa-connection-item-${item.id}"),
                shape = RoundedCornerShape(16.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(
                    width = 0.5.dp,
                    color = if (item.isConnected) MusaPalette.SafeGreen.copy(alpha = 0.4f) else MusaPalette.GlassBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = SimpleArabicCopy.cleanUserSummary(item.title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MusaPalette.TextPrimary
                            )
                            StatusPill(
                                label = if (item.isConnected) {
                                    SimpleArabicCopy.CONNECTION_CONNECTED_LABEL
                                } else {
                                    SimpleArabicCopy.CONNECTION_DISCONNECTED_LABEL
                                },
                                tint = if (item.isConnected) MusaPalette.SafeGreen else MusaPalette.TextMuted
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = SimpleArabicCopy.cleanUserSummary(item.description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MusaPalette.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    ActionChip(
                        label = if (item.isConnected) {
                            SimpleArabicCopy.CONNECTION_DISCONNECT_ACTION
                        } else {
                            SimpleArabicCopy.CONNECTION_CONNECT_ACTION
                        },
                        background = if (item.isConnected) {
                            MusaPalette.DangerRed.copy(alpha = 0.14f)
                        } else {
                            MusaPalette.Accent
                        },
                        contentColor = if (item.isConnected) MusaPalette.DangerRed else Color.White,
                        onClick = { onToggleConnection(item.id, !item.isConnected) },
                        tag = "musa-connection-btn-${item.id}"
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionsSectionList(
    extensions: List<ExtensionEntry>,
    query: String,
    onToggleExtension: (extensionId: String, enabled: Boolean) -> Unit
) {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) {
        extensions
    } else {
        extensions.filter {
            it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
        }
    }

    if (filtered.isEmpty()) {
        EmptySettingsState(
            title = if (q.isEmpty()) {
                SimpleArabicCopy.EXTENSIONS_EMPTY_TITLE
            } else {
                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
            },
            subtitle = SimpleArabicCopy.EXTENSIONS_EMPTY_SUBTITLE,
            tag = "musa-extensions-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-extensions-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(items = filtered, key = { it.id }) { ext ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onToggleExtension(ext.id, !ext.isEnabled) }
                    .testTag("musa-extension-item-${ext.id}"),
                shape = RoundedCornerShape(16.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(
                    width = 0.5.dp,
                    color = if (ext.isEnabled) MusaPalette.Accent.copy(alpha = 0.35f) else MusaPalette.GlassBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = SimpleArabicCopy.cleanUserSummary(ext.title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MusaPalette.TextPrimary
                            )
                            StatusPill(
                                label = if (ext.isEnabled) {
                                    SimpleArabicCopy.TOOL_ENABLED_LABEL
                                } else {
                                    SimpleArabicCopy.TOOL_DISABLED_LABEL
                                },
                                tint = if (ext.isEnabled) MusaPalette.SafeGreen else MusaPalette.TextMuted
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = SimpleArabicCopy.cleanUserSummary(ext.description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MusaPalette.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Switch(
                        checked = ext.isEnabled,
                        onCheckedChange = { enabled -> onToggleExtension(ext.id, enabled) },
                        modifier = Modifier.testTag("musa-extension-toggle-${ext.id}"),
                        colors = musaSwitchColors()
                    )
                }
            }
        }
    }
}

/* --- الأقسام الفرعية: الذاكرة، السجل، المهام، الأدوات --- */

@Composable
private fun MemorySectionList(
    entries: List<MemoryNoteEntry>,
    query: String,
    isMemoryEnabled: Boolean,
    onToggleMemory: (Boolean) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onClearAll: () -> Unit
) {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) entries else entries.filter { it.content.lowercase().contains(q) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-memory-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "memory_master_toggle") {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
            ) {
                SettingsToggleRow(
                    icon = SettingsRowIconType.MEMORY,
                    title = SimpleArabicCopy.SETTINGS_MEMORY_TITLE,
                    subtitle = SimpleArabicCopy.SETTINGS_MEMORY_SUBTITLE,
                    checked = isMemoryEnabled,
                    onCheckedChange = onToggleMemory,
                    tag = "musa-memory-section-toggle"
                )
            }
        }

        if (filtered.isEmpty()) {
            item(key = "memory_empty_item") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 48.dp)
                ) {
                    EmptySettingsState(
                        title = if (q.isEmpty()) {
                            SimpleArabicCopy.MEMORY_EMPTY_TITLE
                        } else {
                            SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
                        },
                        subtitle = SimpleArabicCopy.MEMORY_EMPTY_SUBTITLE,
                        tag = "musa-memory-empty"
                    )
                }
            }
        } else {
            item(key = "memory_actions_row") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Text(
                        text = SimpleArabicCopy.MEMORY_CLEAR_ACTION,
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaPalette.DangerRed,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onClearAll)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("musa-clear-memory-btn")
                    )
                }
            }

            items(items = filtered, key = { it.id }) { note ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("musa-memory-item-${note.id}"),
                    shape = RoundedCornerShape(14.dp),
                    color = MusaPalette.GlassSurface,
                    border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = SimpleArabicCopy.cleanUserSummary(note.content),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MusaPalette.TextPrimary
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = note.timeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MusaPalette.TextMuted
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = SimpleArabicCopy.MEMORY_DELETE_ACTION,
                            style = MaterialTheme.typography.labelSmall,
                            color = MusaPalette.DangerRed,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onDeleteMemory(note.id) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .testTag("musa-delete-memory-${note.id}")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HistorySectionList(
    entries: List<ChatHistoryEntry>,
    query: String,
    onSelect: (String) -> Unit,
    onClearAll: () -> Unit
) {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) {
        entries
    } else {
        entries.filter {
            it.title.lowercase().contains(q) || it.lastMessagePreview.lowercase().contains(q)
        }
    }

    if (filtered.isEmpty()) {
        EmptySettingsState(
            title = if (q.isEmpty()) {
                SimpleArabicCopy.HISTORY_EMPTY_TITLE
            } else {
                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
            },
            subtitle = SimpleArabicCopy.HISTORY_EMPTY_SUBTITLE,
            tag = "musa-history-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-history-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "history_actions_row") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = SimpleArabicCopy.SETTINGS_TAB_HISTORY,
                    style = MaterialTheme.typography.labelMedium,
                    color = MusaPalette.TextMuted
                )
                Text(
                    text = SimpleArabicCopy.HISTORY_CLEAR_ACTION,
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaPalette.DangerRed,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClearAll)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("musa-clear-history-btn")
                )
            }
        }

        items(items = filtered, key = { it.id }) { entry ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelect(entry.id) }
                    .testTag("musa-history-item-${entry.id}"),
                shape = RoundedCornerShape(14.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = SimpleArabicCopy.cleanUserSummary(entry.title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MusaPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = entry.timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MusaPalette.TextMuted
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = SimpleArabicCopy.cleanUserSummary(entry.lastMessagePreview),
                        style = MaterialTheme.typography.bodySmall,
                        color = MusaPalette.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TasksSectionList(
    tasks: List<AgentTaskEntry>,
    query: String,
    onStopTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit = {}
) {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) tasks else tasks.filter { it.title.lowercase().contains(q) }

    if (filtered.isEmpty()) {
        EmptySettingsState(
            title = if (q.isEmpty()) {
                SimpleArabicCopy.TASKS_EMPTY_TITLE
            } else {
                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
            },
            subtitle = SimpleArabicCopy.TASKS_EMPTY_SUBTITLE,
            tag = "musa-tasks-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-tasks-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items = filtered, key = { it.id }) { task ->
            val statusColor = when (task.status) {
                AgentTaskStatus.RUNNING -> MusaPalette.Accent
                AgentTaskStatus.WAITING_APPROVAL -> MusaPalette.WarningAmber
                AgentTaskStatus.COMPLETED -> MusaPalette.SafeGreen
                AgentTaskStatus.CANCELLED -> MusaPalette.TextMuted
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("musa-task-item-${task.id}"),
                shape = RoundedCornerShape(14.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = SimpleArabicCopy.cleanUserSummary(task.title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MusaPalette.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            label = SimpleArabicCopy.taskStatusLabel(task.status),
                            tint = statusColor
                        )
                    }

                    Spacer(modifier = Modifier.height(7.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = task.timeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MusaPalette.TextMuted
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (task.status == AgentTaskStatus.RUNNING || task.status == AgentTaskStatus.WAITING_APPROVAL) {
                                ActionChip(
                                    label = SimpleArabicCopy.TASK_STOP_ACTION,
                                    background = MusaPalette.DangerRed.copy(alpha = 0.14f),
                                    contentColor = MusaPalette.DangerRed,
                                    onClick = { onStopTask(task.id) },
                                    tag = "musa-stop-task-${task.id}"
                                )
                            }
                            ActionChip(
                                label = "حذف",
                                background = MusaPalette.GlassSurface,
                                contentColor = MusaPalette.TextSecondary,
                                onClick = { onDeleteTask(task.id) },
                                tag = "musa-delete-task-${task.id}"
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolsSectionList(
    tools: List<ToolOption>,
    query: String,
    onToggleTool: (toolId: String, enabled: Boolean) -> Unit
) {
    val q = query.trim().lowercase()
    val filtered = if (q.isEmpty()) {
        tools
    } else {
        tools.filter {
            it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
        }
    }

    if (filtered.isEmpty()) {
        EmptySettingsState(
            title = if (q.isEmpty()) {
                SimpleArabicCopy.TOOLS_EMPTY_TITLE
            } else {
                SimpleArabicCopy.SETTINGS_SEARCH_EMPTY
            },
            subtitle = SimpleArabicCopy.TOOLS_EMPTY_SUBTITLE,
            tag = "musa-tools-empty"
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("musa-tools-list"),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(items = filtered, key = { it.id }) { tool ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onToggleTool(tool.id, !tool.isEnabled) }
                    .testTag("musa-tool-item-${tool.id}"),
                shape = RoundedCornerShape(14.dp),
                color = MusaPalette.GlassSurface,
                border = BorderStroke(
                    width = 0.5.dp,
                    color = if (tool.isEnabled) MusaPalette.Accent.copy(alpha = 0.35f) else MusaPalette.GlassBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = SimpleArabicCopy.cleanUserSummary(tool.title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MusaPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            StatusPill(
                                label = if (tool.isEnabled) {
                                    SimpleArabicCopy.TOOL_ENABLED_LABEL
                                } else {
                                    SimpleArabicCopy.TOOL_DISABLED_LABEL
                                },
                                tint = if (tool.isEnabled) MusaPalette.SafeGreen else MusaPalette.TextMuted
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = SimpleArabicCopy.cleanUserSummary(tool.description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MusaPalette.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Switch(
                        checked = tool.isEnabled,
                        onCheckedChange = { enabled -> onToggleTool(tool.id, enabled) },
                        modifier = Modifier.testTag("musa-tool-toggle-${tool.id}"),
                        colors = musaSwitchColors()
                    )
                }
            }
        }
    }
}

/* --- مكوّنات مساعدة مشتركة وشريط البحث السفلي --- */

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MusaPalette.TextMuted,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MusaPalette.GlassSurface,
            border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun AccountHeaderRow(
    displayName: String,
    planLabel: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("musa-settings-row-account"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(MusaPalette.AccentSoft),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = displayName.firstOrNull()?.toString() ?: "م",
                style = MaterialTheme.typography.titleSmall,
                color = MusaPalette.Accent
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = SimpleArabicCopy.cleanUserSummary(displayName),
                style = MaterialTheme.typography.titleSmall,
                color = MusaPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = planLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MusaPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SettingsNavigationRow(
    icon: SettingsRowIconType,
    title: String,
    subtitle: String?,
    trailingBadgeCount: Int? = null,
    trailingText: String? = null,
    onClick: () -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsRowIcon(
            type = icon,
            tint = MusaPalette.TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MusaPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaPalette.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (trailingText != null) {
            Text(
                text = trailingText,
                style = MaterialTheme.typography.labelSmall,
                color = MusaPalette.Accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(6.dp))
        } else if (trailingBadgeCount != null && trailingBadgeCount > 0) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MusaPalette.SurfaceElevated)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = trailingBadgeCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaPalette.TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
        }
        ChevronRtlIcon(
            tint = MusaPalette.TextMuted,
            modifier = Modifier.size(13.dp)
        )
    }
}

@Composable
private fun SettingsToggleRow(
    icon: SettingsRowIconType,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsRowIcon(
            type = icon,
            tint = MusaPalette.TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MusaPalette.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MusaPalette.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = musaSwitchColors()
        )
    }
}

@Composable
private fun SettingsInfoRow(
    icon: SettingsRowIconType,
    title: String,
    value: String,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsRowIcon(
            type = icon,
            tint = MusaPalette.TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MusaPalette.TextPrimary,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MusaPalette.TextSecondary
        )
    }
}

@Composable
private fun SettingsRowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 44.dp, end = 14.dp),
        thickness = 0.5.dp,
        color = MusaPalette.GlassBorder
    )
}

@Composable
private fun ActionChip(
    label: String,
    background: Color,
    contentColor: Color,
    onClick: () -> Unit,
    tag: String
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
        shape = RoundedCornerShape(999.dp),
        color = background
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun StatusPill(label: String, tint: Color) {
    Box(
        modifier = Modifier
            .background(tint.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint
        )
    }
}

@Composable
private fun BottomSettingsSearchBar(
    value: String,
    onValueChange: (String) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("musa-settings-bottom-search"),
        shape = RoundedCornerShape(24.dp),
        color = MusaPalette.GlassSurface,
        border = BorderStroke(0.75.dp, MusaPalette.GlassBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SearchLensIcon(
                tint = MusaPalette.TextMuted,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text(
                        text = SimpleArabicCopy.SETTINGS_SEARCH_PLACEHOLDER,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MusaPalette.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MusaPalette.TextPrimary
                    ),
                    cursorBrush = SolidColor(MusaPalette.Accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("musa-settings-search-input")
                )
            }
            if (value.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(MusaPalette.SurfaceElevated)
                        .clickable { onValueChange("") }
                        .semantics { contentDescription = SimpleArabicCopy.SETTINGS_CLEAR_SEARCH_DESC }
                        .testTag("musa-settings-search-clear"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "×",
                        style = MaterialTheme.typography.labelLarge,
                        color = MusaPalette.TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptySettingsState(
    title: String,
    subtitle: String,
    tag: String
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp)
            .testTag(tag),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MusaPalette.TextPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MusaPalette.TextSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun musaSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color.White,
    checkedTrackColor = MusaPalette.Accent,
    uncheckedThumbColor = MusaPalette.TextSecondary,
    uncheckedTrackColor = MusaPalette.SurfaceElevated,
    uncheckedBorderColor = MusaPalette.GlassBorder
)

/* --- أيقونات خطّية خفيفة --- */

@Composable
private fun BackArrowRtlIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val sw = 1.6.dp.toPx()
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.35f, h * 0.20f)
            lineTo(w * 0.72f, h * 0.50f)
            lineTo(w * 0.35f, h * 0.80f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(
            color = tint,
            start = Offset(w * 0.18f, h * 0.50f),
            end = Offset(w * 0.70f, h * 0.50f),
            strokeWidth = sw,
            cap = StrokeCap.Round
        )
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
private fun SettingsRowIcon(
    type: SettingsRowIconType,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val sw = 1.5.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val w = size.width
        val h = size.height

        when (type) {
            SettingsRowIconType.SUBSCRIPTION -> {
                val star = Path().apply {
                    moveTo(w * 0.50f, h * 0.10f)
                    lineTo(w * 0.62f, h * 0.38f)
                    lineTo(w * 0.90f, h * 0.50f)
                    lineTo(w * 0.62f, h * 0.62f)
                    lineTo(w * 0.50f, h * 0.90f)
                    lineTo(w * 0.38f, h * 0.62f)
                    lineTo(w * 0.10f, h * 0.50f)
                    lineTo(w * 0.38f, h * 0.38f)
                    close()
                }
                drawPath(star, tint, style = stroke)
            }

            SettingsRowIconType.DOWNLOAD_MODEL -> {
                drawLine(tint, Offset(w * 0.50f, h * 0.16f), Offset(w * 0.50f, h * 0.64f), sw, StrokeCap.Round)
                val arrow = Path().apply {
                    moveTo(w * 0.30f, h * 0.48f)
                    lineTo(w * 0.50f, h * 0.68f)
                    lineTo(w * 0.70f, h * 0.48f)
                }
                drawPath(arrow, tint, style = stroke)
                drawLine(tint, Offset(w * 0.20f, h * 0.84f), Offset(w * 0.80f, h * 0.84f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.CLOUD_MODEL -> {
                val cloud = Path().apply {
                    moveTo(w * 0.26f, h * 0.74f)
                    lineTo(w * 0.74f, h * 0.74f)
                    cubicTo(w * 0.90f, h * 0.74f, w * 0.90f, h * 0.48f, w * 0.72f, h * 0.48f)
                    cubicTo(w * 0.70f, h * 0.24f, w * 0.34f, h * 0.24f, w * 0.32f, h * 0.46f)
                    cubicTo(w * 0.12f, h * 0.48f, w * 0.12f, h * 0.74f, w * 0.26f, h * 0.74f)
                    close()
                }
                drawPath(cloud, tint, style = stroke)
            }

            SettingsRowIconType.PHONE_CONTROL -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.26f, h * 0.10f),
                    size = Size(w * 0.48f, h * 0.80f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke
                )
                drawCircle(tint, w * 0.05f, Offset(w * 0.50f, h * 0.76f))
            }

            SettingsRowIconType.MEMORY -> {
                drawCircle(tint, w * 0.34f, Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawCircle(tint, w * 0.08f, Offset(w * 0.50f, h * 0.50f))
            }

            SettingsRowIconType.HISTORY -> {
                drawCircle(tint, w * 0.36f, Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.28f), Offset(w * 0.50f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.52f), Offset(w * 0.68f, h * 0.62f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.TASKS -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.14f),
                    size = Size(w * 0.72f, h * 0.72f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke
                )
                val check = Path().apply {
                    moveTo(w * 0.32f, h * 0.52f)
                    lineTo(w * 0.46f, h * 0.66f)
                    lineTo(w * 0.70f, h * 0.36f)
                }
                drawPath(check, tint, style = stroke)
            }

            SettingsRowIconType.TOOLS -> {
                drawCircle(tint, w * 0.16f, Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.10f), Offset(w * 0.50f, h * 0.26f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.74f), Offset(w * 0.50f, h * 0.90f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.10f, h * 0.50f), Offset(w * 0.26f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.74f, h * 0.50f), Offset(w * 0.90f, h * 0.50f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.CONNECTIONS -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.34f),
                    size = Size(w * 0.36f, h * 0.32f),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    style = stroke
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.52f, h * 0.34f),
                    size = Size(w * 0.36f, h * 0.32f),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.38f, h * 0.50f), Offset(w * 0.62f, h * 0.50f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.EXTENSIONS -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.14f),
                    size = Size(w * 0.30f, h * 0.30f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.56f, h * 0.14f),
                    size = Size(w * 0.30f, h * 0.30f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.14f, h * 0.56f),
                    size = Size(w * 0.30f, h * 0.30f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.71f, h * 0.58f), Offset(w * 0.71f, h * 0.86f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.57f, h * 0.72f), Offset(w * 0.85f, h * 0.72f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.APPEARANCE -> {
                drawCircle(tint, w * 0.32f, Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.18f), Offset(w * 0.50f, h * 0.82f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.VOICE -> {
                drawLine(tint, Offset(w * 0.22f, h * 0.38f), Offset(w * 0.22f, h * 0.62f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.22f), Offset(w * 0.42f, h * 0.78f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.16f), Offset(w * 0.62f, h * 0.84f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.82f, h * 0.34f), Offset(w * 0.82f, h * 0.66f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.BELL -> {
                val bell = Path().apply {
                    moveTo(w * 0.26f, h * 0.70f)
                    lineTo(w * 0.74f, h * 0.70f)
                    lineTo(w * 0.68f, h * 0.44f)
                    cubicTo(w * 0.68f, h * 0.20f, w * 0.32f, h * 0.20f, w * 0.32f, h * 0.44f)
                    close()
                }
                drawPath(bell, tint, style = stroke)
                drawLine(tint, Offset(w * 0.42f, h * 0.84f), Offset(w * 0.58f, h * 0.84f), sw, StrokeCap.Round)
            }

            SettingsRowIconType.LANGUAGE -> {
                drawCircle(tint, w * 0.36f, Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawLine(tint, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.14f), Offset(w * 0.50f, h * 0.86f), sw, StrokeCap.Round)
            }
        }
    }
}