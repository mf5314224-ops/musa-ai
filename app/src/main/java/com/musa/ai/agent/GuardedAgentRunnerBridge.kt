package com.musa.ai.agent

import com.musa.ai.accessibility.GuardedAccessibilityExecutor

sealed class RunnerStepCommand {
    data class ToolStep(
        val invocation: AgentToolInvocation,
        val rawInvoker: AgentToolInvoker
    ) : RunnerStepCommand()

    data class DeviceStep(
        val taskId: String,
        val action: DeviceControlAction,
        val summaryAr: String? = null
    ) : RunnerStepCommand()
}

data class RunnerStepOutcome(
    val succeeded: Boolean,
    val riskTier: ActionRiskTier,
    val requiredApproval: Boolean,
    val outputOrReason: String,
    val shouldHaltLoop: Boolean
)

/**
 * الجسر الموحّد داخل AgentRunner:
 * يضمن عدم وجود أي مسار جانبي لتنفيذ أداة أو فعل Accessibility أو تحكم بالهاتف خارج GuardedAgentToolExecutor.
 */
class GuardedAgentRunnerBridge(
    private val guardedToolExecutor: GuardedAgentToolExecutor,
    private val guardedAccessibilityExecutor: GuardedAccessibilityExecutor
) {
    suspend fun executeStep(command: RunnerStepCommand): RunnerStepOutcome {
        val guardedResult = when (command) {
            is RunnerStepCommand.ToolStep -> {
                guardedToolExecutor.execute(command.invocation, command.rawInvoker)
            }
            is RunnerStepCommand.DeviceStep -> {
                guardedAccessibilityExecutor.executeAction(
                    taskId = command.taskId,
                    action = command.action,
                    summaryAr = command.summaryAr
                )
            }
        }

        return when (guardedResult) {
            is GuardedExecutionResult.Executed -> RunnerStepOutcome(
                succeeded = true,
                riskTier = guardedResult.riskTier,
                requiredApproval = guardedResult.requiredApproval,
                outputOrReason = guardedResult.output,
                shouldHaltLoop = false
            )
            is GuardedExecutionResult.Denied -> RunnerStepOutcome(
                succeeded = false,
                riskTier = guardedResult.riskTier,
                requiredApproval = true,
                outputOrReason = guardedResult.reasonAr,
                shouldHaltLoop = true
            )
        }
    }
}