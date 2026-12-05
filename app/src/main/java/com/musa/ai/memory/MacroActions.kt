package com.musa.ai.memory

import com.musa.ai.agent.AgentAction
import com.musa.ai.agent.AppScreen
import java.util.Base64

/**
 * Phase 2.1 — macro step serialization + parsing recorded actions back.
 *
 * A macro records the ledger steps of a completed run: each step is
 * (stepName, argsJson) where argsJson is the [AgentAction].toString()
 * recorded by the AgentRunner (e.g. "Calculate(a=5.0, op=+, b=3.0)").
 * Replay parses those strings back into actions and runs them through
 * the existing Operator via a fixed plan — no new execution path.
 *
 * Pure Kotlin, no Android dependency: unit-testable on the JVM.
 */

/** One recorded macro step: the ledger step name + the action's toString(). */
data class MacroStep(val stepName: String, val argsJson: String)

/** Serialize steps to the stored string (one base64 line per step). */
fun serializeMacroSteps(steps: List<MacroStep>): String {
    if (steps.isEmpty()) return ""
    return steps.joinToString("\n") { step ->
        encodeField(step.stepName) + ":" + encodeField(step.argsJson)
    }
}

/** Parse the stored string back into steps; malformed lines are skipped. */
fun deserializeMacroSteps(data: String): List<MacroStep> {
    if (data.isBlank()) return emptyList()
    return data.split("\n").mapNotNull { line ->
        val separator = line.indexOf(':')
        if (separator < 0) return@mapNotNull null
        val name = decodeField(line.substring(0, separator)) ?: return@mapNotNull null
        val args = decodeField(line.substring(separator + 1)) ?: return@mapNotNull null
        MacroStep(name, args)
    }
}

private fun encodeField(value: String): String =
    Base64.getUrlEncoder().withoutPadding()
        .encodeToString(value.toByteArray(Charsets.UTF_8))

private fun decodeField(encoded: String): String? = try {
    String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
} catch (e: IllegalArgumentException) {
    null
}

/**
 * Parse an [AgentAction].toString() back into the action, or null when
 * the string is not a known action. Never throws.
 */
fun parseAgentAction(serialized: String): AgentAction? {
    val text = serialized.trim()
    return try {
        when {
            text == "CurrentTime" -> AgentAction.CurrentTime
            text.startsWith("Calculate(") -> {
                val match = Regex("""^Calculate\(a=(-?[\d.]+), op=(.), b=(-?[\d.]+)\)$""")
                    .find(text) ?: return null
                val (a, op, b) = match.destructured
                AgentAction.Calculate(a.toDouble(), op, b.toDouble())
            }
            text.startsWith("Percentage(") -> {
                val match = Regex("""^Percentage\(percent=(-?[\d.]+), value=(-?[\d.]+)\)$""")
                    .find(text) ?: return null
                val (percent, value) = match.destructured
                AgentAction.Percentage(percent.toDouble(), value.toDouble())
            }
            text.startsWith("Reply(prompt=") ->
                AgentAction.Reply(text.removePrefix("Reply(prompt=").removeSuffix(")"))
            text.startsWith("AskUser(question=") ->
                AgentAction.AskUser(text.removePrefix("AskUser(question=").removeSuffix(")"))
            text.startsWith("Navigate(route=") -> {
                val name = text.removePrefix("Navigate(route=").removeSuffix(")")
                AgentAction.Navigate(AppScreen.valueOf(name))
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }
}

/** Arabic description of an action, for replayed-plan subgoals. */
fun describeAction(action: AgentAction): String = when (action) {
    is AgentAction.Calculate ->
        "حساب ${formatMacroNumber(action.a)} ${action.op} ${formatMacroNumber(action.b)}"
    is AgentAction.Percentage ->
        "حساب ${formatMacroNumber(action.percent)}% من ${formatMacroNumber(action.value)}"
    is AgentAction.CurrentTime -> "معرفة الوقت والتاريخ الحالي"
    is AgentAction.Navigate -> "الانتقال إلى شاشة " + when (action.route) {
        AppScreen.CHAT -> "المحادثة"
        AppScreen.DOWNLOAD -> "تحميل النماذج"
        AppScreen.SETTINGS -> "الإعدادات"
    }
    is AgentAction.Reply -> "الإجابة: ${action.prompt.take(60)}"
    is AgentAction.AskUser -> "سؤال المستخدم: ${action.question.take(60)}"
}

private fun formatMacroNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
