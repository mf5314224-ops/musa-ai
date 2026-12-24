package com.musa.ai.ui.home

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.control.MusaAccessibilityService
import com.musa.ai.ui.copy.SimpleArabicCopy
import java.util.Locale
import java.util.UUID

data class SavedImageItem(
    val id: String,
    val title: String,
    val uriString: String,
    val timeLabel: String
)

data class LibrarySavedItem(
    val id: String,
    val title: String,
    val content: String,
    val timeLabel: String
)

data class WorkspaceProject(
    val id: String,
    val name: String,
    val instruction: String,
    val conversationCount: Int = 0
)

data class PendingAttachment(
    val id: String,
    val displayName: String,
    val uriString: String,
    val isImage: Boolean
)

data class StoredConversation(
    val entry: ChatHistoryEntry,
    val messages: List<SimpleChatMessage>,
    val projectId: String? = null
)

data class MusaUserPreferencesSnapshot(
    val selectedModelId: String = "local:qwen3.5-4b",
    val selectedCloudModelId: String = DefaultCloudModels.first().id,
    val profileDisplayName: String = "محمود",
    val customInstructions: String = "",
    val accountPlanLabel: String = SimpleArabicCopy.ACCOUNT_PLAN_FREE,
    val isMemoryEnabled: Boolean = true,
    val isPhoneControlEnabled: Boolean = true,
    val phoneControlLevel: PhoneControlLevel = PhoneControlLevel.ASK_EVERY_STEP,
    val appearanceMode: AppAppearanceMode = AppAppearanceMode.DARK
)

/* --- 1. محرك المحادثة وتوجيه النماذج --- */

interface ChatInferenceBackend {
    suspend fun generateReply(
        prompt: String,
        model: ModelOption,
        customInstructions: String,
        projectContext: WorkspaceProject?,
        memoryNotes: List<MemoryNoteEntry>,
        attachments: List<PendingAttachment>
    ): String
}

class LocalFirstChatBackend(
    private val delegate: (suspend (String, String, String) -> String)? = null
) : ChatInferenceBackend {
    override suspend fun generateReply(
        prompt: String,
        model: ModelOption,
        customInstructions: String,
        projectContext: WorkspaceProject?,
        memoryNotes: List<MemoryNoteEntry>,
        attachments: List<PendingAttachment>
    ): String {
        val systemParts = buildList {
            if (customInstructions.isNotBlank()) add(customInstructions.trim())
            if (projectContext != null) add("المشروع الحالي: ${projectContext.name} — ${projectContext.instruction}")
            if (memoryNotes.isNotEmpty()) {
                add("تفضيلات محفوظة: " + memoryNotes.take(3).joinToString("؛ ") { it.content })
            }
        }
        val composedPrompt = buildString {
            if (attachments.isNotEmpty()) {
                append("مرفقات: ")
                append(attachments.joinToString("، ") { it.displayName })
                append("\n")
            }
            append(prompt.trim())
        }

        if (delegate != null) {
            return delegate.invoke(model.id, systemParts.joinToString("\n"), composedPrompt)
        }

        // لا ردّ مخترع: المحادثة الحقيقية تعمل عبر ChatViewModel في الشاشة
        // الرئيسية. هذا المسار لا يُستخدم في التطبيق إلا بمفوّض حقيقي.
        return "المحادثة الحقيقية تعمل من الشاشة الرئيسية، وهذا المسار غير مربوط بنموذج بعد."
    }
}

/* --- 2. منفّذ مهام وضع الوكيل المحروس بمستوى التحكم وبوابة الموافقة --- */

sealed interface AgentStepExecutionResult {
    data class Success(val detailMessage: String) : AgentStepExecutionResult
    data class Failed(val reason: String) : AgentStepExecutionResult
    data class AwaitingApproval(val request: PendingApprovalRequest) : AgentStepExecutionResult
}

interface RealAgentActionBridge {
    fun openApp(packageName: String): Boolean
    fun openAppByName(query: String): Pair<Boolean, String> = false to "البحث عن التطبيقات غير متاح."
    fun readScreenTexts(): List<String> = emptyList()
    /** Foreground package for the stage-1 screen-map; null if unknown. */
    fun currentPackageName(): String? = null
    fun tapAt(x: Float, y: Float): Boolean
    fun typeIntoFirstEditable(text: String): Boolean
    fun tapByText(text: String): Boolean = false
    fun scrollDown(): Boolean = false
}

class AccessibilityRealAgentActionBridge(
    private val appContext: Context? = null
) : RealAgentActionBridge {
    override fun openApp(packageName: String): Boolean {
        val ctx = appContext
        if (ctx != null) {
            val pm = ctx.packageManager
            val primary = pm.getLaunchIntentForPackage(packageName)
            val fallback = if (primary == null) {
                android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                    addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    setPackage(packageName)
                }.takeIf { pm.resolveActivity(it, 0) != null }
            } else null
            val intent = (primary ?: fallback)?.apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent != null) {
                return runCatching { ctx.startActivity(intent); true }.getOrDefault(false)
            }
        }
        val service = MusaAccessibilityService.connectedInstance ?: return false
        return service.openApp(packageName)
    }


    override fun readScreenTexts(): List<String> =
        MusaAccessibilityService.connectedInstance?.readCurrentScreenTexts() ?: emptyList()

    override fun currentPackageName(): String? =
        MusaAccessibilityService.connectedInstance?.currentPackage()

    override fun openAppByName(query: String): Pair<Boolean, String> {
        val ctx = appContext ?: return false to "لا يوجد سياق للبحث في التطبيقات."
        // بحث تقريبي بالاسم العربي/العامي (2026-12-19): «تلجرام» تلاقي
        // Telegram، لا مطابقة حرفية. تطبيع + أسماء عامية + تحويل صوتي
        // تقريبي + مسافة تحرير، واختيار الأقرب أو سؤال عند التعادل.
        fun norm(s: String): String = s.lowercase()
            .replace(Regex("[\u064B-\u065F\u0670\u0640]"), "")
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace('ى', 'ي').replace('ة', 'ه')
            .replace('ؤ', 'و').replace('ئ', 'ي')
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        fun compact(s: String): String = norm(s).replace(" ", "")
            .removePrefix("ال")
        fun arabicToLatin(s: String): String {
            val map = mapOf(
                'ا' to "a", 'ب' to "b", 'ت' to "t", 'ث' to "th", 'ج' to "g",
                'ح' to "h", 'خ' to "kh", 'د' to "d", 'ذ' to "z", 'ر' to "r",
                'ز' to "z", 'س' to "s", 'ش' to "sh", 'ص' to "s", 'ض' to "d",
                'ط' to "t", 'ظ' to "z", 'ع' to "a", 'غ' to "gh", 'ف' to "f",
                'ق' to "q", 'ك' to "k", 'ل' to "l", 'م' to "m", 'ن' to "n",
                'ه' to "h", 'و' to "w", 'ي' to "y", 'ة' to "a", 'ى' to "a"
            )
            return norm(s).map { map[it] ?: it.toString() }.joinToString("")
                .replace(" ", "")
        }
        fun editDistance(a: String, b: String): Int {
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1)
                cur[0] = i
                for (j in 1..b.length) {
                    cur[j] = minOf(
                        prev[j] + 1,
                        cur[j - 1] + 1,
                        prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                    )
                }
                prev = cur
            }
            return prev[b.length]
        }
        // درجة قرب 0..100 بين مصطلح بحث واسم تطبيق.
        fun closeness(term: String, label: String): Int {
            val t = compact(term)
            val l = compact(label)
            if (t.isEmpty() || l.isEmpty()) return 0
            if (t == l) return 100
            if (l.contains(t) || t.contains(l)) return 88
            if (l.startsWith(t) || t.startsWith(l)) return 82
            val dist = editDistance(t, l)
            val maxLen = maxOf(t.length, l.length)
            val ratio = 100 - (dist * 100 / maxLen)
            // كلمات مشتركة (اسم من كلمتين كتب المستخدم واحدة منهما)
            val termWords = norm(term).split(" ").filter { it.length > 2 }
            val labelWords = norm(label).split(" ").filter { it.length > 2 }
            val wordHit = termWords.any { tw ->
                labelWords.any { lw -> lw == tw || editDistance(tw, lw) <= 1 }
            }
            return maxOf(ratio, if (wordHit) 76 else 0)
        }
        val q = norm(query)
        if (q.isBlank()) return false to "اكتب اسم التطبيق بعد كلمة افتح."
        val pm = ctx.packageManager
        val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0).map {
            it.activityInfo.packageName to it.loadLabel(pm).toString()
        }.distinctBy { it.first }
        val aliases = mapOf(
            "كروم" to "chrome", "متصفح كروم" to "chrome", "جوجل كروم" to "chrome",
            "المتصفح" to "chrome", "متصفح" to "chrome",
            "واتساب" to "whatsapp", "واتس اب" to "whatsapp", "واتس" to "whatsapp",
            "يوتيوب" to "youtube", "يو تيوب" to "youtube",
            "فيسبوك" to "facebook", "فيس بوك" to "facebook", "فيس" to "facebook",
            "انستجرام" to "instagram", "انستا جرام" to "instagram", "انستا" to "instagram",
            "تيليجرام" to "telegram", "تليجرام" to "telegram", "تلجرام" to "telegram",
            "تليقرام" to "telegram", "تلغرام" to "telegram",
            "جيميل" to "gmail", "بريد" to "gmail", "ايميل" to "gmail",
            "امازون" to "amazon", "أمازون" to "amazon",
            "تيك توك" to "tiktok", "تيكتوك" to "tiktok",
            "سناب شات" to "snapchat", "سناب" to "snapchat",
            "تويتر" to "twitter", "نتفليكس" to "netflix", "سبوتيفاي" to "spotify",
            "الكاميرا" to "camera", "كاميرا" to "camera",
            "الصور" to "photos", "صور" to "photos", "المعرض" to "gallery",
            "الخرائط" to "maps", "خرايط" to "maps", "خرائط" to "maps",
            "الملفات" to "files", "ملفات" to "files",
            "الإعدادات" to "settings", "الاعدادات" to "settings", "اعدادات" to "settings",
            "الهاتف" to "phone", "اتصال" to "phone", "الرسائل" to "messages",
            "رسايل" to "messages", "جهات الاتصال" to "contacts", "الاسماء" to "contacts",
            "الساعة" to "clock", "المنبه" to "clock", "الحاسبة" to "calculator",
            "الة حاسبة" to "calculator", "المتجر" to "play store", "بلاي ستور" to "play store",
            "الموسيقى" to "music", "موسيقى" to "music"
        )
        val terms = linkedSetOf<String>()
        terms.add(q)
        aliases[q]?.let { terms.add(it) }
        q.split(" ").forEach { word -> aliases[word]?.let { terms.add(it) } }
        // تحويل صوتي تقريبي: تلجرام -> tlgram قريبة من telegram بمسافة صغيرة.
        val latin = arabicToLatin(q)
        if (latin.isNotBlank() && latin != compact(q)) terms.add(latin)
        // درجة كل تطبيق: أفضل قرب لأي مصطلح مع اسمه أو آخر جزء من حزمته.
        val scored = apps.map { (pkg, label) ->
            val packageTail = pkg.substringAfterLast('.')
            val score = terms.maxOf { term ->
                maxOf(closeness(term, label), closeness(term, packageTail))
            }
            Triple(pkg, label, score)
        }.filter { it.third >= 62 }.sortedByDescending { it.third }
        if (scored.isEmpty())
            return false to "ملقيتش تطبيق قريب من «$query» على التليفون. اكتب اسمه بطريقة تانية؟"
        val best = scored.first()
        val second = scored.getOrNull(1)
        if (second != null && best.third < 88 && second.third >= best.third - 4 &&
            second.second != best.second
        ) {
            return false to "لقيت أكتر من تطبيق قريب من «$query»: " +
                scored.take(4).joinToString("، ") { it.second } +
                ". أي واحد تقصد أفتحه؟"
        }
        return if (openApp(best.first)) true to "تم فتح ${best.second}."
        else false to "تعذّر فتح ${best.second}."
    }

    override fun tapAt(x: Float, y: Float): Boolean {
        val service = MusaAccessibilityService.connectedInstance ?: return false
        return service.tapAt(x, y)
    }

    override fun typeIntoFirstEditable(text: String): Boolean {
        val service = MusaAccessibilityService.connectedInstance ?: return false
        return service.typeIntoFirstEditable(text)
    }

    override fun tapByText(text: String): Boolean {
        val service = MusaAccessibilityService.connectedInstance ?: return false
        return service.clickByText(text)
    }

    override fun scrollDown(): Boolean {
        val service = MusaAccessibilityService.connectedInstance ?: return false
        return service.scrollForward(null)
    }
}

sealed interface AgentExecutionOutcome {
    data class CompletedImmediately(val replyText: String) : AgentExecutionOutcome
    data class RequiresApproval(
        val request: PendingApprovalRequest,
        val waitingReplyText: String
    ) : AgentExecutionOutcome
    data class BlockedByControlSetting(val replyText: String) : AgentExecutionOutcome
    data class FailedImmediately(val replyText: String) : AgentExecutionOutcome
}

interface AgentTaskExecutor {
    fun planTask(
        taskId: String,
        commandText: String,
        isPhoneControlEnabled: Boolean,
        controlLevel: PhoneControlLevel
    ): AgentExecutionOutcome

    fun executeApproved(request: PendingApprovalRequest): String
}

class GuardedAgentTaskExecutor(
    private val realActionRunner: ((PendingApprovalRequest) -> String)? = null,
    private val actionBridge: RealAgentActionBridge = AccessibilityRealAgentActionBridge()
) : AgentTaskExecutor {

private fun isOpenAppOnlyCommand(commandText: String, targetPackage: String): Boolean {
    val lower = commandText.trim().lowercase()
    val hasOpenVerb = lower.contains("افتح") || lower.contains("شغّل") ||
        lower.contains("شغل") || lower.startsWith("open ")
    val hasRisky = listOf(
        "ابعت", "أرسل", "ارسل", "إرسال", "send", "اكتب", "أدخل", "type", "write",
        "شراء", "تحويل", "دفع", "pay", "حذف", "مسح", "delete", "remove",
        "كلمة المرور", "رمز التحقق", "password", "otp"
    ).any { lower.contains(it) }
    val hasPackage = targetPackage.startsWith("com.") || targetPackage.startsWith("org.")
    return hasOpenVerb && hasPackage && !hasRisky
}

private fun isDangerousCommand(commandText: String, riskTier: ActionRiskTier): Boolean {
    val lower = commandText.lowercase()
    val dangerousKeywords = listOf(
        "إرسال", "ارسل", "أرسل", "send",
        "دفع", "تحويل", "شراء", "pay", "checkout",
        "حذف", "مسح", "إزالة", "delete", "remove",
        "كلمة المرور", "رمز التحقق", "قفل الشاشة", "الأمان", "permission", "password", "security"
    )
    return riskTier == ActionRiskTier.DESTRUCTIVE ||
        riskTier == ActionRiskTier.EXTERNAL_COMM ||
        dangerousKeywords.any { lower.contains(it) }
}

fun executeGuardedStep(
    request: PendingApprovalRequest,
    actionBridge: RealAgentActionBridge,
    alreadyApproved: Boolean
): AgentStepExecutionResult {
    val openOnly = isOpenAppOnlyCommand(request.summaryAr, request.targetAppOrResource.trim())
    if (!openOnly && !MusaAccessibilityService.isServiceConnected()) {
        return AgentStepExecutionResult.Failed(
            "خدمة إمكانية الوصول غير مفعّلة حاليًا، لذلك لم يتم تنفيذ أي خطوة على الهاتف."
        )
    }

    val lowerSummary = request.summaryAr.lowercase()
    if (listOf("كلمة المرور", "رمز التحقق", "password", "otp").any { lowerSummary.contains(it) }) {
        return AgentStepExecutionResult.Failed(
            "ممنوع تنفيذ كلمات المرور أو أكواد التحقق تلقائيًا. أدخلها بنفسك."
        )
    }
    val isDangerous = !openOnly && isDangerousCommand(request.summaryAr, request.riskTier)
    if (isDangerous && !alreadyApproved) {
        return AgentStepExecutionResult.AwaitingApproval(request)
    }

    val target = request.targetAppOrResource.trim()
    val summaryLower = request.summaryAr.lowercase()

    val ok = when {
        target.startsWith("com.") || target.startsWith("org.") -> {
            actionBridge.openApp(target)
        }
        summaryLower.contains("اكتب") || summaryLower.contains("أدخل") || summaryLower.contains("type") -> {
            val quoted = Regex("[\"«](.+?)[\"»]").find(request.summaryAr)?.groupValues?.get(1)
            if (quoted.isNullOrBlank()) false else actionBridge.typeIntoFirstEditable(quoted)
        }
        else -> false
    }

    return if (ok) {
        AgentStepExecutionResult.Success(
            "تم تنفيذ الخطوة على ${SimpleArabicCopy.friendlyTargetName(target)} عبر خدمة إمكانية الوصول."
        )
    } else {
        AgentStepExecutionResult.Failed(
            "تعذّر إتمام الخطوة على ${SimpleArabicCopy.friendlyTargetName(target)} عبر خدمة إمكانية الوصول."
        )
    }
}

    override fun planTask(
        taskId: String,
        commandText: String,
        isPhoneControlEnabled: Boolean,
        controlLevel: PhoneControlLevel
    ): AgentExecutionOutcome {
        if (!isPhoneControlEnabled) {
            return AgentExecutionOutcome.BlockedByControlSetting(
                "التحكم بالهاتف متوقف حاليًا. يمكنك تفعيله من الإعدادات ثم إعادة المحاولة."
            )
        }

        val trimmedCommand = commandText.trim()
        val openMatch = Regex("^(افتح|شغّل|شغل|open)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(trimmedCommand)
        if (openMatch != null && !listOf("ابعت", "أرسل", "حذف", "دفع")
                .any { trimmedCommand.lowercase().contains(it) }) {
            val rest = openMatch.groupValues[2].trim()
            // مهمة مركبة: افتح X وابحث عن Y / واكتب Y
            val compound = Regex("^(.+?)\\s+(?:وابحث عن|وابحث|ابحث عن|واكتب|اكتب)\\s+(.+)$")
                .find(rest)
            if (compound != null) {
                val appQuery = compound.groupValues[1].trim()
                val searchText = compound.groupValues[2].trim().trim('"', '«', '»')
                val (opened, openMessage) = actionBridge.openAppByName(appQuery)
                if (!opened) return AgentExecutionOutcome.FailedImmediately(openMessage)
                Thread.sleep(1800)
                val typed = actionBridge.typeIntoFirstEditable(searchText)
                return if (typed) {
                    // رد بسيط بلا تفريغ تقني لعناصر الشاشة.
                    AgentExecutionOutcome.CompletedImmediately(
                        "$openMessage وكتبت «$searchText» في خانة البحث."
                    )
                } else {
                    AgentExecutionOutcome.FailedImmediately(
                        "$openMessage لكن لم أجد خانة كتابة للبحث. فعّل إمكانية الوصول وجرّب تاني."
                    )
                }
            }
            val (ok, message) = actionBridge.openAppByName(rest)
            return if (ok) AgentExecutionOutcome.CompletedImmediately(message)
            else AgentExecutionOutcome.FailedImmediately(message)
        }
        // بحث مباشر في التطبيق الحالي
        val searchMatch = Regex("^(?:ابحث عن|ابحث|دور على)\\s+(.+)$").find(trimmedCommand)
        if (searchMatch != null) {
            val searchText = searchMatch.groupValues[1].trim().trim('"', '«', '»')
            val typed = actionBridge.typeIntoFirstEditable(searchText)
            return if (typed) AgentExecutionOutcome.CompletedImmediately(
                "كتبت «$searchText» في خانة البحث."
            ) else AgentExecutionOutcome.FailedImmediately(
                "لم أجد خانة كتابة للبحث على الشاشة الحالية."
            )
        }
        if (trimmedCommand.contains("اقرأ الشاشة") || trimmedCommand.contains("اقرا الشاشة")) {
            val texts = actionBridge.readScreenTexts()
            return if (texts.isEmpty()) AgentExecutionOutcome.FailedImmediately(
                "لم أجد نصوصًا واضحة على الشاشة الحالية، أو خدمة إمكانية الوصول غير مفعّلة."
            ) else AgentExecutionOutcome.CompletedImmediately(
                "نصوص الشاشة الحالية:\n" + texts.joinToString("\n• ", prefix = "• ")
            )
        }

        val normalized = commandText.lowercase()
        val detectedTarget = when {
            normalized.contains("واتساب") || normalized.contains("whatsapp") -> "com.whatsapp"
            normalized.contains("تيليجرام") || normalized.contains("telegram") -> "org.telegram.messenger"
            normalized.contains("رسالة") || normalized.contains("ابعت") || normalized.contains("أرسل") -> "com.android.mms"
            normalized.contains("إعدادات") || normalized.contains("واي فاي") || normalized.contains("السطوع") -> "com.android.settings"
            normalized.contains("اتصال") || normalized.contains("هاتف") -> "com.android.dialer"
            normalized.contains("المتصفح") || normalized.contains("كروم") || normalized.contains("chrome") -> "com.android.chrome"
            normalized.contains("الكاميرا") || normalized.contains("camera") -> "com.android.camera"
            normalized.contains("يوتيوب") || normalized.contains("youtube") -> "com.google.android.youtube"
            normalized.contains("الملفات") || normalized.contains("files") -> "com.android.documentsui"
            normalized.contains("البريد") || normalized.contains("gmail") || normalized.contains("جيميل") -> "com.google.android.gm"
            normalized.contains("الخرائط") || normalized.contains("maps") -> "com.google.android.apps.maps"
            normalized.contains("الصور") || normalized.contains("المعرض") || normalized.contains("photos") -> "com.google.android.apps.photos"
            normalized.contains("جهات الاتصال") || normalized.contains("contacts") -> "com.google.android.contacts"
            normalized.contains("الساعة") || normalized.contains("المنبه") || normalized.contains("clock") -> "com.google.android.deskclock"
            normalized.contains("الآلة الحاسبة") || normalized.contains("الحاسبة") || normalized.contains("calculator") -> "com.google.android.calculator"
            else -> "system"
        }

        val riskTier = when {
            normalized.contains("حذف") || normalized.contains("مسح") || normalized.contains("إلغاء تثبيت") ->
                ActionRiskTier.DESTRUCTIVE
            isOpenAppOnlyCommand(commandText, detectedTarget) ->
                ActionRiskTier.MUTATING
            detectedTarget in setOf("com.whatsapp", "org.telegram.messenger", "com.android.mms", "com.android.dialer") ->
                ActionRiskTier.EXTERNAL_COMM
            normalized.contains("تفقّد") || normalized.contains("اقرأ") || normalized.contains("لخّص") ->
                ActionRiskTier.READ_ONLY
            else -> ActionRiskTier.MUTATING
        }

        if (controlLevel == PhoneControlLevel.OBSERVE_ONLY) {
            val friendlyTarget = SimpleArabicCopy.friendlyTargetName(detectedTarget)
            return AgentExecutionOutcome.CompletedImmediately(
                "وضع الاطّلاع فقط مفعّل: يمكنك فتح $friendlyTarget وتنفيذ «${SimpleArabicCopy.cleanUserSummary(commandText)}» يدويًا دون لمس الجهاز تلقائيًا."
            )
        }

        val mustAskApproval = !isOpenAppOnlyCommand(commandText, detectedTarget) &&
            (isDangerousCommand(commandText, riskTier) || when (controlLevel) {
            PhoneControlLevel.ASK_EVERY_STEP -> riskTier != ActionRiskTier.READ_ONLY
            PhoneControlLevel.ASK_IMPORTANT_ONLY ->
                riskTier == ActionRiskTier.EXTERNAL_COMM ||
                    riskTier == ActionRiskTier.DESTRUCTIVE ||
                    detectedTarget == "com.android.settings"
            PhoneControlLevel.OBSERVE_ONLY -> false
        })

        if (!mustAskApproval) {
            val directRequest = PendingApprovalRequest(
                requestId = "direct-$taskId",
                toolName = "device_guarded_step",
                targetAppOrResource = detectedTarget,
                summaryAr = SimpleArabicCopy.cleanUserSummary(commandText),
                redactedArgsPreview = "",
                riskTier = riskTier,
                createdAtMs = System.currentTimeMillis()
            )
            return when (val result = executeGuardedStep(directRequest, actionBridge, alreadyApproved = false)) {
                is AgentStepExecutionResult.Success ->
                    AgentExecutionOutcome.CompletedImmediately(result.detailMessage)
                is AgentStepExecutionResult.Failed ->
                    AgentExecutionOutcome.FailedImmediately(result.reason)
                is AgentStepExecutionResult.AwaitingApproval ->
                    AgentExecutionOutcome.RequiresApproval(
                        result.request,
                        "المهمة جاهزة وبانتظار موافقتك قبل التنفيذ."
                    )
            }
        }

        val request = PendingApprovalRequest(
            requestId = "approval-$taskId-${UUID.randomUUID().toString().take(6)}",
            toolName = "device_guarded_step",
            targetAppOrResource = detectedTarget,
            summaryAr = SimpleArabicCopy.cleanUserSummary(commandText),
            redactedArgsPreview = "",
            riskTier = riskTier,
            createdAtMs = System.currentTimeMillis()
        )
        return AgentExecutionOutcome.RequiresApproval(
            request = request,
            waitingReplyText = "المهمة جاهزة وبانتظار موافقتك قبل التنفيذ."
        )
    }

    override fun executeApproved(request: PendingApprovalRequest): String {
        if (realActionRunner != null) {
            return realActionRunner.invoke(request)
        }
        return when (val result = executeGuardedStep(request, actionBridge, alreadyApproved = true)) {
            is AgentStepExecutionResult.Success -> result.detailMessage
            is AgentStepExecutionResult.Failed -> result.reason
            is AgentStepExecutionResult.AwaitingApproval ->
                "المهمة ما زالت بانتظار موافقة صريحة ولم يتم تنفيذ أي خطوة."
        }
    }
}

/* --- 3. وحدة الصوت والميكروفون الحقيقية (إملاء + دردشة صوتية) --- */

interface VoiceInteractionController {
    fun startDictation(
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    )
    fun stopDictation()

    fun startVoiceChat(
        onUserUtterance: (String) -> Unit,
        onError: (String) -> Unit
    )
    fun speakReply(text: String)
    fun stopVoiceChat()
    fun release()
}

class AndroidVoiceInteractionController(
    context: Context
) : VoiceInteractionController {

    private val appContext = context.applicationContext
    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady: Boolean = false
    private var isVoiceChatActive: Boolean = false
    private var voiceRetries: Int = 0
    private var pendingUtterance: ((String) -> Unit)? = null
    private var pendingError: ((String) -> Unit)? = null

    private fun ensureTts() {
        if (textToSpeech != null) return
        textToSpeech = TextToSpeech(appContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                textToSpeech?.language = Locale("ar")
            }
        }
    }

    override fun startDictation(
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        listenOnce(continuousVoiceChat = false, onResult = onResult, onError = onError)
    }

    override fun stopDictation() {
        speechRecognizer?.stopListening()
    }

    override fun startVoiceChat(
        onUserUtterance: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        isVoiceChatActive = true
        voiceRetries = 0
        pendingUtterance = onUserUtterance
        pendingError = onError
        ensureTts()
        listenOnce(continuousVoiceChat = true, onResult = onUserUtterance, onError = onError)
    }

    override fun speakReply(text: String) {
        if (!isVoiceChatActive) return
        ensureTts()
        if (ttsReady) {
            textToSpeech?.setOnUtteranceProgressListener(
                object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) = resumeListening()
                    @Deprecated("deprecated")
                    override fun onError(utteranceId: String?) = resumeListening()
                }
            )
            textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "musa-voice-reply")
        } else {
            resumeListening()
        }
    }

    private fun resumeListening() {
        if (!isVoiceChatActive) return
        val onU = pendingUtterance ?: return
        val onE = pendingError ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (isVoiceChatActive) {
                voiceRetries = 0
                listenOnce(continuousVoiceChat = true, onResult = onU, onError = onE)
            }
        }
    }

    override fun stopVoiceChat() {
        isVoiceChatActive = false
        pendingUtterance = null
        pendingError = null
        speechRecognizer?.cancel()
        textToSpeech?.stop()
    }

    override fun release() {
        stopVoiceChat()
        speechRecognizer?.destroy()
        speechRecognizer = null
        textToSpeech?.shutdown()
        textToSpeech = null
        ttsReady = false
    }

    private fun listenOnce(
        continuousVoiceChat: Boolean,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            onError("خدمة التعرف على الصوت غير متاحة على هذا الجهاز.")
            return
        }
        speechRecognizer?.destroy()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
        speechRecognizer = recognizer

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                if (continuousVoiceChat && isVoiceChatActive && voiceRetries < 5) {
                    voiceRetries++
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        if (isVoiceChatActive) {
                            listenOnce(continuousVoiceChat = true, onResult = onResult, onError = onError)
                        }
                    }, 700)
                } else if (!continuousVoiceChat || isVoiceChatActive) {
                    onError("تعذّر التقاط الصوت بوضوح، حاول مرة أخرى.")
                }
            }

            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!spoken.isNullOrEmpty()) {
                    onResult(spoken)
                } else {
                    onError("لم يتم التقاط كلام واضح.")
                }
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        recognizer.startListening(intent)
    }
}

/* --- 4. مخزن محلي خفيف للمحادثات والتفضيلات والمشروعات (بدون DataStore) --- */

interface MusaLocalWorkspaceStore {
    fun loadPreferences(): MusaUserPreferencesSnapshot
    fun savePreferences(snapshot: MusaUserPreferencesSnapshot)
    fun loadConversations(): List<StoredConversation>
    fun saveConversation(conversation: StoredConversation)
    fun clearConversations()
    fun loadProjects(): List<WorkspaceProject>
    fun saveProjects(projects: List<WorkspaceProject>)
    fun loadLibraryItems(): List<LibrarySavedItem>
    fun saveLibraryItems(items: List<LibrarySavedItem>)
    fun loadSavedImages(): List<SavedImageItem>
    fun saveImages(items: List<SavedImageItem>)
    fun deleteConversation(conversationId: String) {}
    fun loadTasks(): List<AgentTaskEntry> = emptyList()
    fun saveTasks(tasks: List<AgentTaskEntry>) {}
    fun deleteTask(taskId: String) { saveTasks(loadTasks().filterNot { it.id == taskId }) }
}

class InMemoryWorkspaceStore(
    initialPrefs: MusaUserPreferencesSnapshot = MusaUserPreferencesSnapshot(),
    initialConversations: List<StoredConversation> = emptyList(),
    initialProjects: List<WorkspaceProject> = DefaultWorkspaceProjects,
    initialLibrary: List<LibrarySavedItem> = emptyList(),
    initialImages: List<SavedImageItem> = emptyList()
) : MusaLocalWorkspaceStore {
    private var prefs = initialPrefs
    private val conversations = linkedMapOf<String, StoredConversation>().apply {
        initialConversations.forEach { put(it.entry.id, it) }
    }
    private var projects = initialProjects.toList()
    private var library = initialLibrary.toList()
    private var images = initialImages.toList()

    override fun loadPreferences(): MusaUserPreferencesSnapshot = prefs
    override fun savePreferences(snapshot: MusaUserPreferencesSnapshot) { prefs = snapshot }
    override fun loadConversations(): List<StoredConversation> = conversations.values.toList().reversed()
    override fun saveConversation(conversation: StoredConversation) {
        conversations.remove(conversation.entry.id)
        conversations[conversation.entry.id] = conversation
    }
    override fun clearConversations() { conversations.clear() }
    override fun loadProjects(): List<WorkspaceProject> = projects
    override fun saveProjects(projects: List<WorkspaceProject>) { this.projects = projects.toList() }
    override fun loadLibraryItems(): List<LibrarySavedItem> = library
    override fun saveLibraryItems(items: List<LibrarySavedItem>) { library = items.toList() }
    override fun loadSavedImages(): List<SavedImageItem> = images
    override fun saveImages(items: List<SavedImageItem>) { images = items.toList() }
    override fun deleteConversation(conversationId: String) { conversations.remove(conversationId) }
    private var tasks: List<AgentTaskEntry> = emptyList()
    override fun loadTasks(): List<AgentTaskEntry> = tasks
    override fun saveTasks(tasks: List<AgentTaskEntry>) { this.tasks = tasks.toList() }
}

class SharedPrefsWorkspaceStore(
    context: Context
) : MusaLocalWorkspaceStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("musa_workspace_prefs", Context.MODE_PRIVATE)
    private val cache = InMemoryWorkspaceStore(
        initialPrefs = readPrefs(),
        initialConversations = decodeConversations(prefs.getString("conversations_blob", "") ?: ""),
        initialProjects = decodeProjects(prefs.getString("projects_blob", null)),
        initialLibrary = decodeLibrary(prefs.getString("library_blob", "") ?: ""),
        initialImages = decodeImages(prefs.getString("images_blob", "") ?: "")
    )

    private fun readPrefs(): MusaUserPreferencesSnapshot = MusaUserPreferencesSnapshot(
        selectedModelId = prefs.getString("selected_model_id", "local:qwen3.5-4b")
            ?: "local:qwen3.5-4b",
        selectedCloudModelId = prefs.getString("selected_cloud_model_id", DefaultCloudModels.first().id)
            ?: DefaultCloudModels.first().id,
        profileDisplayName = prefs.getString("profile_name", "محمود") ?: "محمود",
        customInstructions = prefs.getString("custom_instructions", "") ?: "",
        accountPlanLabel = prefs.getString("account_plan", SimpleArabicCopy.ACCOUNT_PLAN_FREE)
            ?: SimpleArabicCopy.ACCOUNT_PLAN_FREE,
        isMemoryEnabled = prefs.getBoolean("memory_enabled", true),
        isPhoneControlEnabled = prefs.getBoolean("phone_control_enabled", true),
        phoneControlLevel = prefs.getString("phone_control_level", PhoneControlLevel.ASK_EVERY_STEP.name)
            ?.let { raw -> PhoneControlLevel.entries.firstOrNull { it.name == raw } }
            ?: PhoneControlLevel.ASK_EVERY_STEP,
        appearanceMode = prefs.getString("appearance_mode", AppAppearanceMode.DARK.name)
            ?.let { raw -> AppAppearanceMode.entries.firstOrNull { it.name == raw } }
            ?: AppAppearanceMode.DARK
    )

    override fun loadPreferences(): MusaUserPreferencesSnapshot = readPrefs()

    override fun savePreferences(snapshot: MusaUserPreferencesSnapshot) {
        cache.savePreferences(snapshot)
        prefs.edit()
            .putString("selected_model_id", snapshot.selectedModelId)
            .putString("selected_cloud_model_id", snapshot.selectedCloudModelId)
            .putString("profile_name", snapshot.profileDisplayName)
            .putString("custom_instructions", snapshot.customInstructions)
            .putString("account_plan", snapshot.accountPlanLabel)
            .putBoolean("memory_enabled", snapshot.isMemoryEnabled)
            .putBoolean("phone_control_enabled", snapshot.isPhoneControlEnabled)
            .putString("phone_control_level", snapshot.phoneControlLevel.name)
            .putString("appearance_mode", snapshot.appearanceMode.name)
            .apply()
    }

    override fun loadConversations(): List<StoredConversation> = cache.loadConversations()
    override fun saveConversation(conversation: StoredConversation) {
        cache.saveConversation(conversation)
        prefs.edit().putString("conversations_blob", encodeConversations(cache.loadConversations())).apply()
    }
    override fun clearConversations() {
        cache.clearConversations()
        prefs.edit().putString("conversations_blob", "").apply()
    }
    override fun loadProjects(): List<WorkspaceProject> = cache.loadProjects()
    override fun saveProjects(projects: List<WorkspaceProject>) {
        cache.saveProjects(projects)
        prefs.edit().putString("projects_blob", encodeProjects(projects)).apply()
    }
    override fun loadLibraryItems(): List<LibrarySavedItem> = cache.loadLibraryItems()
    override fun saveLibraryItems(items: List<LibrarySavedItem>) {
        cache.saveLibraryItems(items)
        prefs.edit().putString("library_blob", encodeLibrary(items)).apply()
    }
    override fun loadSavedImages(): List<SavedImageItem> = cache.loadSavedImages()
    override fun saveImages(items: List<SavedImageItem>) {
        cache.saveImages(items)
        prefs.edit().putString("images_blob", encodeImages(items)).apply()
    }
    override fun deleteConversation(conversationId: String) {
        cache.deleteConversation(conversationId)
        prefs.edit().putString("conversations_blob", encodeConversations(cache.loadConversations())).apply()
    }
    override fun loadTasks(): List<AgentTaskEntry> =
        decodeTasks(prefs.getString("tasks_blob", "") ?: "")
    override fun saveTasks(tasks: List<AgentTaskEntry>) {
        prefs.edit().putString("tasks_blob", encodeTasks(tasks)).apply()
    }

    companion object {
        private const val F = "\u001F"
        private const val R = "\u001E"
        private const val M = "\u001D"
        private const val MF = "\u001C"
        private fun clean(s: String): String =
            s.replace(F, " ").replace(R, " ").replace(M, " ").replace(MF, " ")
        private fun fields(vararg v: String): String = v.joinToString(F) { clean(it) }

        fun encodeProjects(items: List<WorkspaceProject>): String =
            items.joinToString(R) { fields(it.id, it.name, it.instruction, it.conversationCount.toString()) }
        fun decodeProjects(raw: String?): List<WorkspaceProject> {
            if (raw == null) return DefaultWorkspaceProjects
            if (raw.isBlank()) return emptyList()
            return raw.split(R).mapNotNull { rec ->
                val p = rec.split(F)
                if (p.size < 3) null else WorkspaceProject(p[0], p[1], p[2], p.getOrNull(3)?.toIntOrNull() ?: 0)
            }
        }
        fun encodeLibrary(items: List<LibrarySavedItem>): String =
            items.joinToString(R) { fields(it.id, it.title, it.content, it.timeLabel) }
        fun decodeLibrary(raw: String): List<LibrarySavedItem> =
            if (raw.isBlank()) emptyList() else raw.split(R).mapNotNull { rec ->
                val p = rec.split(F); if (p.size < 4) null else LibrarySavedItem(p[0], p[1], p[2], p[3])
            }
        fun encodeImages(items: List<SavedImageItem>): String =
            items.joinToString(R) { fields(it.id, it.title, it.uriString, it.timeLabel) }
        fun decodeImages(raw: String): List<SavedImageItem> =
            if (raw.isBlank()) emptyList() else raw.split(R).mapNotNull { rec ->
                val p = rec.split(F); if (p.size < 4) null else SavedImageItem(p[0], p[1], p[2], p[3])
            }
        fun encodeTasks(items: List<AgentTaskEntry>): String =
            items.joinToString(R) { fields(it.id, it.title, it.status.name, it.timeLabel) }
        fun decodeTasks(raw: String): List<AgentTaskEntry> =
            if (raw.isBlank()) emptyList() else raw.split(R).mapNotNull { rec ->
                val p = rec.split(F)
                if (p.size < 4) null else AgentTaskEntry(
                    p[0], p[1],
                    AgentTaskStatus.entries.firstOrNull { it.name == p[2] } ?: AgentTaskStatus.COMPLETED,
                    p[3]
                )
            }
        fun encodeConversations(items: List<StoredConversation>): String =
            items.joinToString(R) { conv ->
                val msgs = conv.messages.joinToString(M) { m ->
                    listOf(clean(m.id), clean(m.text), m.isFromUser.toString(), m.isAgentTask.toString())
                        .joinToString(MF)
                }
                fields(conv.entry.id, conv.entry.title, conv.entry.lastMessagePreview,
                    conv.entry.timeLabel, conv.projectId ?: "") + F + msgs + F + conv.entry.isPinned.toString()
            }
        fun decodeConversations(raw: String): List<StoredConversation> =
            if (raw.isBlank()) emptyList() else raw.split(R).mapNotNull { rec ->
                val p = rec.split(F)
                if (p.size < 5) null else StoredConversation(
                    entry = ChatHistoryEntry(p[0], p[1], p[2], p[3], p.getOrNull(6)?.toBooleanStrictOrNull() ?: false),
                    messages = (p.getOrNull(5) ?: "").split(M).filter { it.isNotBlank() }.mapNotNull { mr ->
                        val mp = mr.split(MF)
                        if (mp.size < 4) null else SimpleChatMessage(
                            mp[0], mp[1], mp[2].toBooleanStrictOrNull() ?: false,
                            mp[3].toBooleanStrictOrNull() ?: false
                        )
                    },
                    projectId = p[4].ifBlank { null }
                )
            }
    }
}

val DefaultWorkspaceProjects: List<WorkspaceProject> = listOf(
    WorkspaceProject(
        id = "proj_daily",
        name = "مهامي اليومية",
        instruction = "رتّب الإجابات في نقاط قصيرة وعملية."
    ),
    WorkspaceProject(
        id = "proj_writing",
        name = "الرسائل والكتابة",
        instruction = "استخدم لغة عربية مهذبة ومختصرة."
    )
)