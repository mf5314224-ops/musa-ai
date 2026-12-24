package com.musa.ai.shadow

import com.musa.ai.accessibility.GuardedAccessibilityExecutor
import com.musa.ai.agent.DeviceControlAction
import com.musa.ai.agent.GuardedExecutionResult

/**
 * Executes ONE already-approved, already-gate-passed suggestion.
 * The controller calls this only after Mahmoud taps approve on that
 * exact suggestion; there is no other caller and no queue.
 */
interface ShadowStepExecutor {
    suspend fun execute(suggestion: ShadowStepSuggestion): Result<String>
}

/**
 * Production executor: routes through the existing
 * [GuardedAccessibilityExecutor], the app's only screen mover. That
 * means a second, independent approval (the existing
 * AgentApprovalCoordinator sheet + one-time token) still stands
 * between Mahmoud's shadow approval and the actual tap. Two approvals
 * per step is deliberate defence-in-depth for this trial; merging the
 * two sheets is a later UI decision for Mahmoud, not a silent shortcut.
 *
 * Clicks are by element label only (x/y always null): no coordinates
 * exist anywhere in the shadow pipeline. Scrolls map to a centre
 * swipe using the real display size supplied by the caller.
 */
class GuardedShadowStepExecutor(
    private val guardedExecutor: GuardedAccessibilityExecutor,
    private val displaySizeProvider: () -> Pair<Int, Int>,
    private val foregroundPackageProvider: () -> String = { "unknown" }
) : ShadowStepExecutor {

    override suspend fun execute(suggestion: ShadowStepSuggestion): Result<String> {
        val taskId = "shadow-${suggestion.id}"
        val summaryAr = "تجربة ظل — خطوة ${suggestion.stepIndex + 1}: ${suggestion.summaryAr()}"
        val foreground = foregroundPackageProvider().ifBlank { "unknown" }

        val action: DeviceControlAction? = when (suggestion.actionType) {
            ShadowActionType.CLICK_ELEMENT -> DeviceControlAction.TapNode(
                labelOrId = suggestion.targetLabel.orEmpty(),
                x = null,
                y = null,
                foregroundPackage = foreground
            )
            ShadowActionType.TYPE_TEXT -> DeviceControlAction.TypeText(
                targetFieldLabel = suggestion.targetLabel.orEmpty(),
                text = suggestion.textToType.orEmpty(),
                foregroundPackage = foreground
            )
            ShadowActionType.SCROLL_FORWARD,
            ShadowActionType.SCROLL_BACKWARD -> {
                val (width, height) = displaySizeProvider()
                if (width <= 0 || height <= 0) {
                    return Result.failure(
                        IllegalStateException("مش عارفين مقاس الشاشة — التمرير اتلغى بأمان.")
                    )
                }
                val forward = suggestion.actionType == ShadowActionType.SCROLL_FORWARD
                DeviceControlAction.SwipeGesture(
                    startX = width / 2,
                    startY = if (forward) (height * 3) / 4 else height / 4,
                    endX = width / 2,
                    endY = if (forward) height / 4 else (height * 3) / 4,
                    durationMs = 300L,
                    foregroundPackage = foreground
                )
            }
            ShadowActionType.GO_BACK -> DeviceControlAction.GlobalNavigation(
                actionName = "back",
                foregroundPackage = foreground
            )
            ShadowActionType.GO_HOME -> DeviceControlAction.GlobalNavigation(
                actionName = "home",
                foregroundPackage = foreground
            )
            ShadowActionType.OPEN_APP -> DeviceControlAction.LaunchApp(
                packageName = suggestion.targetPackage.orEmpty(),
                displayLabel = suggestion.targetLabel ?: suggestion.targetPackage.orEmpty()
            )
            // No device effect: nothing to dispatch, nothing to approve twice.
            ShadowActionType.WAIT,
            ShadowActionType.DONE,
            ShadowActionType.ASK_USER -> null
        }

        if (action == null) {
            return Result.success("مفيش حركة على التليفون في الخطوة دي.")
        }

        return try {
            when (val result = guardedExecutor.executeAction(taskId, action, summaryAr)) {
                is GuardedExecutionResult.Executed ->
                    Result.success("اتنفذت بعد موافقتك (${result.output}).")
                is GuardedExecutionResult.Denied ->
                    Result.failure(IllegalStateException(result.reasonAr))
            }
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException("التنفيذ فشل: ${e.message ?: e.javaClass.simpleName}")
            )
        }
    }
}
