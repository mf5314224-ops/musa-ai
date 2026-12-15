package com.musa.ai.core.security

import com.musa.ai.BuildConfig
import com.musa.ai.shizuku.MusaShizukuDiagService
import java.util.Locale
import kotlin.math.pow

// Gemini Batch3 block 80, adapted to the real repo (2026-12-15):
// - com.musa.ai.core.prefs.* (AccentTheme / ConfirmationLevel /
//   UserSettingsSnapshot), data.local.OfflineCommandEntity and
//   BuildConfig.STRICT_NETWORK_TLS do not exist. Inputs are therefore a
//   self-contained [AuditSettingsSnapshot] + plain stored-token list the
//   caller fills from real prefs/Room; strict-TLS defaults to
//   !BuildConfig.DEBUG (BuildConfig exists, buildConfig=true).
// - SecurityGuard does not exist -> the secret-pattern / redaction /
//   endpoint checks are local ([AuditSecretGuard]), keeping this file
//   pure-JVM testable. (ReplayExport.redact exists for share/export text,
//   but pulling MikaDsh.kt into a unit-tested auditor is avoided.)
// - Real symbols used: ApprovalTokenCipher.PREFIX_ENC_V1 (Batch1, same
//   package), MusaShizukuDiagService.ALLOWLIST/isAllowed (gap-closure,
//   4 read-only checks), TlsSpkiPinVerifier.parseConfiguredPins (Batch2,
//   same package) for the TLS-pin presence check.
// - Added per Batch3 brief: TLS pins presence (SEC-06), debuggable build
//   (SEC-07), minimum touch target (A11Y-TOUCH). Contrast uses the real
//   MusaColors dark values (Obsidian/TextPrimaryDark/TextSecondaryDark/
//   AccentIndigo from ui/theme/Color.kt).

enum class AuditSeverity { PASS, WARN, FAIL }

data class SecurityAuditCheck(
    val id: String,
    val titleAr: String,
    val severity: AuditSeverity,
    val detailAr: String
)

data class SecurityAuditReport(
    val checks: List<SecurityAuditCheck>,
    val passedCount: Int,
    val warnCount: Int,
    val failCount: Int
) {
    val isReleaseClean: Boolean get() = failCount == 0

    fun toRedactedText(): String {
        val raw = buildString {
            appendLine("=== Musa AI Security, Accessibility & Diagnostics Audit ===")
            appendLine("Summary: PASS=$passedCount | WARN=$warnCount | FAIL=$failCount")
            checks.forEach { c ->
                appendLine("- [${c.severity.name}] (${c.id}) ${c.titleAr}: ${c.detailAr}")
            }
        }
        return AuditSecretGuard.redactSecrets(raw)
    }
}

/**
 * لقطة إعدادات يملؤها المستدعي من التفضيلات الحقيقية — المدقق لا يقرأ
 * SharedPreferences/Room بنفسه حتى يبقى قابلًا للاختبار على JVM.
 */
data class AuditSettingsSnapshot(
    val fastApiBaseUrl: String = "",
    val relayWebhookUrl: String = "",
    val appBlocklist: Set<String> = emptySet(),
    /** STRICT / BALANCED / RELAXED (اسم المستوى كما هو مخزّن). */
    val confirmationLevelName: String = "STRICT",
    /** لون التمييز الحالي ARGB؛ الافتراضي MusaColors.AccentIndigo. */
    val accentArgb: Long = 0xFF00B8FFL,
    /** حقل بصمات TLS المخزّن (SPKI_SHA256:..|SPKI_SHA256:..) أو فارغ. */
    val configuredTlsPinField: String? = null,
    /** أصغر هدف لمس في الواجهة بالـ dp (المعيار 48). */
    val minTouchTargetDp: Int = 48
)

/** فحوص الأسرار والروابط المحلية (بديل SecurityGuard غير الموجود). */
internal object AuditSecretGuard {

    private val SECRET_PATTERNS: List<Regex> = listOf(
        Regex("(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token|password|secret)\\s*[:=]\\s*\\S+"),
        Regex("(?i)bearer\\s+[A-Za-z0-9._\\-]{12,}"),
        Regex("AIza[0-9A-Za-z_\\-]{20,}"),          // Google API key shape
        Regex("sk-[A-Za-z0-9_\\-]{16,}"),            // OpenAI-style key shape
        Regex("gh[pousr]_[A-Za-z0-9]{20,}")          // GitHub token shape
    )

    fun containsSensitiveSecret(text: String): Boolean =
        SECRET_PATTERNS.any { it.containsMatchIn(text) }

    fun redactSecrets(text: String): String {
        var out = text
        for (pattern in SECRET_PATTERNS) {
            out = pattern.replace(out) { "[REDACTED]" }
        }
        return out
    }

    /** HTTPS فقط؛ HTTP مسموح لـ localhost فقط عند السماح الصريح بالتطوير. */
    fun isAllowedEndpointUrl(url: String, allowDebugLocalhost: Boolean): Boolean {
        val clean = url.trim()
        if (clean.startsWith("https://", ignoreCase = true)) return true
        if (!allowDebugLocalhost) return false
        val lower = clean.lowercase(Locale.US)
        return lower.startsWith("http://localhost") ||
            lower.startsWith("http://127.0.0.1") ||
            lower.startsWith("http://10.0.2.2")
    }
}

/**
 * ماسح الأمان والتشخيص الشامل + حاسب تباين الألوان WCAG 2.1
 * (نقي على JVM وAndroid — لا يلمس قرصًا ولا شبكة).
 */
object SecurityAndDiagnosticsAuditor {

    private val EXPECTED_SHIZUKU_CHECKS =
        setOf("meminfo", "gfxinfo", "accessibility_state", "display_metrics")

    fun runAudit(
        settings: AuditSettingsSnapshot,
        storedApprovalTokens: List<String?>,
        recentLogSamples: List<String>,
        isAccessibilityEnabled: Boolean,
        isCaptureSessionActive: Boolean,
        strictTlsBuild: Boolean = !BuildConfig.DEBUG,
        debuggableBuild: Boolean = BuildConfig.DEBUG
    ): SecurityAuditReport {
        val checks = mutableListOf<SecurityAuditCheck>()

        // 1) فحص عدم تسرب أي مفتاح أو توكن في السجلات الحديثة
        val leakedInLogs = recentLogSamples.any { AuditSecretGuard.containsSensitiveSecret(it) }
        checks.add(
            SecurityAuditCheck(
                id = "SEC-01",
                titleAr = "خلو السجلات من الأسرار",
                severity = if (leakedInLogs) AuditSeverity.FAIL else AuditSeverity.PASS,
                detailAr = if (leakedInLogs) {
                    "تم رصد نمط سر داخل السجلات!"
                } else {
                    "0 أسرار مكتشفة في عينات السجل."
                }
            )
        )

        // 2) فحص تشفير رموز الموافقة المخزّنة (ممنوع النص الصريح)
        val plaintextApprovals = storedApprovalTokens.count {
            !it.isNullOrBlank() && !it.startsWith(ApprovalTokenCipher.PREFIX_ENC_V1)
        }
        checks.add(
            SecurityAuditCheck(
                id = "SEC-02",
                titleAr = "تشفير رموز الموافقة المخزّنة",
                severity = if (plaintextApprovals > 0) AuditSeverity.FAIL else AuditSeverity.PASS,
                detailAr = if (plaintextApprovals > 0) {
                    "وُجد $plaintextApprovals رمز غير مشفّر!"
                } else {
                    "جميع الرموز مشفّرة بـ ENC_V1 أو ممسوحة."
                }
            )
        )

        // 3) فحص روابط FastAPI وRelay ضد سياسة TLS/HTTPS
        val configuredEndpoints = listOf(settings.fastApiBaseUrl, settings.relayWebhookUrl)
            .filter { it.isNotBlank() }
        val badEndpoints = configuredEndpoints.filterNot {
            AuditSecretGuard.isAllowedEndpointUrl(it, allowDebugLocalhost = !strictTlsBuild)
        }
        checks.add(
            SecurityAuditCheck(
                id = "SEC-03",
                titleAr = "فرض TLS/HTTPS على الروابط",
                severity = if (badEndpoints.isNotEmpty()) AuditSeverity.FAIL else AuditSeverity.PASS,
                detailAr = if (badEndpoints.isNotEmpty()) {
                    // لا نطبع الرابط كاملًا: قد يحمل توكنًا في الاستعلام
                    "رابط غير آمن: ${AuditSecretGuard.redactSecrets(badEndpoints.first().substringBefore('?'))}"
                } else {
                    "جميع الروابط المضبوطة مطابقة لسياسة TLS."
                }
            )
        )

        // 4) فحص قائمة حماية التطبيقات الحساسة ومستوى التأكيد
        val blocklistOk = settings.appBlocklist.isNotEmpty()
        val relaxed = settings.confirmationLevelName.trim().uppercase(Locale.US) == "RELAXED"
        checks.add(
            SecurityAuditCheck(
                id = "SEC-04",
                titleAr = "حماية التطبيقات الحساسة والتأكيد",
                severity = when {
                    !blocklistOk -> AuditSeverity.WARN
                    relaxed -> AuditSeverity.WARN
                    else -> AuditSeverity.PASS
                },
                detailAr = "تطبيقات محمية=${settings.appBlocklist.size} | " +
                    "مستوى التأكيد=${settings.confirmationLevelName}"
            )
        )

        // 5) فحص حصر خدمة Shizuku على 4 فحوص قراءة فقط
        val shizukuAllowlistSafe =
            MusaShizukuDiagService.ALLOWLIST.keys == EXPECTED_SHIZUKU_CHECKS &&
                !MusaShizukuDiagService.isAllowed("sh") &&
                !MusaShizukuDiagService.isAllowed("rm -rf /")
        checks.add(
            SecurityAuditCheck(
                id = "SEC-05",
                titleAr = "حراسة قائمة سماح Shizuku",
                severity = if (shizukuAllowlistSafe) AuditSeverity.PASS else AuditSeverity.FAIL,
                detailAr = if (shizukuAllowlistSafe) {
                    "مقصورة على 4 فحوص قراءة فقط."
                } else {
                    "خلل في قائمة السماح: ${MusaShizukuDiagService.ALLOWLIST.keys}"
                }
            )
        )

        // 6) وجود بصمات تثبيت TLS عند ضبط روابط خارجية
        val parsedPins = TlsSpkiPinVerifier.parseConfiguredPins(settings.configuredTlsPinField)
        val pinFieldPresent = !settings.configuredTlsPinField.isNullOrBlank()
        checks.add(
            SecurityAuditCheck(
                id = "SEC-06",
                titleAr = "بصمات تثبيت TLS (SPKI)",
                severity = when {
                    pinFieldPresent && parsedPins.isEmpty() -> AuditSeverity.FAIL
                    configuredEndpoints.isNotEmpty() && parsedPins.isEmpty() -> AuditSeverity.WARN
                    else -> AuditSeverity.PASS
                },
                detailAr = when {
                    pinFieldPresent && parsedPins.isEmpty() ->
                        "حقل البصمات مضبوط لكن لا بصمة صالحة فيه!"
                    configuredEndpoints.isNotEmpty() && parsedPins.isEmpty() ->
                        "روابط خارجية مضبوطة بلا بصمات تثبيت."
                    parsedPins.isNotEmpty() -> "بصمات صالحة=${parsedPins.size}."
                    else -> "لا روابط خارجية ولا بصمات — لا شيء لتثبيته."
                }
            )
        )

        // 7) بناء قابل للتصحيح (debuggable) لا يصلح للإصدار
        checks.add(
            SecurityAuditCheck(
                id = "SEC-07",
                titleAr = "بناء غير قابل للتصحيح",
                severity = if (debuggableBuild) AuditSeverity.WARN else AuditSeverity.PASS,
                detailAr = if (debuggableBuild) {
                    "BuildConfig.DEBUG=true — مقبول للتطوير فقط، لا للإصدار."
                } else {
                    "بناء إصدار (DEBUG=false)."
                }
            )
        )

        // 8) تباين WCAG AA للثيم والتمييز الحالي
        checks.add(auditThemeContrast(settings.accentArgb))

        // 9) أصغر هدف لمس لا يقل عن 48dp
        checks.add(
            SecurityAuditCheck(
                id = "A11Y-TOUCH",
                titleAr = "هدف اللمس الأدنى 48dp",
                severity = if (settings.minTouchTargetDp >= 48) {
                    AuditSeverity.PASS
                } else {
                    AuditSeverity.FAIL
                },
                detailAr = "أصغر هدف لمس=${settings.minTouchTargetDp}dp (المعيار 48dp)."
            )
        )

        // 10) جاهزية بيئة الوكيل (تشخيصي)
        checks.add(
            SecurityAuditCheck(
                id = "DIAG-01",
                titleAr = "جاهزية الوكيل والإدراك",
                severity = if (isAccessibilityEnabled) AuditSeverity.PASS else AuditSeverity.WARN,
                detailAr = "Accessibility=$isAccessibilityEnabled | Capture=$isCaptureSessionActive"
            )
        )

        return SecurityAuditReport(
            checks = checks,
            passedCount = checks.count { it.severity == AuditSeverity.PASS },
            warnCount = checks.count { it.severity == AuditSeverity.WARN },
            failCount = checks.count { it.severity == AuditSeverity.FAIL }
        )
    }

    /**
     * حساب نسبة التباين الحقيقية وفق معيار W3C WCAG 2.1:
     * (L1 + 0.05) / (L2 + 0.05) حيث L هو السطوع النسبي (Relative Luminance).
     */
    fun contrastRatio(foregroundArgb: Long, backgroundArgb: Long): Double {
        val l1 = relativeLuminance(foregroundArgb)
        val l2 = relativeLuminance(backgroundArgb)
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun relativeLuminance(argb: Long): Double {
        val r = linearizeChannel(((argb shr 16) and 0xFFL) / 255.0)
        val g = linearizeChannel(((argb shr 8) and 0xFFL) / 255.0)
        val b = linearizeChannel((argb and 0xFFL) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun linearizeChannel(srgb: Double): Double {
        return if (srgb <= 0.03928) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
    }

    /**
     * نصوص الثيم الداكن الحقيقية يجب أن تحقق 4.5:1 (AA للنص العادي)؛
     * لون التمييز يُستخدم للعناوين/الأيقونات فيكفيه 3:1 (AA للنص الكبير
     * والعناصر غير النصية).
     */
    fun auditThemeContrast(accentArgb: Long): SecurityAuditCheck {
        val cardBg = 0xFF050B14L        // MusaColors.Obsidian
        val primaryText = 0xFFF1F2F4L   // MusaColors.TextPrimaryDark
        val secondaryText = 0xFF8FB3C7L // MusaColors.TextSecondaryDark

        val rPrimary = contrastRatio(primaryText, cardBg)
        val rSecondary = contrastRatio(secondaryText, cardBg)
        val rAccentOnCard = contrastRatio(accentArgb, cardBg)

        val ok = rPrimary >= 4.5 && rSecondary >= 4.5 && rAccentOnCard >= 3.0
        return SecurityAuditCheck(
            id = "A11Y-WCAG",
            titleAr = "تباين الألوان WCAG AA",
            severity = if (ok) AuditSeverity.PASS else AuditSeverity.FAIL,
            detailAr = "نص رئيسي=${fmt(rPrimary)}:1 | ثانوي=${fmt(rSecondary)}:1 | " +
                "تمييز=${fmt(rAccentOnCard)}:1 (نص≥4.5، تمييز≥3.0)"
        )
    }

    private fun fmt(value: Double): String = "%.1f".format(Locale.US, value)
}
