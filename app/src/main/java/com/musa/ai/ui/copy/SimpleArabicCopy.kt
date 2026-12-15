package com.musa.ai.ui.copy

import com.musa.ai.agent.ActionRiskTier

object SimpleArabicCopy {
    const val APP_NAME = "موسى"
    const val STATUS_READY = "جاهز للمساعدة"
    const val STATUS_THINKING = "يكتب الرد..."
    const val NEW_CHAT = "محادثة جديدة"

    const val WELCOME_TITLE = "أهلًا بك في موسى"
    const val WELCOME_SUBTITLE = "اسألني أي سؤال أو اطلب مني مساعدتك في مهامك اليومية."
    const val INPUT_PLACEHOLDER = "اكتب سؤالك هنا..."
    const val SEND_CONTENT_DESC = "إرسال"

    val STARTER_SUGGESTIONS: List<String> = listOf(
        "لخّص لي أفكار يومي في نقاط بسيطة",
        "ساعدني أكتب رسالة مهذبة وسريعة",
        "اقترح لي خطة سريعة لإنجاز مهامي"
    )

    const val APPROVAL_HEADER = "تأكيد قبل التنفيذ"
    const val APPROVAL_SUBTITLE = "لن يقوم موسى بهذه الخطوة إلا بعد موافقتك."
    const val APPROVAL_CONFIRM_BTN = "موافق"
    const val APPROVAL_CANCEL_BTN = "إلغاء"

    fun riskBadgeLabel(tier: ActionRiskTier): String = when (tier) {
        ActionRiskTier.READ_ONLY -> "اطّلاع فقط"
        ActionRiskTier.MUTATING -> "خطوة على جهازك"
        ActionRiskTier.EXTERNAL_COMM -> "تواصل مع الآخرين"
        ActionRiskTier.DESTRUCTIVE -> "إجراء مهم يحتاج انتباهك"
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

    /**
     * يزيل أي رموز داخلية أو مسارات تقنية لو وصلت بالخطأ في ملخص الطلب.
     */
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
        add(NEW_CHAT)
        add(WELCOME_TITLE)
        add(WELCOME_SUBTITLE)
        add(INPUT_PLACEHOLDER)
        add(SEND_CONTENT_DESC)
        addAll(STARTER_SUGGESTIONS)
        add(APPROVAL_HEADER)
        add(APPROVAL_SUBTITLE)
        add(APPROVAL_CONFIRM_BTN)
        add(APPROVAL_CANCEL_BTN)
        ActionRiskTier.entries.forEach { add(riskBadgeLabel(it)) }
    }
}
