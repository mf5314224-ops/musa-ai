package com.musa.ai.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.AgentTaskEntry
import com.musa.ai.ui.home.AgentTaskStatus
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.ChatHistoryEntry
import com.musa.ai.ui.home.DefaultCloudModels
import com.musa.ai.ui.home.DefaultConnections
import com.musa.ai.ui.home.DefaultDownloadableModels
import com.musa.ai.ui.home.DefaultExtensions
import com.musa.ai.ui.home.DefaultModelOptions
import com.musa.ai.ui.home.DefaultToolOptions
import com.musa.ai.ui.home.DrawerNavItem
import com.musa.ai.ui.home.MemoryNoteEntry
import com.musa.ai.ui.home.ModelDownloadStatus
import com.musa.ai.ui.home.MusaDestination
import com.musa.ai.ui.home.MusaHomeScreen
import com.musa.ai.ui.home.MusaHomeUiState
import com.musa.ai.ui.home.PhoneControlLevel
import com.musa.ai.ui.home.SettingsSection
import com.musa.ai.ui.home.SimpleChatMessage
import com.musa.ai.ui.settings.MusaSettingsScreen
import com.musa.ai.ui.theme.MusaLiquidGlassTheme
import com.musa.ai.ui.theme.MusaTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MusaFinalUiSpecificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val forbiddenTerms = listOf(
        "الحاضنة",
        "حاضنة",
        "لون التطبيق",
        "droidpath",
        "litert",
        "hitl",
        "benchmark",
        "p50",
        "p90",
        "ttft",
        "token",
        "accessibility",
        "shizuku",
        "api",
        "llm",
        "pip",
        "mika",
        "dsh-go",
        "dsh"
    )

    @Test
    fun copyAndDefaultsContainNoHadinaNoAppColorAndNoTechnicalJargon() {
        assertTrue(MusaTypography.headlineSmall.fontSize.value <= 18f)
        assertTrue(MusaTypography.titleMedium.fontSize.value <= 16f)
        assertTrue(MusaTypography.bodyLarge.fontSize.value <= 14.5f)
        assertTrue(MusaTypography.bodyMedium.fontSize.value <= 14f)
        assertTrue(MusaTypography.bodySmall.fontSize.value <= 12.5f)

        val allVisibleTexts = buildList {
            addAll(SimpleArabicCopy.allStaticStrings())
            DefaultModelOptions.forEach { add(it.title); add(it.description) }
            DefaultDownloadableModels.forEach { add(it.title); add(it.description); add(it.sizeLabel) }
            DefaultCloudModels.forEach { add(it.title); add(it.description); add(it.speedLabel) }
            DefaultConnections.forEach { add(it.title); add(it.description) }
            DefaultExtensions.forEach { add(it.title); add(it.description) }
            DefaultToolOptions.forEach { add(it.title); add(it.description) }
        }

        assertTrue(allVisibleTexts.isNotEmpty())
        for (text in allVisibleTexts) {
            val normalized = text.lowercase()
            for (banned in forbiddenTerms) {
                assertFalse(
                    "النص الظاهر \"$text\" يحتوي على عبارة ممنوعة: $banned",
                    normalized.contains(banned)
                )
            }
        }
    }

    @Test
    fun homeOpensOnCleanChatWithAgentTopToggleVoiceModeAndBottomPlusOnly() {
        var state by mutableStateOf(MusaHomeUiState(appearanceMode = AppAppearanceMode.LIGHT))
        var subscriptionClicks = 0
        var micClicks = 0

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                TestMusaAppHost(
                    uiState = state,
                    onStateChange = { state = it },
                    onOpenSubscription = { subscriptionClicks++ },
                    onMicClick = { micClicks++ }
                )
            }
        }

        // 1) الفتح مباشرة على شاشة المحادثة النظيفة والترحيب والاقتراحات
        composeRule.onNodeWithTag("musa-home-screen").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-welcome-state").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-suggestion-0").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-menu-btn").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-subscription-btn").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-agent-mode-btn").assertIsDisplayed()
        composeRule.onNodeWithText("الحاضنة", substring = true).assertDoesNotExist()

        // 2) زر + موجود في مربع الكتابة السفلي فقط وليس في الشريط العلوي، ولا يوجد شريط أربع أيقونات
        composeRule.onAllNodesWithTag("musa-model-picker-btn").assertCountEquals(1)
        composeRule.onNode(
            hasTestTag("musa-model-picker-btn").and(hasAnyAncestor(hasTestTag("musa-input-bar")))
        ).assertIsDisplayed()
        composeRule.onNode(
            hasTestTag("musa-model-picker-btn").and(hasAnyAncestor(hasTestTag("musa-top-bar")))
        ).assertDoesNotExist()
        composeRule.onNodeWithTag("musa-mic-btn").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-voice-btn").assertIsDisplayed()

        // اختبار الاشتراك والميكروفون واختيار النموذج من زر + السفلي
        composeRule.onNodeWithTag("musa-subscription-btn").performClick()
        assertEquals(1, subscriptionClicks)

        composeRule.onNodeWithTag("musa-mic-btn").performClick()
        assertEquals(1, micClicks)

        composeRule.onNodeWithTag("musa-model-picker-btn").performClick()
        composeRule.onNodeWithTag("musa-model-picker-dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-model-option-deep").performClick()
        assertEquals("deep", state.selectedModelId)

        // 3) زر وضع الدردشة الصوتية يفتح شاشة الصوت ويمكن إنهاؤها للعودة للمحادثة
        composeRule.onNodeWithTag("musa-voice-btn").performClick()
        composeRule.onNodeWithTag("musa-voice-chat-view").assertIsDisplayed()
        composeRule.onNodeWithText(SimpleArabicCopy.VOICE_CHAT_LISTENING_TITLE).assertIsDisplayed()
        composeRule.onNodeWithTag("musa-end-voice-btn").performClick()
        composeRule.onNodeWithTag("musa-welcome-state").assertIsDisplayed()

        // 4) زر الوكيل بالأعلى يحوّل الشاشة من محادثة إلى مهمة ويرسل الطلب كمهمة
        composeRule.onNodeWithTag("musa-agent-mode-btn").performClick()
        composeRule.onNodeWithTag("musa-agent-mode-banner").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-task-mode-state").assertIsDisplayed()

        composeRule.onNodeWithTag("musa-message-input").performTextInput("جهّز رسالة تذكير")
        composeRule.onNodeWithTag("musa-send-btn").performClick()

        composeRule.onNodeWithTag("musa-task-list").assertIsDisplayed()
        assertEquals(1, state.messages.size)
        assertTrue(state.messages.single().isAgentTask)
    }

    @Test
    fun navigationDrawerHasCleanSearchItemsConversationsSettingsAndBlueChatButton() {
        var state by mutableStateOf(
            MusaHomeUiState(
                messages = listOf(SimpleChatMessage("m-1", "مرحبًا", isFromUser = true)),
                historyEntries = listOf(
                    ChatHistoryEntry("h-1", "خطة السفر", "حجز وتنظيم المواعيد", "اليوم"),
                    ChatHistoryEntry("h-2", "ملخص الاجتماع", "أهم ثلاث نقاط", "أمس")
                ),
                profileDisplayName = "محمود"
            )
        )

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                TestMusaAppHost(
                    uiState = state,
                    onStateChange = { state = it }
                )
            }
        }

        // فتح الشريط الجانبي من أيقونة المنيو
        composeRule.onNodeWithTag("musa-menu-btn").performClick()
        composeRule.onNodeWithTag("musa-navigation-drawer").assertIsDisplayed()

        // التحقق من البحث والعناصر الخمسة (الصور، المكتبة، تخصيص، المشروعات، الأدوات)
        composeRule.onNodeWithTag("musa-drawer-search-input").assertIsDisplayed()
        DrawerNavItem.entries.forEach { item ->
            composeRule.onNodeWithTag("musa-drawer-item-${item.name.lowercase()}").assertIsDisplayed()
        }

        // التحقق من تصفية المحادثات داخل الشريط الجانبي
        composeRule.onNodeWithTag("musa-drawer-search-input").performTextInput("السفر")
        composeRule.onNodeWithTag("musa-drawer-scroll-list")
            .performScrollToNode(hasTestTag("musa-drawer-conv-h-1"))
        composeRule.onNodeWithTag("musa-drawer-conv-h-1").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-drawer-conv-h-2").assertDoesNotExist()
        composeRule.onNodeWithTag("musa-drawer-search-clear").performClick()

        // التحقق من التذييل الثابت: الإعدادات/الملف الشخصي + زر «الدردشة» الأزرق بأيقونة القلم
        composeRule.onNodeWithTag("musa-drawer-settings-btn").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-drawer-new-chat-btn").assertIsDisplayed()
        composeRule.onNodeWithText("الدردشة").assertIsDisplayed()
        composeRule.onNodeWithText("الحاضنة", substring = true).assertDoesNotExist()

        // الضغط على زر الدردشة الأزرق يبدأ محادثة جديدة ويعود لشاشة الترحيب
        composeRule.onNodeWithTag("musa-drawer-new-chat-btn").performClick()
        assertTrue(state.messages.isEmpty())
        composeRule.onNodeWithTag("musa-welcome-state").assertIsDisplayed()
    }

    @Test
    fun settingsContainsAllRequiredSectionsBottomSearchPhoneControlAndNoAppColor() {
        var state by mutableStateOf(
            MusaHomeUiState(
                profileDisplayName = "محمود",
                historyEntries = listOf(
                    ChatHistoryEntry("h-1", "محادثة الصباح", "ملخص المهام", "اليوم")
                ),
                taskEntries = listOf(
                    AgentTaskEntry("t-1", "إرسال رسالة واتساب", AgentTaskStatus.RUNNING, "الآن")
                ),
                memoryEntries = listOf(
                    MemoryNoteEntry("mem-1", "أفضّل الإجابات المختصرة بالعربية", "اليوم")
                )
            )
        )

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                TestMusaAppHost(
                    uiState = state,
                    onStateChange = { state = it },
                    initialDestination = MusaDestination.SETTINGS
                )
            }
        }

        // شاشة الإعدادات الموحدة وشريط البحث السفلي
        composeRule.onNodeWithTag("musa-settings-screen").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-settings-overview-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-settings-bottom-search").assertIsDisplayed()
        composeRule.onNodeWithText("الحاضنة", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("لون التطبيق", substring = true).assertDoesNotExist()

        // 1) الحساب والنماذج القابلة للتحميل
        composeRule.onNodeWithTag("musa-settings-row-account").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-settings-row-downloadable-models").performClick()
        composeRule.onNodeWithTag("musa-downloadable-models-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-download-model-btn-offline_balanced").performClick()
        assertEquals(
            ModelDownloadStatus.DOWNLOADED,
            state.downloadableModels.first { it.id == "offline_balanced" }.status
        )
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 2) النماذج السحابية
        composeRule.onNodeWithTag("musa-settings-row-cloud-models").performClick()
        composeRule.onNodeWithTag("musa-cloud-models-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-cloud-model-cloud_deep").performClick()
        assertEquals("cloud_deep", state.selectedCloudModelId)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 3) التحكم بالهاتف ومستوى التحكم (بديل لون التطبيق)
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-phone-control"))
        composeRule.onNodeWithTag("musa-settings-row-phone-control").performClick()
        composeRule.onNodeWithTag("musa-phone-control-screen").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-phone-control-level-ask_important_only").performClick()
        assertEquals(PhoneControlLevel.ASK_IMPORTANT_ONLY, state.phoneControlLevel)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 4) الذاكرة
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-memory-manage"))
        composeRule.onNodeWithTag("musa-settings-row-memory-manage").performClick()
        composeRule.onNodeWithTag("musa-memory-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-delete-memory-mem-1").performClick()
        assertTrue(state.memoryEntries.isEmpty())
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 5) السجل
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-history"))
        composeRule.onNodeWithTag("musa-settings-row-history").performClick()
        composeRule.onNodeWithTag("musa-history-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-history-item-h-1").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 6) المهام
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-tasks"))
        composeRule.onNodeWithTag("musa-settings-row-tasks").performClick()
        composeRule.onNodeWithTag("musa-tasks-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-stop-task-t-1").performClick()
        assertEquals(AgentTaskStatus.CANCELLED, state.taskEntries.single().status)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 7) الأدوات
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-tools"))
        composeRule.onNodeWithTag("musa-settings-row-tools").performClick()
        composeRule.onNodeWithTag("musa-tools-list").assertIsDisplayed()
        val initialSearchTool = state.toolOptions.first { it.id == "quick_search" }.isEnabled
        composeRule.onNodeWithTag("musa-tool-toggle-quick_search").performClick()
        assertEquals(!initialSearchTool, state.toolOptions.first { it.id == "quick_search" }.isEnabled)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 8) الوصلات
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-connections"))
        composeRule.onNodeWithTag("musa-settings-row-connections").performClick()
        composeRule.onNodeWithTag("musa-connections-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-connection-btn-conn_calendar").performClick()
        assertTrue(state.connections.first { it.id == "conn_calendar" }.isConnected)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 9) الإضافات
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-extensions"))
        composeRule.onNodeWithTag("musa-settings-row-extensions").performClick()
        composeRule.onNodeWithTag("musa-extensions-list").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-extension-toggle-ext_translation").performClick()
        assertTrue(state.extensions.first { it.id == "ext_translation" }.isEnabled)
        composeRule.onNodeWithTag("musa-settings-back-btn").performClick()

        // 10) مظهر التطبيق (بدون أي إعداد للون التطبيق)
        composeRule.onNodeWithTag("musa-settings-overview-list")
            .performScrollToNode(hasTestTag("musa-settings-row-appearance"))
        composeRule.onNodeWithTag("musa-appearance-light").performClick()
        assertEquals(AppAppearanceMode.LIGHT, state.appearanceMode)

        // 11) البحث السفلي في الإعدادات يصفّي بنجاح ويؤكد عدم وجود «لون التطبيق»
        composeRule.onNodeWithTag("musa-settings-search-input").performTextInput("التحكم")
        composeRule.onNodeWithTag("musa-settings-row-phone-control").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-settings-search-clear").performClick()

        composeRule.onNodeWithTag("musa-settings-search-input").performTextInput("لون التطبيق")
        composeRule.onNodeWithTag("musa-settings-search-empty").assertIsDisplayed()
    }

    @Test
    fun approvalSheetPreservesCi433TagsAndPlainArabicWording() {
        var approved = false
        val request = PendingApprovalRequest(
            requestId = "req-ci-433",
            toolName = "accessibility_type_text",
            targetAppOrResource = "com.whatsapp",
            summaryAr = "كتابة رسالة تذكير سريعة",
            redactedArgsPreview = "",
            riskTier = ActionRiskTier.EXTERNAL_COMM,
            createdAtMs = 1_000L
        )
        var state by mutableStateOf(MusaHomeUiState(pendingApproval = request))

        composeRule.setContent {
            MusaLiquidGlassTheme(reducedMotion = true) {
                TestMusaAppHost(
                    uiState = state,
                    onStateChange = { state = it },
                    onApproveRequest = {
                        approved = true
                        state = state.copy(pendingApproval = null)
                    }
                )
            }
        }

        composeRule.onNodeWithTag("hitl-approval-sheet").assertIsDisplayed()
        composeRule.onNodeWithText("المكان: واتساب").assertIsDisplayed()
        composeRule.onNodeWithText("accessibility_type_text", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("الحاضنة", substring = true).assertDoesNotExist()

        composeRule.onNodeWithTag("hitl-approve-btn").performClick()
        assertTrue(approved)
    }

    /**
     * مضيف اختبار يربط شاشة المحادثة بشاشة الإعدادات بكل حالاتها للتحقق من التدفق الكامل.
     */
    @Composable
    private fun TestMusaAppHost(
        uiState: MusaHomeUiState,
        onStateChange: (MusaHomeUiState) -> Unit,
        initialDestination: MusaDestination = MusaDestination.CHAT,
        onOpenSubscription: () -> Unit = {},
        onMicClick: () -> Unit = {},
        onApproveRequest: () -> Unit = {},
        onRejectRequest: () -> Unit = {}
    ) {
        var destination by rememberSaveable { mutableStateOf(initialDestination) }
        var settingsSection by rememberSaveable { mutableStateOf(SettingsSection.OVERVIEW) }

        when (destination) {
            MusaDestination.CHAT -> MusaHomeScreen(
                uiState = uiState,
                onSendMessage = { text ->
                    onStateChange(
                        uiState.copy(
                            messages = uiState.messages + SimpleChatMessage(
                                id = "msg-${uiState.messages.size + 1}",
                                text = text,
                                isFromUser = true,
                                isAgentTask = uiState.isAgentModeEnabled
                            )
                        )
                    )
                },
                onToggleAgentMode = {
                    onStateChange(uiState.copy(isAgentModeEnabled = !uiState.isAgentModeEnabled))
                },
                onSelectModel = { modelId ->
                    onStateChange(uiState.copy(selectedModelId = modelId))
                },
                onSelectDrawerItem = { item ->
                    onStateChange(uiState.copy(activeDrawerItem = item))
                    if (item == DrawerNavItem.TOOLS) {
                        settingsSection = SettingsSection.TOOLS
                        destination = MusaDestination.SETTINGS
                    }
                },
                onSelectHistory = { historyId ->
                    onStateChange(uiState.copy(activeConversationId = historyId))
                },
                onOpenSettings = {
                    settingsSection = SettingsSection.OVERVIEW
                    destination = MusaDestination.SETTINGS
                },
                onNewChat = {
                    onStateChange(
                        uiState.copy(
                            messages = emptyList(),
                            activeConversationId = null,
                            isVoiceChatModeActive = false
                        )
                    )
                },
                onApproveRequest = onApproveRequest,
                onRejectRequest = onRejectRequest,
                onOpenSubscription = onOpenSubscription,
                onMicClick = onMicClick,
                onVoiceModeClick = {
                    onStateChange(uiState.copy(isVoiceChatModeActive = !uiState.isVoiceChatModeActive))
                }
            )

            MusaDestination.SETTINGS -> MusaSettingsScreen(
                historyEntries = uiState.historyEntries,
                taskEntries = uiState.taskEntries,
                toolOptions = uiState.toolOptions,
                initialSection = settingsSection,
                onSelectHistory = { historyId ->
                    onStateChange(uiState.copy(activeConversationId = historyId))
                    destination = MusaDestination.CHAT
                },
                onClearHistory = { onStateChange(uiState.copy(historyEntries = emptyList())) },
                onStopTask = { taskId ->
                    onStateChange(
                        uiState.copy(
                            taskEntries = uiState.taskEntries.map { task ->
                                if (task.id == taskId) task.copy(status = AgentTaskStatus.CANCELLED) else task
                            }
                        )
                    )
                },
                onToggleTool = { toolId, enabled ->
                    onStateChange(
                        uiState.copy(
                            toolOptions = uiState.toolOptions.map { tool ->
                                if (tool.id == toolId) tool.copy(isEnabled = enabled) else tool
                            }
                        )
                    )
                },
                onNewChat = {
                    onStateChange(uiState.copy(messages = emptyList(), activeConversationId = null))
                    destination = MusaDestination.CHAT
                },
                onBack = { destination = MusaDestination.CHAT },
                profileDisplayName = uiState.profileDisplayName,
                accountPlanLabel = uiState.accountPlanLabel,
                downloadableModels = uiState.downloadableModels,
                cloudModels = uiState.cloudModels,
                selectedCloudModelId = uiState.selectedCloudModelId,
                connections = uiState.connections,
                extensions = uiState.extensions,
                memoryEntries = uiState.memoryEntries,
                isMemoryEnabled = uiState.isMemoryEnabled,
                isPhoneControlEnabled = uiState.isPhoneControlEnabled,
                phoneControlLevel = uiState.phoneControlLevel,
                appearanceMode = uiState.appearanceMode,
                isVoiceRepliesEnabled = uiState.isVoiceRepliesEnabled,
                isNotificationsEnabled = uiState.isNotificationsEnabled,
                onOpenSubscription = onOpenSubscription,
                onDownloadModel = { modelId ->
                    onStateChange(
                        uiState.copy(
                            downloadableModels = uiState.downloadableModels.map { model ->
                                if (model.id == modelId) {
                                    model.copy(
                                        status = ModelDownloadStatus.DOWNLOADED,
                                        downloadProgressPercent = 100
                                    )
                                } else {
                                    model
                                }
                            }
                        )
                    )
                },
                onActivateDownloadedModel = { modelId ->
                    onStateChange(
                        uiState.copy(
                            downloadableModels = uiState.downloadableModels.map { model ->
                                model.copy(isActive = model.id == modelId)
                            }
                        )
                    )
                },
                onDeleteDownloadedModel = { modelId ->
                    onStateChange(
                        uiState.copy(
                            downloadableModels = uiState.downloadableModels.map { model ->
                                if (model.id == modelId) {
                                    model.copy(
                                        status = ModelDownloadStatus.NOT_DOWNLOADED,
                                        downloadProgressPercent = 0,
                                        isActive = false
                                    )
                                } else {
                                    model
                                }
                            }
                        )
                    )
                },
                onSelectCloudModel = { modelId ->
                    onStateChange(uiState.copy(selectedCloudModelId = modelId))
                },
                onTogglePhoneControl = { enabled ->
                    onStateChange(uiState.copy(isPhoneControlEnabled = enabled))
                },
                onSelectPhoneControlLevel = { level ->
                    onStateChange(uiState.copy(phoneControlLevel = level))
                },
                onToggleMemory = { enabled ->
                    onStateChange(uiState.copy(isMemoryEnabled = enabled))
                },
                onDeleteMemory = { noteId ->
                    onStateChange(
                        uiState.copy(memoryEntries = uiState.memoryEntries.filterNot { it.id == noteId })
                    )
                },
                onClearMemory = { onStateChange(uiState.copy(memoryEntries = emptyList())) },
                onToggleConnection = { connectionId, connected ->
                    onStateChange(
                        uiState.copy(
                            connections = uiState.connections.map { item ->
                                if (item.id == connectionId) item.copy(isConnected = connected) else item
                            }
                        )
                    )
                },
                onToggleExtension = { extensionId, enabled ->
                    onStateChange(
                        uiState.copy(
                            extensions = uiState.extensions.map { item ->
                                if (item.id == extensionId) item.copy(isEnabled = enabled) else item
                            }
                        )
                    )
                },
                onSelectAppearanceMode = { mode ->
                    onStateChange(uiState.copy(appearanceMode = mode))
                },
                onToggleVoiceReplies = { enabled ->
                    onStateChange(uiState.copy(isVoiceRepliesEnabled = enabled))
                },
                onToggleNotifications = { enabled ->
                    onStateChange(uiState.copy(isNotificationsEnabled = enabled))
                }
            )
        }
    }
}