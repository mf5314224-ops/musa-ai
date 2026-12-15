package com.musa.ai.accessibility

import com.musa.ai.agent.DeviceControlAction
import com.musa.ai.agent.GuardedAgentToolExecutor
import com.musa.ai.agent.GuardedDeviceActionDispatcher
import com.musa.ai.agent.GuardedExecutionResult

/**
 * عقد التنفيذ الفعلي داخل MusaAccessibilityService (داخلي ولا يُكشف لـ AgentRunner مباشرة).
 */
interface AccessibilityDriver {
    fun isConnected(): Boolean
    fun currentForegroundPackage(): String
    suspend fun readScreenHierarchy(includeInvisible: Boolean): String
    suspend fun inspectNode(nodeIdOrText: String): String
    suspend fun tapNodeOrPoint(labelOrId: String, x: Int?, y: Int?): Boolean
    suspend fun longClickNode(labelOrId: String): Boolean
    suspend fun typeTextIntoField(targetFieldLabel: String, text: String): Boolean
    suspend fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Long): Boolean
    suspend fun performGlobal(actionName: String): Boolean
    suspend fun launchPackage(packageName: String): Boolean
    suspend fun modifySetting(key: String, value: String): Boolean
    suspend fun executeShell(command: String): String
}

/**
 * المنفّذ الوحيد المسموح له بتحريك شاشة الهاتف:
 * - كل عمليات القراءة تمر فورًا (READ_ONLY) للحفاظ على سرعة DroidPath.
 * - كل عمليات اللمس والكتابة والإيماءات وفتح التطبيقات وإعدادات النظام تمر عبر GuardedAgentToolExecutor.
 */
class GuardedAccessibilityExecutor(
    guardedToolExecutor: GuardedAgentToolExecutor,
    private val driverProvider: () -> AccessibilityDriver?
) {
    private val dispatcher = GuardedDeviceActionDispatcher(
        guardedExecutor = guardedToolExecutor,
        rawPerformer = { action -> executeAgainstDriver(action) }
    )

    suspend fun readScreen(taskId: String, includeInvisible: Boolean = false): GuardedExecutionResult {
        return dispatcher.dispatch(taskId, DeviceControlAction.ReadScreen(includeInvisible))
    }

    suspend fun getActiveWindow(taskId: String): GuardedExecutionResult {
        return dispatcher.dispatch(taskId, DeviceControlAction.GetActiveWindow())
    }

    suspend fun tap(
        taskId: String,
        labelOrId: String,
        x: Int? = null,
        y: Int? = null,
        summaryAr: String? = null
    ): GuardedExecutionResult {
        val pkg = driverProvider()?.currentForegroundPackage().orEmpty().ifBlank { "unknown" }
        return dispatcher.dispatch(
            taskId = taskId,
            action = DeviceControlAction.TapNode(
                labelOrId = labelOrId,
                x = x,
                y = y,
                foregroundPackage = pkg
            ),
            customSummaryAr = summaryAr
        )
    }

    suspend fun typeText(
        taskId: String,
        targetFieldLabel: String,
        text: String,
        summaryAr: String? = null
    ): GuardedExecutionResult {
        val pkg = driverProvider()?.currentForegroundPackage().orEmpty().ifBlank { "unknown" }
        return dispatcher.dispatch(
            taskId = taskId,
            action = DeviceControlAction.TypeText(
                targetFieldLabel = targetFieldLabel,
                text = text,
                foregroundPackage = pkg
            ),
            customSummaryAr = summaryAr
        )
    }

    suspend fun swipe(
        taskId: String,
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
        durationMs: Long = 280L
    ): GuardedExecutionResult {
        val pkg = driverProvider()?.currentForegroundPackage().orEmpty().ifBlank { "unknown" }
        return dispatcher.dispatch(
            taskId = taskId,
            action = DeviceControlAction.SwipeGesture(
                startX = startX,
                startY = startY,
                endX = endX,
                endY = endY,
                durationMs = durationMs,
                foregroundPackage = pkg
            )
        )
    }

    suspend fun executeAction(
        taskId: String,
        action: DeviceControlAction,
        summaryAr: String? = null
    ): GuardedExecutionResult {
        return dispatcher.dispatch(taskId, action, summaryAr)
    }

    private suspend fun executeAgainstDriver(action: DeviceControlAction): String {
        val driver = driverProvider()
            ?: throw IllegalStateException("خدمة الوصول (AccessibilityService) غير مفعّلة حاليًا.")
        check(driver.isConnected()) {
            "خدمة الوصول غير متصلة بالنظام."
        }

        return when (action) {
            is DeviceControlAction.ReadScreen -> driver.readScreenHierarchy(action.includeInvisibleNodes)
            is DeviceControlAction.GetActiveWindow -> driver.currentForegroundPackage()
            is DeviceControlAction.InspectNode -> driver.inspectNode(action.nodeIdOrText)
            is DeviceControlAction.TapNode -> {
                if (driver.tapNodeOrPoint(action.labelOrId, action.x, action.y)) "TAP_OK" else "TAP_NOT_FOUND"
            }
            is DeviceControlAction.LongClickNode -> {
                if (driver.longClickNode(action.labelOrId)) "LONG_CLICK_OK" else "LONG_CLICK_FAILED"
            }
            is DeviceControlAction.TypeText -> {
                if (driver.typeTextIntoField(action.targetFieldLabel, action.text)) "TYPE_OK" else "TYPE_FAILED"
            }
            is DeviceControlAction.SwipeGesture -> {
                if (driver.swipe(action.startX, action.startY, action.endX, action.endY, action.durationMs)) {
                    "SWIPE_OK"
                } else {
                    "SWIPE_FAILED"
                }
            }
            is DeviceControlAction.GlobalNavigation -> {
                if (driver.performGlobal(action.actionName)) "GLOBAL_OK" else "GLOBAL_FAILED"
            }
            is DeviceControlAction.LaunchApp -> {
                if (driver.launchPackage(action.packageName)) "LAUNCH_OK" else "LAUNCH_FAILED"
            }
            is DeviceControlAction.ModifySystemSetting -> {
                if (driver.modifySetting(action.settingKey, action.newValue)) "SETTING_UPDATED" else "SETTING_FAILED"
            }
            is DeviceControlAction.ExecuteDeviceShell -> driver.executeShell(action.command)
        }
    }
}