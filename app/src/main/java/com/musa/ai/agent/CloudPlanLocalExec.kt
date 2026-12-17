package com.musa.ai.agent

import com.musa.ai.ui.home.RealAgentActionBridge

/** خطوة 1+2: السحابي يخطط مرة، والتنفيذ محلي على التليفون. */
sealed class PlanStep {
    data class OpenApp(val target: String) : PlanStep()
    data class Tap(val text: String) : PlanStep()
    data class TypeText(val text: String) : PlanStep()
    object Scroll : PlanStep()
    object Wait : PlanStep()
    data class Ask(val question: String) : PlanStep()
    object Done : PlanStep()
}

object CloudPlanner {
    fun systemPrompt(): String = """
        أنت مخطط خطوات هاتف أندرويد. أعد خطة فقط، خطوة في كل سطر، بدون شرح:
        OPEN_APP <اسم التطبيق>
        TAP <نص الزر>
        TYPE <النص>
        SCROLL
        WAIT
        ASK <سؤال للمستخدم>
        DONE
        اختم بـ DONE، أو ASK لو الطلب ناقص أو خطير.
    """.trimIndent()

    fun userPrompt(goal: String, screen: List<String>): String {
        val numbered = screen.take(30).mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")
        return "الهدف: $goal\nعناصر الشاشة الحالية مرقمة:\n$numbered"
    }

    fun parse(raw: String): List<PlanStep> {
        val steps = mutableListOf<PlanStep>()
        raw.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .forEach { line ->
                val clean = line.removePrefix("- ").removePrefix("* ").trim()
                val parts = clean.split(" ", limit = 2)
                val payload = parts.getOrNull(1)?.trim().orEmpty()
                when (parts[0].uppercase()) {
                    "OPEN_APP" -> if (payload.isNotEmpty()) steps.add(PlanStep.OpenApp(payload))
                    "TAP" -> if (payload.isNotEmpty()) steps.add(PlanStep.Tap(payload))
                    "TYPE" -> if (payload.isNotEmpty()) steps.add(PlanStep.TypeText(payload))
                    "SCROLL" -> steps.add(PlanStep.Scroll)
                    "WAIT" -> steps.add(PlanStep.Wait)
                    "ASK" -> steps.add(PlanStep.Ask(payload.ifEmpty { "هل أكمل؟" }))
                    "DONE" -> steps.add(PlanStep.Done)
                }
            }
        if (steps.none { it is PlanStep.Done || it is PlanStep.Ask }) steps.add(PlanStep.Done)
        return steps
    }
}

class LocalPlanExecutor(private val bridge: RealAgentActionBridge) {
    private val blocked = listOf("كلمة المرور", "رمز التحقق", "password", "otp")
    private val dangerous = listOf("إرسال", "ابعت", "أرسل", "send", "دفع", "شراء", "تحويل", "حذف", "مسح", "delete")

    /** ينفذ محليًا، يتحقق بعد كل خطوة، يقف عند ASK/خطر/فشل. */
    fun execute(steps: List<PlanStep>): String {
        val log = mutableListOf<String>()
        for (step in steps) {
            when (step) {
                is PlanStep.Done -> {
                    val screen = bridge.readScreenTexts().take(8)
                    return (log + "تم.").joinToString("\n") +
                        if (screen.isNotEmpty()) "\nالظاهر الآن:\n" + screen.joinToString("\n• ", prefix = "• ") else ""
                }
                is PlanStep.Ask -> return (log + step.question).joinToString("\n")
                is PlanStep.OpenApp -> {
                    if (blocked.any { step.target.contains(it, true) }) return "ممنوع تنفيذ كلمات المرور أو أكواد التحقق."
                    val (ok, msg) = bridge.openAppByName(step.target)
                    if (!ok) return (log + msg).joinToString("\n")
                    Thread.sleep(1500); log.add(msg)
                }
                is PlanStep.Tap -> {
                    if (blocked.any { step.text.contains(it, true) }) return "ممنوع لمس كلمات المرور أو أكواد التحقق."
                    if (dangerous.any { step.text.contains(it, true) })
                        return (log + "خطوة خطيرة «${step.text}» محتاجة موافقتك. أكمل؟").joinToString("\n")
                    if (!bridge.tapByText(step.text))
                        return (log + "ملقيتش زر «${step.text}» على الشاشة.").joinToString("\n")
                    Thread.sleep(800); log.add("دوست «${step.text}».")
                }
                is PlanStep.TypeText -> {
                    if (blocked.any { step.text.contains(it, true) }) return "ممنوع كتابة كلمات المرور أو أكواد التحقق."
                    if (!bridge.typeIntoFirstEditable(step.text))
                        return (log + "ملقيتش خانة كتابة.").joinToString("\n")
                    Thread.sleep(500); log.add("كتبت «${step.text}».")
                }
                PlanStep.Scroll -> { bridge.scrollDown(); Thread.sleep(600); log.add("مررت الشاشة.") }
                PlanStep.Wait -> { Thread.sleep(1000); log.add("استنيت.") }
            }
        }
        return log.joinToString("\n")
    }
}
