package com.musa.ai.ui.copy

import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.ui.home.AgentTaskStatus
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.DrawerNavItem
import com.musa.ai.ui.home.ModelDownloadStatus
import com.musa.ai.ui.home.PhoneControlLevel
import com.musa.ai.ui.home.SettingsSection

object SimpleArabicCopy {
    const val APP_NAME = "موسى"
    const val STATUS_READY = "جاهز للمساعدة"
    const val STATUS_THINKING = "يكتب الرد..."
    const val STATUS_AGENT_ACTIVE = "وضع الوكيل مفعّل"
    const val STATUS_VOICE_CHAT_ACTIVE = "الدردشة الصوتية نشطة"

    // الشريط العلوي
    const val MENU_CONTENT_DESC = "القائمة"
    const val AGENT_MODE_LABEL = "وضع الوكيل"
    const val BACK_LABEL = "رجوع"

    // وضع الدردشة الصوتية
    const val VOICE_CHAT_MODE_LABEL = "الدردشة الصوتية"
    const val VOICE_CHAT_LISTENING_TITLE = "موسى يستمع إليك"
    const val VOICE_CHAT_LISTENING_SUBTITLE = "تحدث بطبيعتك، وسيرد عليك موسى مباشرة بالصوت."
    const val VOICE_CHAT_END_LABEL = "إنهاء الصوت"

    // مربع الكتابة السفلي
    const val MODEL_PICKER_SYMBOL = "+"
    const val MODEL_PICKER_CONTENT_DESC = "اختيار النموذج"
    const val INPUT_PLACEHOLDER_CHAT = "اسأل موسى..."
    const val INPUT_PLACEHOLDER_AGENT = "اكتب المهمة المطلوبة..."
    const val SEND_LABEL = "إرسال"

    // الشاشة الرئيسية للمحادثة
    const val WELCOME_TITLE = "أهلًا بك في موسى"
    const val WELCOME_SUBTITLE = "ابدأ محادثة بسيطة، أو فعّل وضع الوكيل من الأعلى لتحويل طلبك إلى مهمة."
    const val AGENT_BANNER_TEXT = "وضع الوكيل مفعّل — رسالتك القادمة ستتحول إلى مهمة."

    val STARTER_SUGGESTIONS: List<String> = listOf(
        "لخّص لي أفكار يومي في نقاط واضحة",
        "ساعدني أكتب رسالة قصيرة ومهذبة",
        "رتّب لي خطة بسيطة لإنجاز مهام اليوم"
    )

    // الشريط الجانبي
    const val DRAWER_SEARCH_PLACEHOLDER = "ابحث في المحادثات..."
    const val DRAWER_ITEM_IMAGES = "الصور"
    const val DRAWER_ITEM_LIBRARY = "المكتبة"
    const val DRAWER_ITEM_CUSTOMIZE = "تخصيص"
    const val DRAWER_ITEM_PROJECTS = "المشروعات"
    const val DRAWER_ITEM_TOOLS = "الأدوات"
    const val DRAWER_CONVERSATIONS_HEADER = "المحادثات"
    const val DRAWER_EMPTY_CONVERSATIONS = "لا توجد محادثات بعد"
    const val DRAWER_NO_SEARCH_RESULTS = "لا توجد نتائج مطابقة للبحث"
    const val DRAWER_PROFILE_SETTINGS = "الإعدادات"
    const val DRAWER_PROFILE_SUBTITLE = "الملف الشخصي"
    const val NEW_CHAT_LABEL = "محادثة جديدة"

    // نافذة اختيار النموذج
    const val MODEL_SHEET_TITLE = "اختيار النموذج"
    const val MODEL_SHEET_SUBTITLE = "اختر الأسلوب الأنسب لمحادثتك الحالية."
    const val MODEL_SELECTED_BADGE = "مختار"
    const val CLOSE_LABEL = "إغلاق"

    // شاشة الإعدادات الموحدة والبحث السفلي
    const val SETTINGS_TITLE = "الإعدادات"
    const val SETTINGS_SEARCH_PLACEHOLDER = "ابحث في الإعدادات..."
    const val SETTINGS_SEARCH_EMPTY = "لا توجد إعدادات مطابقة لبحثك"
    const val SETTINGS_CLEAR_SEARCH_DESC = "مسح البحث"

    // مجموعات الإعدادات
    const val SETTINGS_GROUP_ACCOUNT = "الحساب"
    const val SETTINGS_GROUP_MODELS = "النماذج"
    const val SETTINGS_GROUP_PHONE_CONTROL = "التحكم بالهاتف"
    const val SETTINGS_GROUP_MEMORY_AND_DATA = "الذاكرة والسجل"
    const val SETTINGS_GROUP_CONNECTIONS_AND_ADDONS = "الوصلات والإضافات"
    const val SETTINGS_GROUP_WORKSPACE = "المهام والأدوات"
    const val SETTINGS_GROUP_PREFERENCES = "مظهر التطبيق والتفضيلات"

    // الحساب والاشتراك
    const val ACCOUNT_PLAN_FREE = "الباقة المجانية"
    const val SETTINGS_SUBSCRIPTION_TITLE = "الاشتراك"
    const val SETTINGS_SUBSCRIPTION_SUBTITLE = "إدارة باقتك ومزايا الحساب"

    // النماذج القابلة للتحميل والنماذج السحابية
    const val SETTINGS_DOWNLOADABLE_MODELS_TITLE = "النماذج المحمّلة"
    const val SETTINGS_DOWNLOADABLE_MODELS_SUBTITLE = "تنزيل النماذج التي تعمل مباشرة على هاتفك"
    const val DOWNLOADABLE_MODELS_EMPTY_TITLE = "لا توجد نماذج للتحميل حاليًا"
    const val DOWNLOADABLE_MODELS_EMPTY_SUBTITLE = "ستظهر النماذج المتاحة للتنزيل على هاتفك هنا."
    const val MODEL_ACTION_DOWNLOAD = "تحميل"
    const val MODEL_ACTION_USE = "استخدام"
    const val MODEL_ACTION_DELETE = "حذف"
    const val MODEL_STATUS_ACTIVE = "مستخدم الآن"

    const val SETTINGS_CLOUD_MODELS_TITLE = "النماذج السحابية"
    const val SETTINGS_CLOUD_MODELS_SUBTITLE = "اختيار النموذج السحابي للمحادثة والردود السريعة"
    const val CLOUD_MODELS_EMPTY_TITLE = "لا توجد نماذج سحابية متاحة حاليًا"
    const val CLOUD_MODELS_EMPTY_SUBTITLE = "تأكد من اتصالك بالإنترنت لعرض النماذج السحابية."

    // التحكم بالهاتف ومستوى التحكم
    const val SETTINGS_PHONE_CONTROL_TITLE = "التحكم بالهاتف"
    const val SETTINGS_PHONE_CONTROL_SUBTITLE = "تفعيل التحكم ومستوى صلاحية موسى أثناء المهام"
    const val SETTINGS_PHONE_CONTROL_TOGGLE_TITLE = "السماح بالتحكم في الهاتف"
    const val SETTINGS_PHONE_CONTROL_TOGGLE_SUBTITLE = "يتيح لموسى تنفيذ خطوات على جهازك عند تفعيل وضع الوكيل"
    const val SETTINGS_CONTROL_LEVEL_TITLE = "مستوى التحكم"
    const val SETTINGS_CONTROL_LEVEL_SUBTITLE = "حدّد متى يطلب موسى موافقتك قبل تنفيذ أي خطوة"

    // الذاكرة
    const val SETTINGS_MEMORY_TITLE = "الذاكرة"
    const val SETTINGS_MEMORY_SUBTITLE = "تذكّر تفضيلاتك لتجربة أكثر تخصيصًا"
    const val SETTINGS_MEMORY_MANAGE = "إدارة الذكريات المحفوظة"
    const val MEMORY_EMPTY_TITLE = "لا توجد ذكريات محفوظة بعد"
    const val MEMORY_EMPTY_SUBTITLE = "عندما تخبر موسى بما تفضّله سيحفظه هنا ويمكنك حذفه في أي وقت."
    const val MEMORY_CLEAR_ACTION = "مسح الذاكرة"
    const val MEMORY_DELETE_ACTION = "حذف"

    // الوصلات والإضافات
    const val SETTINGS_CONNECTIONS_TITLE = "الوصلات"
    const val SETTINGS_CONNECTIONS_SUBTITLE = "ربط التطبيقات والخدمات التي يساعدك بها موسى"
    const val CONNECTION_CONNECTED_LABEL = "متصلة"
    const val CONNECTION_DISCONNECTED_LABEL = "غير متصلة"
    const val CONNECTION_CONNECT_ACTION = "ربط"
    const val CONNECTION_DISCONNECT_ACTION = "فصل"
    const val CONNECTIONS_EMPTY_TITLE = "لا توجد وصلات متاحة حاليًا"
    const val CONNECTIONS_EMPTY_SUBTITLE = "يمكنك ربط التطبيقات المدعومة والتحكم بها من هنا."

    const val SETTINGS_EXTENSIONS_TITLE = "الإضافات"
    const val SETTINGS_EXTENSIONS_SUBTITLE = "تشغيل المزايا الإضافية التي توسّع قدرات موسى"
    const val EXTENSIONS_EMPTY_TITLE = "لا توجد إضافات متاحة حاليًا"
    const val EXTENSIONS_EMPTY_SUBTITLE = "يمكنك تفعيل الإضافات المساعدة أو إيقافها في أي وقت."

    // السجل والمهام والأدوات
    const val SETTINGS_TAB_HISTORY = "السجل"
    const val SETTINGS_TAB_TASKS = "المهام"
    const val SETTINGS_TAB_TOOLS = "الأدوات"
    const val SETTINGS_HISTORY_SUBTITLE = "استعراض محادثاتك السابقة والعودة إليها"
    const val SETTINGS_TASKS_SUBTITLE = "متابعة المهام الحالية والسابقة وإيقافها"
    const val SETTINGS_TOOLS_SUBTITLE = "تشغيل وإيقاف الأدوات المساعدة"

    const val HISTORY_EMPTY_TITLE = "لا يوجد سجل محادثات بعد"
    const val HISTORY_EMPTY_SUBTITLE = "ستظهر محادثاتك السابقة هنا للرجوع إليها بسهولة."
    const val HISTORY_CLEAR_ACTION = "مسح السجل"

    const val TASKS_EMPTY_TITLE = "لا توجد مهام حاليًا"
    const val TASKS_EMPTY_SUBTITLE = "فعّل وضع الوكيل من أعلى المحادثة لتحويل أي طلب إلى مهمة."
    const val TASK_STOP_ACTION = "إيقاف"

    const val TOOLS_EMPTY_TITLE = "لا توجد أدوات متاحة حاليًا"
    const val TOOLS_EMPTY_SUBTITLE = "يمكنك التحكم في الأدوات المساعدة وتشغيلها أو إيقافها من هنا."
    const val TOOL_ENABLED_LABEL = "مفعّلة"
    const val TOOL_DISABLED_LABEL = "متوقفة"

    // مظهر التطبيق والتفضيلات
    const val SETTINGS_APPEARANCE_TITLE = "مظهر التطبيق"
    const val SETTINGS_APPEARANCE_SUBTITLE = "اختر بين المظهر الداكن أو الفاتح أو حسب الجهاز"
    const val SETTINGS_VOICE_TITLE = "الدردشة الصوتية"
    const val SETTINGS_VOICE_SUBTITLE = "تشغيل الرد الصوتي والميكروفون داخل المحادثة"
    const val SETTINGS_NOTIFICATIONS_TITLE = "الإشعارات"
    const val SETTINGS_NOTIFICATIONS_SUBTITLE = "تنبيهك عند اكتمال مهمة أو انتظار موافقتك"
    const val SETTINGS_LANGUAGE_TITLE = "اللغة"
    const val SETTINGS_LANGUAGE_VALUE = "العربية"

    // بطاقة التأكيد قبل التنفيذ
    const val APPROVAL_HEADER = "تأكيد قبل التنفيذ"
    const val APPROVAL_SUBTITLE = "لن يقوم موسى بهذه الخطوة إلا بعد موافقتك."
    const val APPROVAL_CONFIRM_BTN = "موافق"
    const val APPROVAL_CANCEL_BTN = "إلغاء"


    // مجلس الوكلاء داخل الإعدادات: التطبيق لا يصل وحده لملفات الوكلاء الخاصة
    // على الهاتف، فيختار المستخدم ملف الدردشة مرة واحدة ويتذكّره التطبيق.
    const val SETTINGS_COUNCIL_TITLE = "مجلس الوكلاء"
    const val SETTINGS_COUNCIL_SUBTITLE = "اختر ملف دردشة الوكلاء من هاتفك لعرضه هنا"
    const val COUNCIL_REFRESH_ACTION = "تحديث"
    const val COUNCIL_PICK_FILE_ACTION = "اختيار ملف"
    const val COUNCIL_LOADING_LABEL = "جارٍ قراءة دردشة الوكلاء..."
    const val COUNCIL_EMPTY_TITLE = "لا توجد رسائل مجلس معروضة بعد"
    const val COUNCIL_EMPTY_SUBTITLE = "التطبيق لا يصل وحده إلى ملفات الوكلاء الخاصة على هاتفك. اضغط «اختيار ملف» واختر ملف دردشة الوكلاء مرة واحدة، وسيتذكّره التطبيق بعد ذلك."
    const val COUNCIL_INPUT_PLACEHOLDER = "اكتب توجيهًا لمجلس الوكلاء..."
    const val COUNCIL_USER_SENDER_LABEL = "أنت"

    fun drawerItemLabel(item: DrawerNavItem): String = when (item) {
        DrawerNavItem.IMAGES -> DRAWER_ITEM_IMAGES
        DrawerNavItem.LIBRARY -> DRAWER_ITEM_LIBRARY
        DrawerNavItem.CUSTOMIZE -> DRAWER_ITEM_CUSTOMIZE
        DrawerNavItem.PROJECTS -> DRAWER_ITEM_PROJECTS
        DrawerNavItem.TOOLS -> DRAWER_ITEM_TOOLS
    }

    fun settingsSectionLabel(section: SettingsSection): String = when (section) {
        SettingsSection.OVERVIEW -> SETTINGS_TITLE
        SettingsSection.DOWNLOADABLE_MODELS -> SETTINGS_DOWNLOADABLE_MODELS_TITLE
        SettingsSection.CLOUD_MODELS -> SETTINGS_CLOUD_MODELS_TITLE
        SettingsSection.MEMORY -> SETTINGS_MEMORY_TITLE
        SettingsSection.CONNECTIONS -> SETTINGS_CONNECTIONS_TITLE
        SettingsSection.EXTENSIONS -> SETTINGS_EXTENSIONS_TITLE
        SettingsSection.PHONE_CONTROL -> SETTINGS_PHONE_CONTROL_TITLE
        SettingsSection.AGENTS_COUNCIL -> SETTINGS_COUNCIL_TITLE
        SettingsSection.HISTORY -> SETTINGS_TAB_HISTORY
        SettingsSection.TASKS -> SETTINGS_TAB_TASKS
        SettingsSection.TOOLS -> SETTINGS_TAB_TOOLS
    }

    fun appearanceModeLabel(mode: AppAppearanceMode): String = when (mode) {
        AppAppearanceMode.DARK -> "داكن"
        AppAppearanceMode.LIGHT -> "فاتح"
        AppAppearanceMode.SYSTEM -> "حسب الجهاز"
    }

    fun phoneControlLevelTitle(level: PhoneControlLevel): String = when (level) {
        PhoneControlLevel.OBSERVE_ONLY -> "اطّلاع ومساعدة فقط"
        PhoneControlLevel.ASK_EVERY_STEP -> "سؤال قبل كل خطوة"
        PhoneControlLevel.ASK_IMPORTANT_ONLY -> "متوازن مع تأكيد المهم"
    }

    fun phoneControlLevelDescription(level: PhoneControlLevel): String = when (level) {
        PhoneControlLevel.OBSERVE_ONLY -> "يقرأ الشاشة ويشرح لك الخطوات بدون لمس أي زر بنفسه."
        PhoneControlLevel.ASK_EVERY_STEP -> "يطلب موافقتك الواضحة قبل تنفيذ أي نقرة أو كتابة."
        PhoneControlLevel.ASK_IMPORTANT_ONLY -> "ينفّذ الخطوات البسيطة ويقف لطلب موافقتك قبل الإرسال أو الحذف أو الإعدادات."
    }

    fun modelDownloadStatusLabel(status: ModelDownloadStatus): String = when (status) {
        ModelDownloadStatus.NOT_DOWNLOADED -> "غير محمّل"
        ModelDownloadStatus.DOWNLOADING -> "جارٍ التحميل"
        ModelDownloadStatus.PAUSED -> "متوقف مؤقتًا"
        ModelDownloadStatus.DOWNLOADED -> "محمّل على الجهاز"
    }

    fun riskBadgeLabel(tier: ActionRiskTier): String = when (tier) {
        ActionRiskTier.READ_ONLY -> "اطّلاع فقط"
        ActionRiskTier.MUTATING -> "خطوة على جهازك"
        ActionRiskTier.EXTERNAL_COMM -> "تواصل مع الآخرين"
        ActionRiskTier.DESTRUCTIVE -> "إجراء مهم يحتاج انتباهك"
    }

    fun taskStatusLabel(status: AgentTaskStatus): String = when (status) {
        AgentTaskStatus.RUNNING -> "قيد التنفيذ"
        AgentTaskStatus.WAITING_APPROVAL -> "بانتظار موافقتك"
        AgentTaskStatus.COMPLETED -> "مكتملة"
        AgentTaskStatus.CANCELLED -> "متوقفة"
    }

    fun friendlyTargetName(rawTarget: String): String {
        val lower = rawTarget.trim().lowercase()
        return when {
            lower.contains("whatsapp") -> "واتساب"
            lower.contains("telegram") -> "تيليجرام"
            lower.contains("messaging") || lower.contains("mms") -> "الرسائل"
            lower.contains("gm") || lower.contains("mail") -> "البريد"
            lower.contains("dialer") || lower.contains("phone") -> "الهاتف"
            lower.contains("settings") -> "إعدادات الجهاز"
            lower.contains("calculator") -> "الحاسبة"
            lower.isBlank() || lower == "unknown" || lower == "system" -> "جهازك"
            lower.startsWith("com.") || lower.startsWith("org.") -> "تطبيق على جهازك"
            else -> rawTarget.trim()
        }
    }

    fun cleanUserSummary(rawSummary: String): String {
        val cleaned = rawSummary
            .replace(Regex("""\b(com|org|net)\.[a-zA-Z0-9_.]+\b"""), "التطبيق")
            .replace(Regex("""[a-z]+_[a-z_]+"""), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
        return if (cleaned.isBlank()) "تنفيذ الخطوة المطلوبة" else cleaned
    }

    fun allStaticStrings(): List<String> = buildList {
        add(APP_NAME)
        add(STATUS_READY)
        add(STATUS_THINKING)
        add(STATUS_AGENT_ACTIVE)
        add(STATUS_VOICE_CHAT_ACTIVE)
        add(MENU_CONTENT_DESC)
        add(AGENT_MODE_LABEL)
        add(BACK_LABEL)
        add(VOICE_CHAT_MODE_LABEL)
        add(VOICE_CHAT_LISTENING_TITLE)
        add(VOICE_CHAT_LISTENING_SUBTITLE)
        add(VOICE_CHAT_END_LABEL)
        add(MODEL_PICKER_CONTENT_DESC)
        add(INPUT_PLACEHOLDER_CHAT)
        add(INPUT_PLACEHOLDER_AGENT)
        add(SEND_LABEL)
        add(WELCOME_TITLE)
        add(WELCOME_SUBTITLE)
        add(AGENT_BANNER_TEXT)
        addAll(STARTER_SUGGESTIONS)
        add(DRAWER_SEARCH_PLACEHOLDER)
        add(DRAWER_CONVERSATIONS_HEADER)
        add(DRAWER_EMPTY_CONVERSATIONS)
        add(DRAWER_NO_SEARCH_RESULTS)
        add(DRAWER_PROFILE_SETTINGS)
        add(DRAWER_PROFILE_SUBTITLE)
        add(NEW_CHAT_LABEL)
        add(MODEL_SHEET_TITLE)
        add(MODEL_SHEET_SUBTITLE)
        add(MODEL_SELECTED_BADGE)
        add(CLOSE_LABEL)
        add(SETTINGS_TITLE)
        add(SETTINGS_SEARCH_PLACEHOLDER)
        add(SETTINGS_SEARCH_EMPTY)
        add(SETTINGS_CLEAR_SEARCH_DESC)
        add(SETTINGS_GROUP_ACCOUNT)
        add(SETTINGS_GROUP_MODELS)
        add(SETTINGS_GROUP_PHONE_CONTROL)
        add(SETTINGS_GROUP_MEMORY_AND_DATA)
        add(SETTINGS_GROUP_CONNECTIONS_AND_ADDONS)
        add(SETTINGS_GROUP_WORKSPACE)
        add(SETTINGS_GROUP_PREFERENCES)
        add(ACCOUNT_PLAN_FREE)
        add(SETTINGS_SUBSCRIPTION_TITLE)
        add(SETTINGS_SUBSCRIPTION_SUBTITLE)
        add(SETTINGS_DOWNLOADABLE_MODELS_TITLE)
        add(SETTINGS_DOWNLOADABLE_MODELS_SUBTITLE)
        add(DOWNLOADABLE_MODELS_EMPTY_TITLE)
        add(DOWNLOADABLE_MODELS_EMPTY_SUBTITLE)
        add(MODEL_ACTION_DOWNLOAD)
        add(MODEL_ACTION_USE)
        add(MODEL_ACTION_DELETE)
        add(MODEL_STATUS_ACTIVE)
        add(SETTINGS_CLOUD_MODELS_TITLE)
        add(SETTINGS_CLOUD_MODELS_SUBTITLE)
        add(CLOUD_MODELS_EMPTY_TITLE)
        add(CLOUD_MODELS_EMPTY_SUBTITLE)
        add(SETTINGS_PHONE_CONTROL_TITLE)
        add(SETTINGS_PHONE_CONTROL_SUBTITLE)
        add(SETTINGS_PHONE_CONTROL_TOGGLE_TITLE)
        add(SETTINGS_PHONE_CONTROL_TOGGLE_SUBTITLE)
        add(SETTINGS_CONTROL_LEVEL_TITLE)
        add(SETTINGS_CONTROL_LEVEL_SUBTITLE)
        add(SETTINGS_MEMORY_TITLE)
        add(SETTINGS_MEMORY_SUBTITLE)
        add(SETTINGS_MEMORY_MANAGE)
        add(MEMORY_EMPTY_TITLE)
        add(MEMORY_EMPTY_SUBTITLE)
        add(MEMORY_CLEAR_ACTION)
        add(MEMORY_DELETE_ACTION)
        add(SETTINGS_CONNECTIONS_TITLE)
        add(SETTINGS_CONNECTIONS_SUBTITLE)
        add(CONNECTION_CONNECTED_LABEL)
        add(CONNECTION_DISCONNECTED_LABEL)
        add(CONNECTION_CONNECT_ACTION)
        add(CONNECTION_DISCONNECT_ACTION)
        add(CONNECTIONS_EMPTY_TITLE)
        add(CONNECTIONS_EMPTY_SUBTITLE)
        add(SETTINGS_EXTENSIONS_TITLE)
        add(SETTINGS_EXTENSIONS_SUBTITLE)
        add(EXTENSIONS_EMPTY_TITLE)
        add(EXTENSIONS_EMPTY_SUBTITLE)
        add(SETTINGS_HISTORY_SUBTITLE)
        add(SETTINGS_TASKS_SUBTITLE)
        add(SETTINGS_TOOLS_SUBTITLE)
        add(HISTORY_EMPTY_TITLE)
        add(HISTORY_EMPTY_SUBTITLE)
        add(HISTORY_CLEAR_ACTION)
        add(TASKS_EMPTY_TITLE)
        add(TASKS_EMPTY_SUBTITLE)
        add(TASK_STOP_ACTION)
        add(TOOLS_EMPTY_TITLE)
        add(TOOLS_EMPTY_SUBTITLE)
        add(TOOL_ENABLED_LABEL)
        add(TOOL_DISABLED_LABEL)
        add(SETTINGS_APPEARANCE_TITLE)
        add(SETTINGS_APPEARANCE_SUBTITLE)
        add(SETTINGS_VOICE_TITLE)
        add(SETTINGS_VOICE_SUBTITLE)
        add(SETTINGS_NOTIFICATIONS_TITLE)
        add(SETTINGS_NOTIFICATIONS_SUBTITLE)
        add(SETTINGS_LANGUAGE_TITLE)
        add(SETTINGS_LANGUAGE_VALUE)
        add(APPROVAL_HEADER)
        add(APPROVAL_SUBTITLE)
        add(APPROVAL_CONFIRM_BTN)
        add(APPROVAL_CANCEL_BTN)
        add(SETTINGS_COUNCIL_TITLE)
        add(SETTINGS_COUNCIL_SUBTITLE)
        add(COUNCIL_REFRESH_ACTION)
        add(COUNCIL_PICK_FILE_ACTION)
        add(COUNCIL_LOADING_LABEL)
        add(COUNCIL_EMPTY_TITLE)
        add(COUNCIL_EMPTY_SUBTITLE)
        add(COUNCIL_INPUT_PLACEHOLDER)
        add(COUNCIL_USER_SENDER_LABEL)
        DrawerNavItem.entries.forEach { add(drawerItemLabel(it)) }
        SettingsSection.entries.forEach { add(settingsSectionLabel(it)) }
        AppAppearanceMode.entries.forEach { add(appearanceModeLabel(it)) }
        PhoneControlLevel.entries.forEach {
            add(phoneControlLevelTitle(it))
            add(phoneControlLevelDescription(it))
        }
        ModelDownloadStatus.entries.forEach { add(modelDownloadStatusLabel(it)) }
        ActionRiskTier.entries.forEach { add(riskBadgeLabel(it)) }
        AgentTaskStatus.entries.forEach { add(taskStatusLabel(it)) }
    }
}