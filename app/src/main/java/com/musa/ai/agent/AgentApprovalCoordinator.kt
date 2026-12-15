package com.musa.ai.agent

import com.musa.ai.core.security.ApprovalTokenCipher
import com.musa.ai.GeminiSecurity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class ActionRiskTier(val labelAr: String) {
    READ_ONLY("قراءة آمنة"),
    MUTATING("تعديل محلي"),
    EXTERNAL_COMM("إرسال خارجي"),
    DESTRUCTIVE("إجراء حساس/حذف")
}

data class PendingApprovalRequest(
    val requestId: String,
    val toolName: String,
    val targetAppOrResource: String,
    val summaryAr: String,
    val redactedArgsPreview: String,
    val riskTier: ActionRiskTier,
    val createdAtMs: Long
)

sealed class ApprovalOutcome {
    data class Approved(val encryptedToken: String, val requestId: String) : ApprovalOutcome()
    data class Rejected(val requestId: String, val reasonAr: String) : ApprovalOutcome()
}

private data class IssuedOneTimeToken(
    val requestId: String,
    val toolName: String,
    val expiresAtMs: Long
)

class AgentApprovalCoordinator(
    private val tokenCipher: ApprovalTokenCipher,
    private val tokenTtlMs: Long = 60_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _pendingRequest = MutableStateFlow<PendingApprovalRequest?>(null)
    val pendingRequest: StateFlow<PendingApprovalRequest?> = _pendingRequest.asStateFlow()

    private val _auditDecisions = MutableStateFlow<List<String>>(emptyList())
    val auditDecisions: StateFlow<List<String>> = _auditDecisions.asStateFlow()

    private val awaitMutex = Mutex()
    private val pendingDeferreds = ConcurrentHashMap<String, CompletableDeferred<ApprovalOutcome>>()
    private val activeOneTimeTokens = ConcurrentHashMap<String, IssuedOneTimeToken>()

    fun classifyRisk(toolName: String, args: Map<String, String>): ActionRiskTier {
        val normalizedTool = toolName.trim().lowercase()
        // CI430 fix (Gemini): typing inside a messaging package is
        // EXTERNAL_COMM first, before any scan of the message text
        // (e.g. an sk- key or destructive/shell-looking words inside it).
        // Secret hiding in the approval preview is redactSecrets' job.
        val targetPkg = (args["target_package"] ?: args["package"] ?: args["app"] ?: "").lowercase()
        val isMessagingPackage = EXTERNAL_PACKAGES.any { targetPkg.contains(it) }
        val isTextInputTool = normalizedTool == "accessibility_type_text" || normalizedTool == "type_text"
        if (isMessagingPackage && isTextInputTool) {
            return ActionRiskTier.EXTERNAL_COMM
        }
        val combined = "$normalizedTool ${args.entries.joinToString(" ") { "${it.key}=${it.value}" }}".lowercase()

        if (isShellInjectionAttempt(combined)) {
            return ActionRiskTier.DESTRUCTIVE
        }
        // Batch7: DroidPath / Accessibility reads never block.
        if (normalizedTool in READ_ONLY_TOOLS && !requiresUserConfirmation(combined)) {
            return ActionRiskTier.READ_ONLY
        }
        // Batch7: destructive/system escalation first, even via an
        // Accessibility tap (e.g. uninstall button).
        if (DESTRUCTIVE_KEYWORDS.any { combined.contains(it) }) {
            return ActionRiskTier.DESTRUCTIVE
        }
        // Batch7: contextual escalation inside messaging/mail/dialer
        // packages or send/call keywords.
        if (isMessagingPackage || EXTERNAL_KEYWORDS.any { combined.contains(it) }) {
            return ActionRiskTier.EXTERNAL_COMM
        }
        return ActionRiskTier.MUTATING
    }

    fun requiresInteractiveApproval(tier: ActionRiskTier): Boolean = tier != ActionRiskTier.READ_ONLY

    fun requestApproval(
        toolName: String,
        targetAppOrResource: String,
        summaryAr: String,
        args: Map<String, String>,
        requestId: String = UUID.randomUUID().toString()
    ): PendingApprovalRequest {
        val tier = classifyRisk(toolName, args)
        val rawArgs = args.entries.joinToString(" | ") { "${it.key}: ${it.value}" }
        val safePreview = redactSecrets(rawArgs).take(220)
        val req = PendingApprovalRequest(
            requestId = requestId,
            toolName = toolName,
            targetAppOrResource = redactSecrets(targetAppOrResource).take(80),
            summaryAr = redactSecrets(summaryAr).take(160),
            redactedArgsPreview = safePreview,
            riskTier = tier,
            createdAtMs = clockMs()
        )
        _pendingRequest.value = req
        return req
    }

    /**
     * يُستدعى من محرك الوكيل: يفتح بطاقة الموافقة ويعلّق التنفيذ حتى يضغط المستخدم موافقة أو رفض أو تنتهي المهلة.
     * يعمل بقفل تسلسلي (Mutex) لمنع تداخل طلبي موافقة في الوقت نفسه.
     */
    suspend fun requestAndAwaitApproval(
        toolName: String,
        targetAppOrResource: String,
        summaryAr: String,
        args: Map<String, String>,
        timeoutMs: Long = 45_000L
    ): ApprovalOutcome = awaitMutex.withLock {
        // Batch6 adaptation: register the deferred BEFORE publishing the
        // pending request, so a fast approve/reject tap can never complete
        // into the void and leave the executor waiting for the timeout.
        val requestId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<ApprovalOutcome>()
        pendingDeferreds[requestId] = deferred
        val req = requestApproval(
            toolName = toolName,
            targetAppOrResource = targetAppOrResource,
            summaryAr = summaryAr,
            args = args,
            requestId = requestId
        )

        val outcome = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (outcome != null) {
            return@withLock outcome
        }

        // انتهت المهلة -> رفض تلقائي وإغلاق البطاقة
        pendingDeferreds.remove(req.requestId)
        if (_pendingRequest.value?.requestId == req.requestId) {
            _pendingRequest.value = null
        }
        appendAudit("TIMEOUT_REJECT:${req.toolName}:${req.riskTier.name}")
        ApprovalOutcome.Rejected(
            requestId = req.requestId,
            reasonAr = "انتهت مهلة الموافقة البشرية — تم إلغاء التنفيذ تلقائيًا."
        )
    }

    fun approveCurrent(): ApprovalOutcome? {
        val req = _pendingRequest.value ?: return null
        _pendingRequest.value = null

        val now = clockMs()
        val oneTimeRawToken = "musa_ok_${req.requestId}_${now}_${UUID.randomUUID()}"
        val encrypted = tokenCipher.encryptForStorage(oneTimeRawToken)
        activeOneTimeTokens[sha256Hex(encrypted)] = IssuedOneTimeToken(
            requestId = req.requestId,
            toolName = req.toolName,
            expiresAtMs = now + tokenTtlMs
        )
        pruneExpiredTokens(now)

        appendAudit("APPROVE:${req.toolName}:${req.riskTier.name}")
        val outcome = ApprovalOutcome.Approved(encryptedToken = encrypted, requestId = req.requestId)
        pendingDeferreds.remove(req.requestId)?.complete(outcome)
        return outcome
    }

    fun rejectCurrent(reasonAr: String = "رفض المستخدم التنفيذ صراحةً."): ApprovalOutcome? {
        val req = _pendingRequest.value ?: return null
        _pendingRequest.value = null
        appendAudit("REJECT:${req.toolName}:${req.riskTier.name}")
        val outcome = ApprovalOutcome.Rejected(requestId = req.requestId, reasonAr = reasonAr)
        pendingDeferreds.remove(req.requestId)?.complete(outcome)
        return outcome
    }

    /**
     * يستهلك رمز الموافقة المشفّر لمرة واحدة فقط (Atomic Remove):
     * أي محاولة إعادة استخدام أو تمرير رمز منتهي أو لأداة مختلفة تُرفض فورًا بـ false.
     */
    fun consumeOneTimeToken(
        encryptedToken: String,
        expectedRequestId: String,
        expectedToolName: String
    ): Boolean {
        if (!encryptedToken.startsWith(ApprovalTokenCipher.PREFIX_ENC_V1)) {
            appendAudit("TOKEN_REJECT_PREFIX:$expectedToolName")
            return false
        }
        val key = sha256Hex(encryptedToken)
        val record = activeOneTimeTokens.remove(key) ?: run {
            appendAudit("TOKEN_REJECT_REPLAY_OR_UNKNOWN:$expectedToolName")
            return false
        }
        val now = clockMs()
        val valid = record.requestId == expectedRequestId &&
            record.toolName == expectedToolName &&
            now <= record.expiresAtMs

        appendAudit(if (valid) "TOKEN_CONSUMED:$expectedToolName" else "TOKEN_REJECT_MISMATCH_OR_EXPIRED:$expectedToolName")
        return valid
    }

    private fun pruneExpiredTokens(nowMs: Long) {
        activeOneTimeTokens.entries.removeIf { it.value.expiresAtMs < nowMs }
    }

    private fun appendAudit(entry: String) {
        _auditDecisions.value = (_auditDecisions.value + entry).takeLast(50)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    // Batch6/7 adaptation: SecurityGuard does not exist in the repo
    // (same as Batch5). Redaction reuses GeminiSecurity.redact plus the
    // Bearer/secret_ patterns proven in the CI412 fix; shell-injection
    // and confirmation checks are local keyword guards.
    private fun redactSecrets(text: String): String {
        var sanitized = GeminiSecurity.redact(text)
            .replace(Regex("(?i)Bearer\\s+\\S+"), "Bearer •••")
            .replace(Regex("(?i)(secret|token)[_-][A-Za-z0-9_-]+"), "$1_•••")
        // CI430 fix (Gemini SECRET_PATTERNS, kept local — no SecurityGuard
        // file in repo): Google AIza keys, sk-/sk-proj-/sk-ant-/sk-live-/
        // sk-test- keys, and bearer/token/api-key/secret assignments.
        for (pattern in SECRET_PATTERNS) {
            sanitized = pattern.replace(sanitized, "[REDACTED]")
        }
        // GeminiSecurity.redact leaves an "sk-" prefix stub; the approval
        // preview must not contain even the prefix (CI432 test).
        return sanitized.replace("sk-•••", "[REDACTED]")
    }

    private fun isShellInjectionAttempt(text: String): Boolean =
        SHELL_INJECTION_MARKERS.any { text.contains(it) }

    private fun requiresUserConfirmation(text: String): Boolean =
        EXTERNAL_KEYWORDS.any { text.contains(it) } ||
            DESTRUCTIVE_KEYWORDS.any { text.contains(it) }

    companion object {
        private val SECRET_PATTERNS = listOf(
            Regex("""AIza[0-9A-Za-z\-_]{16,}"""),
            Regex("""(?i)\bsk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_\-]{6,}\b"""),
            Regex("""(?i)\b(bearer|token|api[_-]?key|secret)\s*[:=]\s*[^\s|,"']+""")
        )
        private val SHELL_INJECTION_MARKERS = listOf(
            "; rm", "&& rm", "| sh", "| bash", "`", "\$(",
            "chmod 777", "su -c", ">/dev/", "curl ", "wget "
        )
        private val READ_ONLY_TOOLS = setOf(
            "read_screen", "droidpath_read", "dump_ui_tree", "inspect_node",
            "get_active_window", "get_device_state", "get_battery_status",
            "get_time", "list_apps", "search_docs"
        )
        private val EXTERNAL_PACKAGES = listOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger",
            "com.google.android.apps.messaging", "com.android.mms",
            "com.google.android.gm", "com.android.phone",
            "com.google.android.dialer"
        )
        private val EXTERNAL_KEYWORDS = listOf(
            "whatsapp", "telegram", "sms", "email", "send_message",
            "make_call", "dial_number", "واتساب", "تيليجرام",
            "إرسال رسالة", "إرسال", "اتصال"
        )
        private val DESTRUCTIVE_KEYWORDS = listOf(
            "delete", "remove", "rm ", "uninstall", "format", "factory",
            "wipe", "clear_data", "force_stop", "revoke_permission",
            "transfer", "pay_now", "حذف", "إلغاء التثبيت", "مسح البيانات", "تحويل"
        )
    }
}