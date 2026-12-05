package com.musa.ai.agent

import com.musa.ai.MusaTools

/**
 * Operator (Mobile-Agent-v2 role 2): emits exactly ONE action for the
 * next pending subgoal, then executes it.
 *
 * The Operator never sees the whole plan history — only the current
 * subgoal — so its context stays tiny and the on-device model stays fast.
 * Tool actions (calculate / percentage / now) run deterministically
 * through [MusaTools] with no model call at all; only [AgentAction.Reply]
 * needs the model, via the injected [modelReply] callback.
 */
class Operator(
    private val tools: MusaTools = MusaTools(),
    /** Called when the action is navigation: the host switches screens. */
    private val navigator: (AppScreen) -> Unit = {},
    /** Asks the on-device model for a reply. Returns Result with the text. */
    private val modelReply: suspend (String) -> Result<String> = { Result.success("") }
) {

    /** The next action to run, or null when the plan is complete. */
    fun nextAction(progress: TaskProgress): AgentAction? = progress.nextPending?.action

    /** Execute one action and return its result. Never throws. */
    suspend fun execute(action: AgentAction): ActionResult {
        return try {
            when (action) {
                is AgentAction.Calculate -> {
                    val value = tools.calculate(action.a, action.op, action.b)
                    val text = if (value.isNaN()) {
                        "لا يمكن إتمام العملية الحسابية (تحقق من الأرقام والقسمة على صفر)."
                    } else {
                        "${formatNumber(action.a)} ${action.op} ${formatNumber(action.b)} = ${formatNumber(value)}"
                    }
                    ActionResult(action, !value.isNaN(), text, expectsScreenChange = false)
                }
                is AgentAction.Percentage -> {
                    val value = tools.percentage(action.percent, action.value)
                    ActionResult(
                        action, true,
                        "${formatNumber(action.percent)}% من ${formatNumber(action.value)} = ${formatNumber(value)}",
                        expectsScreenChange = false
                    )
                }
                is AgentAction.CurrentTime -> {
                    ActionResult(
                        action, true,
                        "الوقت الحالي: ${tools.now()}",
                        expectsScreenChange = false
                    )
                }
                is AgentAction.Navigate -> {
                    navigator(action.route)
                    val name = when (action.route) {
                        AppScreen.CHAT -> "المحادثة"
                        AppScreen.DOWNLOAD -> "تحميل النماذج"
                        AppScreen.SETTINGS -> "الإعدادات"
                    }
                    ActionResult(action, true, "تم الانتقال إلى شاشة $name.", expectsScreenChange = true)
                }
                is AgentAction.Reply -> {
                    val result = modelReply(action.prompt)
                    result.fold(
                        onSuccess = { text ->
                            ActionResult(action, true, text.ifBlank { "لم يصل رد." }, expectsScreenChange = true)
                        },
                        onFailure = { e ->
                            ActionResult(action, false, "تعذّر توليد الرد: ${e.message}", expectsScreenChange = false)
                        }
                    )
                }
                is AgentAction.AskUser -> {
                    ActionResult(action, true, action.question, expectsScreenChange = true)
                }
            }
        } catch (e: Exception) {
            ActionResult(action, false, "خطأ أثناء التنفيذ: ${e.message}", expectsScreenChange = false)
        }
    }

    private fun formatNumber(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
}
