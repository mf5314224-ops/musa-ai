package com.musa.ai.agent

import com.musa.ai.core.security.ApprovalTokenCipher
import com.musa.ai.GeminiSecurity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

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

class AgentApprovalCoordinator(
    private val tokenCipher: ApprovalTokenCipher
) {
    private val _pendingRequest = MutableStateFlow<PendingApprovalRequest?>(null)
    val pendingRequest: StateFlow<PendingApprovalRequest?> = _pendingRequest.asStateFlow()

    private val _auditDecisions = MutableStateFlow<List<String>>(emptyList())
    val auditDecisions: StateFlow<List<String>> = _auditDecisions.asStateFlow()

    fun classifyRisk(toolName: String, args: Map<String, String>): ActionRiskTier {
        val normalizedTool = toolName.trim().lowercase()
        val combined = "$normalizedTool ${args.entries.joinToString(" ") { "${it.key}=${it.value}" }}".lowercase()

        if (isShellInjectionAttempt(combined)) {
            return ActionRiskTier.DESTRUCTIVE
        }
        if (normalizedTool in READ_ONLY_TOOLS && !requiresUserConfirmation(combined)) {
            return ActionRiskTier.READ_ONLY
        }
        if (EXTERNAL_KEYWORDS.any { combined.contains(it) }) {
            return ActionRiskTier.EXTERNAL_COMM
        }
        if (DESTRUCTIVE_KEYWORDS.any { combined.contains(it) }) {
            return ActionRiskTier.DESTRUCTIVE
        }
        return ActionRiskTier.MUTATING
    }

    fun requiresInteractiveApproval(tier: ActionRiskTier): Boolean = tier != ActionRiskTier.READ_ONLY

    fun requestApproval(
        toolName: String,
        targetAppOrResource: String,
        summaryAr: String,
        args: Map<String, String>
    ): PendingApprovalRequest {
        val tier = classifyRisk(toolName, args)
        val rawArgs = args.entries.joinToString(" | ") { "${it.key}: ${it.value}" }
        val safePreview = redactSecrets(rawArgs).take(220)
        val req = PendingApprovalRequest(
            requestId = UUID.randomUUID().toString(),
            toolName = toolName,
            targetAppOrResource = redactSecrets(targetAppOrResource).take(80),
            summaryAr = redactSecrets(summaryAr).take(160),
            redactedArgsPreview = safePreview,
            riskTier = tier,
            createdAtMs = System.currentTimeMillis()
        )
        _pendingRequest.value = req
        return req
    }

    fun approveCurrent(): ApprovalOutcome? {
        val req = _pendingRequest.value ?: return null
        _pendingRequest.value = null
        val oneTimeRawToken = "musa_ok_${req.requestId}_${System.currentTimeMillis()}"
        val encrypted = tokenCipher.encryptForStorage(oneTimeRawToken)
        appendAudit("APPROVE:${req.toolName}:${req.riskTier.name}")
        return ApprovalOutcome.Approved(encryptedToken = encrypted, requestId = req.requestId)
    }

    fun rejectCurrent(reasonAr: String = "رفض المستخدم التنفيذ صراحةً."): ApprovalOutcome? {
        val req = _pendingRequest.value ?: return null
        _pendingRequest.value = null
        appendAudit("REJECT:${req.toolName}:${req.riskTier.name}")
        return ApprovalOutcome.Rejected(requestId = req.requestId, reasonAr = reasonAr)
    }

    private fun appendAudit(entry: String) {
        _auditDecisions.value = (_auditDecisions.value + entry).takeLast(50)
    }

    // Batch5 adaptation: SecurityGuard does not exist in the repo.
    // Redaction reuses GeminiSecurity.redact (GeminiFull.kt) plus the
    // Bearer/secret_ patterns proven in the CI412 fix; shell-injection
    // and confirmation checks are local keyword guards.
    private fun redactSecrets(text: String): String = GeminiSecurity.redact(text)
        .replace(Regex("(?i)Bearer\\s+\\S+"), "Bearer •••")
        .replace(Regex("(?i)(secret|token)[_-][A-Za-z0-9_-]+"), "$1_•••")

    private fun isShellInjectionAttempt(text: String): Boolean =
        SHELL_INJECTION_MARKERS.any { text.contains(it) }

    private fun requiresUserConfirmation(text: String): Boolean =
        EXTERNAL_KEYWORDS.any { text.contains(it) } ||
            DESTRUCTIVE_KEYWORDS.any { text.contains(it) }

    companion object {
        private val SHELL_INJECTION_MARKERS = listOf(
            "; rm", "&& rm", "| sh", "| bash", "`", "\$(",
            "chmod 777", "su -c", ">/dev/", "curl ", "wget "
        )
        private val READ_ONLY_TOOLS = setOf("read_screen", "get_time", "list_apps", "search_docs")
        private val EXTERNAL_KEYWORDS = listOf("whatsapp", "telegram", "sms", "email", "send_message", "واتساب", "تيليجرام", "إرسال رسالة")
        private val DESTRUCTIVE_KEYWORDS = listOf("delete", "remove", "rm ", "uninstall", "format", "factory", "transfer", "حذف", "تحويل")
    }
}