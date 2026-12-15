package com.musa.ai.agent

import com.musa.ai.core.telemetry.FairBenchmarkLogger

data class AgentToolInvocation(
    val taskId: String,
    val toolName: String,
    val targetAppOrResource: String,
    val summaryAr: String,
    val args: Map<String, String> = emptyMap()
)

fun interface AgentToolInvoker {
    suspend fun invoke(invocation: AgentToolInvocation): String
}

sealed class GuardedExecutionResult {
    data class Executed(
        val toolName: String,
        val riskTier: ActionRiskTier,
        val output: String,
        val requiredApproval: Boolean,
        val approvalRequestId: String? = null
    ) : GuardedExecutionResult()

    data class Denied(
        val toolName: String,
        val riskTier: ActionRiskTier,
        val reasonAr: String
    ) : GuardedExecutionResult()
}

/**
 * المنفّذ المحروس لأدوات موسى AI:
 * - READ_ONLY: ينفّذ مباشرة دون تعطيل المستخدم.
 * - MUTATING / EXTERNAL_COMM / DESTRUCTIVE: يمرّ وجوبًا على AgentApprovalCoordinator.requestAndAwaitApproval
 *   ثم يستهلك رمز المرة الواحدة عبر consumeOneTimeToken قبل استدعاء الأداة الفعلية.
 */
class GuardedAgentToolExecutor(
    private val approvalCoordinator: AgentApprovalCoordinator,
    private val benchmarkLogger: FairBenchmarkLogger? = null,
    private val approvalTimeoutMs: Long = 45_000L
) {
    suspend fun execute(
        invocation: AgentToolInvocation,
        invoker: AgentToolInvoker
    ): GuardedExecutionResult {
        val riskTier = approvalCoordinator.classifyRisk(invocation.toolName, invocation.args)
        val needsApproval = approvalCoordinator.requiresInteractiveApproval(riskTier)

        var approvedRequestId: String? = null
        if (needsApproval) {
            when (
                val outcome = approvalCoordinator.requestAndAwaitApproval(
                    toolName = invocation.toolName,
                    targetAppOrResource = invocation.targetAppOrResource,
                    summaryAr = invocation.summaryAr,
                    args = invocation.args,
                    timeoutMs = approvalTimeoutMs
                )
            ) {
                is ApprovalOutcome.Rejected -> {
                    return GuardedExecutionResult.Denied(
                        toolName = invocation.toolName,
                        riskTier = riskTier,
                        reasonAr = outcome.reasonAr
                    )
                }

                is ApprovalOutcome.Approved -> {
                    val consumed = approvalCoordinator.consumeOneTimeToken(
                        encryptedToken = outcome.encryptedToken,
                        expectedRequestId = outcome.requestId,
                        expectedToolName = invocation.toolName
                    )
                    if (!consumed) {
                        return GuardedExecutionResult.Denied(
                            toolName = invocation.toolName,
                            riskTier = riskTier,
                            reasonAr = "فشل التحقق من رمز الموافقة أحادي الاستخدام أو تم استهلاكه مسبقًا."
                        )
                    }
                    approvedRequestId = outcome.requestId
                }
            }
        }

        benchmarkLogger?.markToolStart(invocation.taskId, invocation.toolName)
        return try {
            val output = invoker.invoke(invocation)
            benchmarkLogger?.markToolEnd(invocation.taskId, invocation.toolName, verified = true)
            GuardedExecutionResult.Executed(
                toolName = invocation.toolName,
                riskTier = riskTier,
                output = output,
                requiredApproval = needsApproval,
                approvalRequestId = approvedRequestId
            )
        } catch (t: Throwable) {
            benchmarkLogger?.markToolEnd(invocation.taskId, invocation.toolName, verified = false)
            throw t
        }
    }
}