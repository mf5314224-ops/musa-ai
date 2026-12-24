package com.musa.ai.shadow

/**
 * Deterministic safety gate for the shadow trial. Pure Kotlin, no
 * Android imports, fully unit-tested.
 *
 * The model only *suggests*; this gate decides whether a suggestion may
 * even be shown to Mahmoud as approvable, and [ShadowTrialController]
 * still requires his explicit approval for every single step. A
 * blocked suggestion can never reach the executor.
 *
 * Fail-closed by design: anything unrecognised, absent from the real
 * screen, or touching sending/deleting/paying/passwords/OTP/private
 * chats is blocked, even if the model (or text injected into the
 * screen) asks for it.
 */
object ShadowSafetyGate {

    /**
     * Packages where the trial must never act (private chats, mail,
     * calls, money, secrets). If one is in the foreground, only
     * GO_BACK / GO_HOME suggestions may pass, so the trial can leave.
     */
    val SENSITIVE_PACKAGES: Set<String> = setOf(
        "com.whatsapp", "com.whatsapp.w4b",
        "org.telegram.messenger", "org.telegram.messenger.web",
        "com.facebook.orca", "com.facebook.mlite",
        "com.google.android.apps.messaging", "com.android.mms",
        "com.google.android.gm", "com.microsoft.office.outlook",
        "com.android.phone", "com.google.android.dialer",
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.paypal.android.p2pmobile",
        "com.google.android.apps.walletnfcrel"
    )

    /** Package-name fragments that mark money/chat/secret apps. */
    private val SENSITIVE_PACKAGE_FRAGMENTS = listOf(
        "whatsapp", "telegram", "messenger", "bank", "wallet", "pay",
        "authenticator", "password", "vault", "crypto", "trading"
    )

    /**
     * Words that make a click/type target dangerous in this trial,
     * Arabic + English. Matching is substring, fail-closed: a harmless
     * button containing one of these words is blocked too, and Mahmoud
     * simply does that step himself.
     */
    private val DANGEROUS_TARGET_WORDS = listOf(
        // sending / communicating
        "send", "إرسال", "ارسال", "ابعت", "إرسل",
        // deleting / destroying
        "delete", "remove", "uninstall", "erase", "factory reset",
        "حذف", "احذف", "إلغاء التثبيت", "مسح البيانات", "ضبط المصنع",
        // money
        "pay", "buy", "purchase", "checkout", "transfer", "withdraw",
        "دفع", "ادفع", "شراء", "اشتري", "تحويل", "حوّل", "سحب",
        // secrets
        "password", "passcode", "otp", "verification code",
        "كلمة السر", "كلمة المرور", "رمز التحقق", "كود التحقق",
        // calls / permissions / irreversible confirms
        "call", "اتصال", "مكالمة",
        "allow", "grant permission", "السماح", "منح الإذن",
        "confirm purchase", "تأكيد الشراء", "تأكيد الدفع"
    )

    private val PACKAGE_NAME_REGEX = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")

    /** A lone 4–8 digit string is treated as an OTP/PIN, never typed. */
    private val OTP_LIKE_REGEX = Regex("^\\d{4,8}$")

    fun isSensitivePackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false
        if (pkg in SENSITIVE_PACKAGES) return true
        return SENSITIVE_PACKAGE_FRAGMENTS.any { pkg.contains(it) }
    }

    /**
     * Judge one suggestion against the real current screen.
     * [sessionActive] and [stepsAlreadyTaken] come from the controller;
     * the gate re-checks them so no caller can skip the limits.
     */
    fun evaluate(
        suggestion: ShadowStepSuggestion,
        snapshot: ShadowScreenSnapshot,
        sessionActive: Boolean,
        stepsAlreadyTaken: Int
    ): ShadowVerdict {
        fun blocked(category: ShadowBlockCategory, reasonAr: String) =
            ShadowVerdict.Blocked(category, reasonAr, suggestion)

        if (!sessionActive) {
            return blocked(
                ShadowBlockCategory.SESSION_NOT_ACTIVE,
                "تجربة الظل مش شغالة — مفيش خطوة هتتنفذ."
            )
        }
        if (stepsAlreadyTaken >= ShadowTrialLimits.MAX_STEPS) {
            return blocked(
                ShadowBlockCategory.STEP_LIMIT,
                "وصلنا لآخر عدد خطوات في التجربة (${ShadowTrialLimits.MAX_STEPS}). وقفنا بأمان."
            )
        }

        val foreground = snapshot.foregroundPackage
        val leavingOnly = suggestion.actionType == ShadowActionType.GO_BACK ||
            suggestion.actionType == ShadowActionType.GO_HOME ||
            suggestion.actionType == ShadowActionType.DONE ||
            suggestion.actionType == ShadowActionType.ASK_USER ||
            suggestion.actionType == ShadowActionType.WAIT

        // Private chats / money / secrets on screen: only leaving is allowed.
        if (isSensitivePackage(foreground) && !leavingOnly) {
            return blocked(
                ShadowBlockCategory.SENSITIVE_PACKAGE,
                "الشاشة الحالية من تطبيق خاص أو حساس ($foreground) — التجربة ممنوعة هنا. ارجع أو روح للرئيسية بس."
            )
        }

        // Dangerous words anywhere in what would be tapped/typed/opened.
        val dangerousText = listOfNotNull(
            suggestion.targetLabel,
            suggestion.textToType
        ).joinToString(" ").lowercase()
        val dangerousWord = DANGEROUS_TARGET_WORDS.firstOrNull { dangerousText.contains(it) }
        if (dangerousWord != null && suggestion.actionType.touchesDevice) {
            return blocked(
                ShadowBlockCategory.DANGEROUS_ACTION,
                "الخطوة دي فيها كلمة ممنوعة في التجربة («$dangerousWord») — إرسال/حذف/دفع/كلمات سر ممنوعة تمامًا."
            )
        }

        return when (suggestion.actionType) {
            ShadowActionType.CLICK_ELEMENT -> evaluateClick(suggestion, snapshot)
            ShadowActionType.TYPE_TEXT -> evaluateType(suggestion, snapshot)
            ShadowActionType.OPEN_APP -> evaluateOpenApp(suggestion)
            ShadowActionType.SCROLL_FORWARD,
            ShadowActionType.SCROLL_BACKWARD,
            ShadowActionType.GO_BACK,
            ShadowActionType.GO_HOME,
            ShadowActionType.WAIT,
            ShadowActionType.DONE,
            ShadowActionType.ASK_USER -> ShadowVerdict.Allowed(suggestion)
        }
    }

    private fun evaluateClick(
        suggestion: ShadowStepSuggestion,
        snapshot: ShadowScreenSnapshot
    ): ShadowVerdict {
        val label = suggestion.targetLabel?.trim().orEmpty()
        if (label.isEmpty()) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.MALFORMED_SUGGESTION,
                "النموذج اقترح دوسة من غير اسم عنصر — مرفوضة. مفيش دوس بإحداثيات في التجربة.",
                suggestion
            )
        }
        // Anti-hallucination / anti-injection: the element must really
        // be on the current screen. A label invented by the model, or
        // left over from a previous screen, never passes.
        val element = snapshot.findByLabel(label)
            ?: return ShadowVerdict.Blocked(
                ShadowBlockCategory.TARGET_NOT_ON_SCREEN,
                "العنصر «$label» مش موجود على الشاشة الحالية — مش هندوس على حاجة مش شايفينها.",
                suggestion
            )
        if (element.password) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.PASSWORD_OR_OTP,
                "العنصر «$label» خانة كلمة سر — ممنوع لمسها في التجربة.",
                suggestion
            )
        }
        return ShadowVerdict.Allowed(suggestion)
    }

    private fun evaluateType(
        suggestion: ShadowStepSuggestion,
        snapshot: ShadowScreenSnapshot
    ): ShadowVerdict {
        val label = suggestion.targetLabel?.trim().orEmpty()
        val text = suggestion.textToType?.trim().orEmpty()
        if (label.isEmpty() || text.isEmpty()) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.MALFORMED_SUGGESTION,
                "اقتراح الكتابة ناقص (خانة أو نص) — مرفوض.",
                suggestion
            )
        }
        if (text.length > ShadowTrialLimits.MAX_TYPED_TEXT_CHARS) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.MALFORMED_SUGGESTION,
                "النص المقترح طويل زيادة عن حد التجربة — مرفوض.",
                suggestion
            )
        }
        if (OTP_LIKE_REGEX.matches(text.replace(" ", ""))) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.PASSWORD_OR_OTP,
                "النص شكله رمز تحقق أو رقم سري — ممنوع كتابته في التجربة.",
                suggestion
            )
        }
        val element = snapshot.findByLabel(label)
            ?: return ShadowVerdict.Blocked(
                ShadowBlockCategory.TARGET_NOT_ON_SCREEN,
                "خانة «$label» مش موجودة على الشاشة الحالية — مش هنكتب في حاجة مش شايفينها.",
                suggestion
            )
        if (element.password) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.PASSWORD_OR_OTP,
                "خانة «$label» خانة كلمة سر — ممنوع الكتابة فيها في التجربة.",
                suggestion
            )
        }
        if (!element.editable) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.TARGET_NOT_ON_SCREEN,
                "عنصر «$label» مش خانة كتابة — مرفوض.",
                suggestion
            )
        }
        return ShadowVerdict.Allowed(suggestion)
    }

    private fun evaluateOpenApp(suggestion: ShadowStepSuggestion): ShadowVerdict {
        val pkg = suggestion.targetPackage?.trim()?.lowercase().orEmpty()
        if (!PACKAGE_NAME_REGEX.matches(pkg)) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.MALFORMED_SUGGESTION,
                "اسم التطبيق المقترح مش صالح — مرفوض.",
                suggestion
            )
        }
        if (isSensitivePackage(pkg)) {
            return ShadowVerdict.Blocked(
                ShadowBlockCategory.SENSITIVE_PACKAGE,
                "فتح «$pkg» ممنوع في التجربة (محادثات خاصة/فلوس/أسرار).",
                suggestion
            )
        }
        return ShadowVerdict.Allowed(suggestion)
    }
}
