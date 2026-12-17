package com.musa.ai.ui.home

import com.musa.ai.ModelCatalog
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.cloud.CloudModels

data class SimpleChatMessage(
    val id: String,
    val text: String,
    val isFromUser: Boolean,
    val isAgentTask: Boolean = false
)

data class ModelOption(
    val id: String,
    val title: String,
    val description: String
)

enum class ModelDownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    DOWNLOADED
}

data class DownloadableModelEntry(
    val id: String,
    val title: String,
    val description: String,
    val sizeLabel: String,
    val status: ModelDownloadStatus = ModelDownloadStatus.NOT_DOWNLOADED,
    val downloadProgressPercent: Int = 0,
    val isActive: Boolean = false
)

data class CloudModelEntry(
    val id: String,
    val title: String,
    val description: String,
    val speedLabel: String
)

data class ConnectionEntry(
    val id: String,
    val title: String,
    val description: String,
    val isConnected: Boolean = false
)

data class ExtensionEntry(
    val id: String,
    val title: String,
    val description: String,
    val isEnabled: Boolean = false
)

data class ChatHistoryEntry(
    val id: String,
    val title: String,
    val lastMessagePreview: String,
    val timeLabel: String
)

enum class AgentTaskStatus {
    RUNNING,
    WAITING_APPROVAL,
    COMPLETED,
    CANCELLED
}

data class AgentTaskEntry(
    val id: String,
    val title: String,
    val status: AgentTaskStatus,
    val timeLabel: String
)

data class ToolOption(
    val id: String,
    val title: String,
    val description: String,
    val isEnabled: Boolean = true
)

data class MemoryNoteEntry(
    val id: String,
    val content: String,
    val timeLabel: String
)

/**
 * مظهر التطبيق فقط (داكن / فاتح / حسب الجهاز) داكن / فاتح / حسب الجهاز.
 */
enum class AppAppearanceMode {
    DARK,
    LIGHT,
    SYSTEM
}

/**
 * مستوى تحكم موسى بالهاتف عند تشغيل وضع الوكيل.
 */
enum class PhoneControlLevel {
    OBSERVE_ONLY,
    ASK_EVERY_STEP,
    ASK_IMPORTANT_ONLY
}

/**
 * العناصر المرتّبة أعلى الشريط الجانبي بعد حقل البحث مباشرة.
 */
enum class DrawerNavItem {
    IMAGES,
    LIBRARY,
    CUSTOMIZE,
    PROJECTS,
    TOOLS
}

/**
 * أقسام شاشة الإعدادات الموحدة.
 */
enum class SettingsSection {
    OVERVIEW,
    DOWNLOADABLE_MODELS,
    CLOUD_MODELS,
    MEMORY,
    CONNECTIONS,
    EXTENSIONS,
    PHONE_CONTROL,
    AGENTS_COUNCIL,
    HISTORY,
    TASKS,
    TOOLS
}

enum class MusaDestination {
    CHAT,
    SETTINGS
}

data class AgentCouncilMessage(
    val id: String,
    val senderName: String,
    val senderRole: String = "",
    val content: String,
    val timeLabel: String,
    val isFromUser: Boolean = false
)

data class MusaHomeUiState(
    val messages: List<SimpleChatMessage> = emptyList(),
    val isThinking: Boolean = false,
    val isAgentModeEnabled: Boolean = false,
    val isVoiceChatModeActive: Boolean = false,
    val availableModels: List<ModelOption> = DefaultModelOptions,
    val selectedModelId: String = "local:qwen3.5-4b",
    val downloadableModels: List<DownloadableModelEntry> = DefaultDownloadableModels,
    val cloudModels: List<CloudModelEntry> = DefaultCloudModels,
    val selectedCloudModelId: String = DefaultCloudModels.first().id,
    val connections: List<ConnectionEntry> = DefaultConnections,
    val extensions: List<ExtensionEntry> = DefaultExtensions,
    val historyEntries: List<ChatHistoryEntry> = emptyList(),
    val activeConversationId: String? = null,
    val taskEntries: List<AgentTaskEntry> = emptyList(),
    val toolOptions: List<ToolOption> = DefaultToolOptions,
    val memoryEntries: List<MemoryNoteEntry> = emptyList(),
    val isMemoryEnabled: Boolean = true,
    val isPhoneControlEnabled: Boolean = true,
    val phoneControlLevel: PhoneControlLevel = PhoneControlLevel.ASK_EVERY_STEP,
    val appearanceMode: AppAppearanceMode = AppAppearanceMode.DARK,
    val isVoiceRepliesEnabled: Boolean = true,
    val isNotificationsEnabled: Boolean = true,
    val profileDisplayName: String = "الملف الشخصي",
    val accountPlanLabel: String = "الباقة المجانية",
    val activeDrawerItem: DrawerNavItem? = null,
    val pendingApproval: PendingApprovalRequest? = null,
    val councilMessages: List<AgentCouncilMessage> = emptyList(),
    val isCouncilLoading: Boolean = false,
    val councilSourceLabel: String = "لم يُختر ملف مجلس بعد",
    val councilErrorMessage: String? = null
) {
    val selectedModel: ModelOption
        get() = availableModels.firstOrNull { it.id == selectedModelId }
            ?: availableModels.first()

    val selectedCloudModel: CloudModelEntry
        get() = cloudModels.firstOrNull { it.id == selectedCloudModelId }
            ?: cloudModels.first()

    val downloadedModelsCount: Int
        get() = downloadableModels.count { it.status == ModelDownloadStatus.DOWNLOADED }

    val connectedConnectionsCount: Int
        get() = connections.count { it.isConnected }

    val enabledExtensionsCount: Int
        get() = extensions.count { it.isEnabled }

    fun filteredHistory(query: String): List<ChatHistoryEntry> {
        val normalized = query.trim().lowercase()
        if (normalized.isEmpty()) return historyEntries
        return historyEntries.filter { entry ->
            entry.title.lowercase().contains(normalized) ||
                entry.lastMessagePreview.lowercase().contains(normalized)
        }
    }
}

val DefaultModelOptions: List<ModelOption> =
    ModelCatalog.ALL
        .filter { it.id in setOf("qwen3.5-9b", "gemma4-e4b", "qwen3.5-4b", "phi-4-mini", "qwen3-4b") }
        .map { ModelOption(id = "local:" + it.id, title = it.displayName, description = "محلي على الهاتف • " + it.sizeLabel) } +
        CloudModels.TEXT_CHAT_MODELS.map {
            ModelOption(id = "cloud:" + it.id, title = it.displayName, description = "سحابي مجاني • " + it.provider.displayName)
        }

val DefaultDownloadableModels: List<DownloadableModelEntry> = listOf(
    DownloadableModelEntry(
        id = "offline_light",
        title = "النموذج الخفيف",
        description = "يعمل على هاتفك بدون إنترنت للأسئلة السريعة.",
        sizeLabel = "حجم خفيف",
        status = ModelDownloadStatus.DOWNLOADED,
        downloadProgressPercent = 100,
        isActive = true
    ),
    DownloadableModelEntry(
        id = "offline_balanced",
        title = "النموذج المتوازن",
        description = "دقة أفضل في الفهم والتلخيص مع عمل كامل على الجهاز.",
        sizeLabel = "حجم متوسط",
        status = ModelDownloadStatus.NOT_DOWNLOADED
    ),
    DownloadableModelEntry(
        id = "offline_pro",
        title = "النموذج المتقدم",
        description = "أعلى جودة للإجابات الطويلة وتنظيم المهام بدون اتصال.",
        sizeLabel = "حجم كبير",
        status = ModelDownloadStatus.NOT_DOWNLOADED
    )
)

val DefaultCloudModels: List<CloudModelEntry> = listOf(
    CloudModelEntry(
        id = "cloud_fast",
        title = "السحابي السريع",
        description = "ردود فورية وخفيفة للأسئلة اليومية عبر الإنترنت.",
        speedLabel = "سريع جدًا"
    ),
    CloudModelEntry(
        id = "cloud_smart",
        title = "السحابي الذكي",
        description = "توازن ممتاز في الكتابة والتحليل والمهام اليومية.",
        speedLabel = "متوازن"
    ),
    CloudModelEntry(
        id = "cloud_deep",
        title = "السحابي المتعمق",
        description = "تحليل مفصّل وخطط دقيقة للمواضيع المركّبة.",
        speedLabel = "دقيق"
    )
)

val DefaultConnections: List<ConnectionEntry> = listOf(
    ConnectionEntry(
        id = "conn_calendar",
        title = "التقويم والمواعيد",
        description = "مراجعة مواعيدك اليومية وتذكيرك بها عند الطلب.",
        isConnected = false
    ),
    ConnectionEntry(
        id = "conn_notes",
        title = "الملاحظات والملفات",
        description = "الوصول السريع لملاحظاتك المحفوظة وتلخيصها.",
        isConnected = true
    ),
    ConnectionEntry(
        id = "conn_messaging",
        title = "تطبيقات المحادثة",
        description = "مساعدتك في تجهيز الرسائل ومراجعتها قبل الإرسال.",
        isConnected = false
    )
)

val DefaultExtensions: List<ExtensionEntry> = listOf(
    ExtensionEntry(
        id = "ext_voice_summary",
        title = "ملخّص الرسائل الصوتية",
        description = "تحويل الملاحظات الصوتية الطويلة إلى نقاط واضحة.",
        isEnabled = true
    ),
    ExtensionEntry(
        id = "ext_daily_planner",
        title = "منظّم اليوم",
        description = "ترتيب أولوياتك الصباحية وتقسيمها لخطوات سهلة.",
        isEnabled = true
    ),
    ExtensionEntry(
        id = "ext_translation",
        title = "المترجم الفوري",
        description = "ترجمة النصوص والرسائل بلغة عربية سلسة وواضحة.",
        isEnabled = false
    )
)

val DefaultToolOptions: List<ToolOption> = listOf(
    ToolOption(
        id = "quick_search",
        title = "البحث السريع",
        description = "الوصول لمعلومات حديثة عند الحاجة أثناء المحادثة.",
        isEnabled = true
    ),
    ToolOption(
        id = "smart_summary",
        title = "تلخيص النصوص",
        description = "اختصار الرسائل والملفات الطويلة في نقاط واضحة.",
        isEnabled = true
    ),
    ToolOption(
        id = "device_actions",
        title = "مساعد المهام على الجهاز",
        description = "تنفيذ الخطوات المطلوبة بعد موافقتك المباشرة.",
        isEnabled = true
    ),
    ToolOption(
        id = "writing_helper",
        title = "تحسين الصياغة",
        description = "تنظيم الرسائل والملاحظات بأسلوب عربي سلس.",
        isEnabled = false
    )
)