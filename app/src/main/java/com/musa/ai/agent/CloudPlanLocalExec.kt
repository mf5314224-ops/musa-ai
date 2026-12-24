package com.musa.ai.agent

import com.musa.ai.agent.screenmap.ScreenAction
import com.musa.ai.agent.screenmap.ScreenActionKind
import com.musa.ai.agent.screenmap.ScreenMapRecorder
import com.musa.ai.agent.screenmap.ScreenObservation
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
        قواعد: افتح التطبيق أولًا ثم انتظر ثم اكتب أو دوس داخل التطبيق نفسه،
        ولا تكتب جملة المستخدم كلها في خانة بحث. اختم بـ DONE،
        أو ASK لو الطلب ناقص أو خطير أو يحتاج معلومة من المستخدم.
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
                    .removePrefix("• ").trim()
                val parts = clean.split(" ", limit = 2)
                val payload = parts.getOrNull(1)?.trim().orEmpty()
                when (parts[0].uppercase().trimEnd(':')) {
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

    /** خطة حقيقية فيها خطوة تنفيذ واحدة على الأقل، لا DONE وحده. */
    fun hasRealSteps(steps: List<PlanStep>): Boolean =
        steps.any { it !is PlanStep.Done }
}

/**
 * نتيجة تنفيذ خطة: نص عربي بسيط للمستخدم (بلا كلام تقني ولا تفريغ
 * لعناصر الشاشة)، وخطوات متبقية عند التوقف لموافقة، وعلم فشل تحقق
 * يسمح للمخطط بإعادة التخطيط مرة من الشاشة الحالية.
 */
data class PlanExecutionResult(
    val text: String,
    val remainingSteps: List<PlanStep> = emptyList(),
    val awaitingApproval: Boolean = false,
    val verificationFailed: Boolean = false
)

class LocalPlanExecutor(
    private val bridge: RealAgentActionBridge,
    /**
     * Stage-1 screen-map (Sico-GUI): when present, every executed and
     * verified step is recorded on-device (screen fingerprint, action,
     * destination, success/failure). Null = old behaviour, no recording
     * and no extra screen reads. Recording can never break execution.
     */
    private val screenMap: ScreenMapRecorder? = null
) {
    private fun recordStep(
        beforePackage: String?,
        beforeTexts: List<String>,
        action: ScreenAction,
        success: Boolean,
        failureCode: String? = null,
        afterTexts: List<String>? = null
    ) {
        val recorder = screenMap ?: return
        try {
            recorder.record(
                ScreenObservation(
                    packageName = beforePackage,
                    visibleTexts = beforeTexts,
                    action = action,
                    destinationPackageName = bridge.currentPackageName(),
                    destinationTexts = afterTexts ?: bridge.readScreenTexts(),
                    success = success,
                    failureCode = failureCode
                )
            )
        } catch (e: Exception) {
            // Experience memory is best-effort only.
        }
    }

    /** Screen snapshot for recording; empty when recording is off. */
    private fun snapshot(): Pair<String?, List<String>> =
        if (screenMap == null) null to emptyList()
        else bridge.currentPackageName() to bridge.readScreenTexts()

    private val blocked = listOf("كلمة المرور", "رمز التحقق", "password", "otp")
    private val dangerous = listOf("إرسال", "ابعت", "أرسل", "send", "دفع", "شراء", "تحويل", "حذف", "مسح", "delete")

    /** توافق خلفي: النص فقط. */
    fun execute(steps: List<PlanStep>): String = executePlan(steps).text

    /**
     * ينفذ محليًا خطوة خطوة ويتحقق بعد كل خطوة من الشاشة، ويقف عند
     * سؤال/خطر/فشل تحقق. [approvedDangerous] موافقة صريحة واحدة
     * تُستهلك عند أول خطوة خطيرة فقط.
     * يُستدعى من خيط خلفي (فيه انتظار قصير بين الخطوات).
     */
    fun executePlan(
        steps: List<PlanStep>,
        approvedDangerous: Boolean = false
    ): PlanExecutionResult {
        val log = mutableListOf<String>()
        var approvalLeft = approvedDangerous
        for ((index, step) in steps.withIndex()) {
            val rest = steps.drop(index)
            when (step) {
                is PlanStep.Done ->
                    return PlanExecutionResult((log + "تم.").joinToString("\n"))
                is PlanStep.Ask ->
                    return PlanExecutionResult((log + step.question).joinToString("\n"))
                is PlanStep.OpenApp -> {
                    if (blocked.any { step.target.contains(it, true) })
                        return PlanExecutionResult("ممنوع تنفيذ كلمات المرور أو أكواد التحقق.")
                    val (beforePkg, beforeTexts) = snapshot()
                    val (ok, msg) = bridge.openAppByName(step.target)
                    if (!ok) {
                        recordStep(
                            beforePkg, beforeTexts,
                            ScreenAction(ScreenActionKind.OPEN_APP, step.target),
                            success = false, failureCode = "OPEN_FAILED"
                        )
                        return PlanExecutionResult((log + msg).joinToString("\n"))
                    }
                    Thread.sleep(1500)
                    recordStep(
                        beforePkg, beforeTexts,
                        ScreenAction(ScreenActionKind.OPEN_APP, step.target),
                        success = true
                    )
                    log.add(msg)
                }
                is PlanStep.Tap -> {
                    if (blocked.any { step.text.contains(it, true) })
                        return PlanExecutionResult("ممنوع لمس كلمات المرور أو أكواد التحقق.")
                    if (dangerous.any { step.text.contains(it, true) }) {
                        if (!approvalLeft) {
                            return PlanExecutionResult(
                                text = (log + "الخطوة الجاية «${step.text}» محتاجة موافقتك. أكمل؟")
                                    .joinToString("\n"),
                                remainingSteps = rest,
                                awaitingApproval = true
                            )
                        }
                        approvalLeft = false
                    }
                    val beforePkg = bridge.currentPackageName()
                    val before = bridge.readScreenTexts()
                    if (!bridge.tapByText(step.text)) {
                        recordStep(
                            beforePkg, before,
                            ScreenAction(ScreenActionKind.TAP, step.text),
                            success = false, failureCode = "NOT_FOUND",
                            afterTexts = before
                        )
                        return PlanExecutionResult(
                            text = (log + "ملقيتش «${step.text}» على الشاشة.").joinToString("\n"),
                            remainingSteps = rest,
                            verificationFailed = true
                        )
                    }
                    Thread.sleep(900)
                    val after = bridge.readScreenTexts()
                    if (before.isNotEmpty() && after.isNotEmpty() && before == after) {
                        recordStep(
                            beforePkg, before,
                            ScreenAction(ScreenActionKind.TAP, step.text),
                            success = false, failureCode = "NO_CHANGE",
                            afterTexts = after
                        )
                        return PlanExecutionResult(
                            text = (log + "دوست «${step.text}» بس الشاشة متغيرتش.").joinToString("\n"),
                            remainingSteps = steps.drop(index + 1),
                            verificationFailed = true
                        )
                    }
                    recordStep(
                        beforePkg, before,
                        ScreenAction(ScreenActionKind.TAP, step.text),
                        success = true, afterTexts = after
                    )
                    log.add("دوست «${step.text}».")
                }
                is PlanStep.TypeText -> {
                    if (blocked.any { step.text.contains(it, true) })
                        return PlanExecutionResult("ممنوع كتابة كلمات المرور أو أكواد التحقق.")
                    val (beforePkg, beforeTexts) = snapshot()
                    if (!bridge.typeIntoFirstEditable(step.text)) {
                        // No target label: typed text is never recorded.
                        recordStep(
                            beforePkg, beforeTexts,
                            ScreenAction(ScreenActionKind.TYPE),
                            success = false, failureCode = "NO_FIELD",
                            afterTexts = beforeTexts
                        )
                        return PlanExecutionResult(
                            text = (log + "ملقيتش خانة كتابة.").joinToString("\n"),
                            remainingSteps = rest,
                            verificationFailed = true
                        )
                    }
                    Thread.sleep(600)
                    val screen = bridge.readScreenTexts()
                    val probe = step.text.trim().split(" ").firstOrNull().orEmpty()
                    if (screen.isNotEmpty() && probe.isNotEmpty() &&
                        screen.none { it.contains(probe, ignoreCase = true) }
                    ) {
                        recordStep(
                            beforePkg, beforeTexts,
                            ScreenAction(ScreenActionKind.TYPE),
                            success = false, failureCode = "NOT_VISIBLE",
                            afterTexts = screen
                        )
                        return PlanExecutionResult(
                            text = (log + "كتبت «${step.text}» بس مش ظاهر على الشاشة.").joinToString("\n"),
                            remainingSteps = steps.drop(index + 1),
                            verificationFailed = true
                        )
                    }
                    recordStep(
                        beforePkg, beforeTexts,
                        ScreenAction(ScreenActionKind.TYPE),
                        success = true, afterTexts = screen
                    )
                    log.add("كتبت «${step.text}».")
                }
                PlanStep.Scroll -> {
                    val (beforePkg, beforeTexts) = snapshot()
                    val scrolled = bridge.scrollDown()
                    Thread.sleep(600)
                    recordStep(
                        beforePkg, beforeTexts,
                        ScreenAction(ScreenActionKind.SCROLL),
                        success = scrolled,
                        failureCode = if (scrolled) null else "SCROLL_FAILED"
                    )
                    log.add("مررت الشاشة.")
                }
                PlanStep.Wait -> {
                    Thread.sleep(1000)
                    log.add("استنيت الشاشة تحمل.")
                }
            }
        }
        return PlanExecutionResult(log.joinToString("\n").ifBlank { "تم." })
    }
}
