package com.musa.ai.agent

/**
 * كل أفعال التحكم في الهاتف وخدمة الوصول تمر عبر هذا النموذج المغلق فقط.
 */
sealed class DeviceControlAction(
    val toolName: String,
    val defaultSummaryAr: String
) {
    // --- مسارات القراءة الآمنة (READ_ONLY) تمر فورًا دون تعطيل ---
    data class ReadScreen(
        val includeInvisibleNodes: Boolean = false
    ) : DeviceControlAction("read_screen", "قراءة عناصر الشاشة الحالية عبر DroidPath")

    data class GetActiveWindow(
        val reason: String = "check_foreground"
    ) : DeviceControlAction("get_active_window", "معرفة التطبيق المفتوح حاليًا")

    data class InspectNode(
        val nodeIdOrText: String
    ) : DeviceControlAction("inspect_node", "فحص خصائص عنصر على الشاشة")

    // --- مسارات التعديل / الإرسال / الحذف (تتطلب موافقة بشرية ورمزًا أحادي الاستخدام) ---
    data class TapNode(
        val labelOrId: String,
        val x: Int? = null,
        val y: Int? = null,
        val foregroundPackage: String = "unknown"
    ) : DeviceControlAction("accessibility_tap", "النقر على العنصر \"$labelOrId\"")

    data class LongClickNode(
        val labelOrId: String,
        val foregroundPackage: String = "unknown"
    ) : DeviceControlAction("accessibility_long_click", "الضغط المطوّل على \"$labelOrId\"")

    data class TypeText(
        val targetFieldLabel: String,
        val text: String,
        val foregroundPackage: String = "unknown"
    ) : DeviceControlAction("accessibility_type_text", "كتابة نص داخل \"$targetFieldLabel\"")

    data class SwipeGesture(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
        val durationMs: Long = 280L,
        val foregroundPackage: String = "unknown"
    ) : DeviceControlAction("accessibility_swipe", "تمرير الشاشة بالإيماءة")

    data class GlobalNavigation(
        val actionName: String,
        val foregroundPackage: String = "system"
    ) : DeviceControlAction("device_global_action", "تنفيذ أمر نظام عام: $actionName")

    data class LaunchApp(
        val packageName: String,
        val displayLabel: String = packageName
    ) : DeviceControlAction("device_launch_app", "فتح التطبيق $displayLabel")

    data class ModifySystemSetting(
        val settingKey: String,
        val newValue: String
    ) : DeviceControlAction("device_modify_setting", "تعديل إعداد النظام: $settingKey")

    data class ExecuteDeviceShell(
        val command: String
    ) : DeviceControlAction("device_shell_exec", "تنفيذ أمر نظام عبر Shizuku/Shell")
}

/**
 * واجهة التنفيذ الخام الداخلية — لا تُستدعى مباشرة من AgentRunner أبدًا.
 */
fun interface RawDeviceActionPerformer {
    suspend fun performRaw(action: DeviceControlAction): String
}

class GuardedDeviceActionDispatcher(
    private val guardedExecutor: GuardedAgentToolExecutor,
    private val rawPerformer: RawDeviceActionPerformer
) {
    suspend fun dispatch(
        taskId: String,
        action: DeviceControlAction,
        customSummaryAr: String? = null
    ): GuardedExecutionResult {
        val invocation = toInvocation(taskId, action, customSummaryAr)
        return guardedExecutor.execute(invocation) {
            rawPerformer.performRaw(action)
        }
    }

    private fun toInvocation(
        taskId: String,
        action: DeviceControlAction,
        customSummaryAr: String?
    ): AgentToolInvocation {
        val (targetResource, args) = when (action) {
            is DeviceControlAction.ReadScreen -> "الشاشة الحالية" to mapOf(
                "include_invisible" to action.includeInvisibleNodes.toString()
            )
            is DeviceControlAction.GetActiveWindow -> "النافذة النشطة" to mapOf(
                "reason" to action.reason
            )
            is DeviceControlAction.InspectNode -> "عنصر الشاشة" to mapOf(
                "node" to action.nodeIdOrText
            )
            is DeviceControlAction.TapNode -> action.foregroundPackage to buildMap {
                put("target_package", action.foregroundPackage)
                put("label", action.labelOrId)
                if (action.x != null && action.y != null) {
                    put("coords", "${action.x},${action.y}")
                }
            }
            is DeviceControlAction.LongClickNode -> action.foregroundPackage to mapOf(
                "target_package" to action.foregroundPackage,
                "label" to action.labelOrId
            )
            is DeviceControlAction.TypeText -> action.foregroundPackage to mapOf(
                "target_package" to action.foregroundPackage,
                "field" to action.targetFieldLabel,
                "text" to action.text
            )
            is DeviceControlAction.SwipeGesture -> action.foregroundPackage to mapOf(
                "target_package" to action.foregroundPackage,
                "from" to "${action.startX},${action.startY}",
                "to" to "${action.endX},${action.endY}",
                "duration_ms" to action.durationMs.toString()
            )
            is DeviceControlAction.GlobalNavigation -> action.foregroundPackage to mapOf(
                "target_package" to action.foregroundPackage,
                "global_action" to action.actionName
            )
            is DeviceControlAction.LaunchApp -> action.packageName to mapOf(
                "target_package" to action.packageName,
                "label" to action.displayLabel
            )
            is DeviceControlAction.ModifySystemSetting -> "إعدادات النظام" to mapOf(
                "setting" to action.settingKey,
                "value" to action.newValue
            )
            is DeviceControlAction.ExecuteDeviceShell -> "Shizuku/Shell" to mapOf(
                "command" to action.command
            )
        }

        return AgentToolInvocation(
            taskId = taskId,
            toolName = action.toolName,
            targetAppOrResource = targetResource,
            summaryAr = customSummaryAr ?: action.defaultSummaryAr,
            args = args
        )
    }
}