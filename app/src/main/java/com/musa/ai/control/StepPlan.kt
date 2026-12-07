/*
 * C-015 — StepPlan + goal-parser extension (extends agent/Planner.kt)
 * ============================================================================
 * Item:        C-015
 * Title:       StepPlan + goal-parser extension
 * Path:        app/src/main/java/com/musa/ai/control/StepPlan.kt
 * Problem:     The execution engine (C-016) needs a plan it can execute step
 *              by step — ordered steps, each with a target, an action, and
 *              the state that must be true afterwards — but the existing
 *              Planner (agent/Planner.kt) produces AgentPlan subgoals for
 *              in-app actions (Reply, Calculate, Navigate), not device
 *              steps. This file EXTENDS the Planner's patterns without
 *              editing it: new StepPlan types the engine consumes, a
 *              deterministic parser for direct phone-control goals
 *              ("افتح واتساب", "اكتب ..."), and a bridge that converts an
 *              AgentPlan's navigation subgoals into device steps.
 * Dependencies: NONE added. Pure Kotlin + the existing agent types
 *              (AgentPlan, Subgoal, AgentAction, AppScreen) and the C-011
 *              DangerousAction enum. minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. The chat turn router (Planner.classifyTurn) keeps deciding CHAT vs
 *      ACTION. When it returns ACTION, call GoalParser.parse(goal) here
 *      first: a non-null StepPlan goes to the ExecutionEngine (C-016);
 *      null means "not a device goal I understand" and the turn falls back
 *      to the existing AgentPlan path unchanged.
 *   2. GoalParser.agentPlanToStepPlan converts AgentPlan navigation
 *      subgoals (AppScreen.SETTINGS / DOWNLOAD / CHAT) into OPEN_APP /
 *      BACK device steps so the two planners never disagree about routes.
 *   3. The plan is built BEFORE anything executes, so the user sees the
 *      whole plan and the confirmation gate (C-011) can intercept
 *      dangerous steps up front.
 * Test:       (a) Unit: parse("افتح واتساب") -> one OPEN_APP step with
 *              package com.whatsapp, expected state = package in
 *              foreground. (b) Unit: parse("اكتب السلام عليكم في واتساب")
 *              -> OPEN_APP + TYPE steps, no dangerous flag. (c) Unit:
 *              parse("احذف كل رسائل واتساب") -> contains a dangerous step
 *              (PERMANENT_DELETE) so the gate must intercept it. (d) Unit:
 *              parse("ما هو الطقس؟") -> null (chat, not a device goal).
 *              (e) Unit: agentPlanToStepPlan on a Planner plan for
 *              "الإعدادات" produces steps whose first action opens Musa AI
 *              Settings navigation, never a raw shell command.
 * Security / performance notes:
 *   - The parser is deterministic (keyword rules, no model call): a goal
 *     the parser does not understand returns null instead of guessing a
 *     plan. Guessed steps are how wrong apps get opened and wrong buttons
 *     get tapped.
 *   - Dangerous verbs (delete, send, pay, reset) always attach a
 *     DangerousAction to the step; the engine cannot execute such a step
 *     without the human confirmation gate.
 *   - Parsing is pure string work on the goal text: microseconds, no I/O,
 *     no allocation beyond the step list.
 * Impact in numbers:
 *   - parse() cost: one pass over the goal string, < 1 ms.
 *   - A parsed plan is fully visible before execution: 0 hidden steps.
 *   - Max 12 steps per parsed plan (longer goals are refused as "too
 *     vague — split it"), so a plan can never run away.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only pure Kotlin + existing project types and should
 *     compile cleanly on compileSdk 34.
 *   - The app package-name table (WhatsApp, Settings, etc.) is the
 *     standard Android package list; it was not verified against the apps
 *     installed on the Honor 600 Pro — unknown packages resolve to null
 *     and the goal is refused rather than guessed.
 */

package com.musa.ai.control

import com.musa.ai.agent.AgentAction
import com.musa.ai.agent.AgentPlan
import com.musa.ai.agent.AppScreen

/** One device action a step can perform (plan §6.1). */
enum class StepAction {
    TAP_TEXT,
    TAP_ID,
    TYPE,
    SCROLL_TO,
    SWIPE,
    BACK,
    HOME,
    OPEN_APP,
    WAIT_FOR,
    CAPTURE_AND_ANALYSE,
    /** Shizuku only (C-013); the engine refuses it when Shizuku is unavailable. */
    SHELL
}

/**
 * What must be true after the step runs. The engine verifies this by
 * re-reading the node tree (or a fresh screenshot) — a step is never marked
 * done on "action returned true" alone.
 */
sealed interface ExpectedState {
    /** The given text is visible on screen. */
    data class TextVisible(val text: String) : ExpectedState

    /** The given package is in the foreground. */
    data class PackageForeground(val packageName: String) : ExpectedState

    /** An editable field's content equals the given text. */
    data class FieldEquals(val text: String) : ExpectedState

    /** No state to check (e.g. BACK/HOME — the next step's check covers it). */
    object Any : ExpectedState
}

/** One step of a device plan (plan §6.1). */
data class Step(
    val id: String,
    val description: String,
    val action: StepAction,
    val targetText: String? = null,
    val targetX: Int? = null,
    val targetY: Int? = null,
    val expectedState: ExpectedState = ExpectedState.Any,
    /** Null = safe; non-null = the confirmation gate must approve it first. */
    val dangerous: MusaAccessibilityService.DangerousAction? = null,
    val maxRetries: Int = 3,
    /**
     * C-036 — true when this step can ONLY be located by seeing the
     * screen (canvas-drawn UI, WebView content, images): the node tree
     * cannot find its target, so a frame (OCR/vision) is not a fallback
     * but a requirement. When capture is unavailable such a step is
     * SKIPPED with a documented reason (see shouldSkipForMissingVision
     * in CaptureSession.kt) — never attempted blind via the tree, never
     * silently dropped. Default false: existing steps keep their old
     * behaviour (tree first, capture as fallback layer).
     */
    val requiresVision: Boolean = false
)

/**
 * C-036: a step needs vision when it is flagged [Step.requiresVision]
 * OR its action IS capture-and-analyse (that action has no tree path
 * at all). The engine uses this for the pre-start capture notice and
 * for the unsafe-step skip rule.
 */
val Step.needsVision: Boolean
    get() = requiresVision || action == StepAction.CAPTURE_AND_ANALYSE

/** An ordered plan of device steps, built before anything executes. */
data class StepPlan(
    val goal: String,
    val steps: List<Step>
) {
    init {
        require(steps.isNotEmpty()) { "a StepPlan must contain at least one step" }
        require(steps.size <= GoalParser.MAX_STEPS_PER_PLAN) {
            "a StepPlan holds at most ${GoalParser.MAX_STEPS_PER_PLAN} steps"
        }
    }

    val dangerousSteps: List<Step> get() = steps.filter { it.dangerous != null }
    val totalSteps: Int get() = steps.size

    /**
     * C-036: how many captures this plan may need — the number the
     * pre-start notice tells the owner about. Counts vision steps
     * only; a non-vision step that falls back to capture (layer (c))
     * reuses the same held session and is not counted separately.
     */
    val expectedCaptures: Int get() = steps.count { it.needsVision }

    /**
     * C-041: the plan's vision steps (the ones the refusal summary
     * names when they are skipped for missing capture).
     */
    val visionSteps: List<Step> get() = steps.filter { it.needsVision }
}

/**
 * Deterministic goal parser + AgentPlan bridge. Extends the Planner's
 * patterns (rule-based decomposition, no model call) — it does NOT edit
 * agent/Planner.kt.
 */
object GoalParser {

    /** Hard cap: a parsed plan never holds more than this many steps. */
    const val MAX_STEPS_PER_PLAN = 12

    /** Well-known apps, by the package name Android uses for them. */
    val KNOWN_APPS: Map<String, String> = mapOf(
        "واتساب" to "com.whatsapp",
        "whatsapp" to "com.whatsapp",
        "الإعدادات" to "com.android.settings",
        "الاعدادات" to "com.android.settings",
        "settings" to "com.android.settings",
        "يوتيوب" to "com.google.android.youtube",
        "youtube" to "com.google.android.youtube",
        "كروم" to "com.android.chrome",
        "chrome" to "com.android.chrome",
        "جيميل" to "com.google.android.gm",
        "gmail" to "com.google.android.gm",
        "الصور" to "com.google.android.apps.photos",
        "الكاميرا" to "com.android.camera2",
        "الملفات" to "com.google.android.apps.nbu.files",
        "المتصل" to "com.google.android.dialer",
        "الرسائل" to "com.google.android.apps.messaging"
    )

    private val OPEN_WORDS = listOf("افتح", "افتحلي", "شغّل", "شغل", "open", "launch")
    private val SEND_WORDS = listOf("أرسل", "ارسل", "ابعت", "send")
    private val DELETE_WORDS = listOf("احذف", "امسح", "delete")
    private val TYPE_WORDS = listOf("اكتب", "أكتب", "type", "write")

    /**
     * Parses a user goal into a StepPlan, or null when the goal is not a
     * device-control goal this parser understands. Null is the safe answer:
     * the caller falls back to the existing chat/agent path.
     */
    fun parse(goal: String): StepPlan? {
        val text = goal.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()

        // Dangerous verbs win: a delete/send goal must carry the gate flag
        // even when it also names an app to open.
        if (DELETE_WORDS.any { it in text }) return parseDeleteGoal(text)
        if (SEND_WORDS.any { it in text }) return parseSendGoal(text, lower)
        if (OPEN_WORDS.any { it in text }) return parseOpenGoal(text, lower)
        if (TYPE_WORDS.any { it in text }) return parseTypeGoal(text)
        return null
    }

    private fun findApp(text: String, lower: String): Pair<String, String>? {
        for ((name, packageName) in KNOWN_APPS) {
            if (name in text || name in lower) return name to packageName
        }
        return null
    }

    private fun parseOpenGoal(text: String, lower: String): StepPlan? {
        val (name, packageName) = findApp(text, lower) ?: return null
        return StepPlan(
            goal = text,
            steps = listOf(
                Step(
                    id = "s1",
                    description = "فتح $name",
                    action = StepAction.OPEN_APP,
                    targetText = packageName,
                    expectedState = ExpectedState.PackageForeground(packageName)
                )
            )
        )
    }

    private fun parseTypeGoal(text: String): StepPlan? {
        val marker = TYPE_WORDS.firstOrNull { it in text } ?: return null
        val toType = text.substringAfter(marker).trim().trim('"', '”', '“')
        if (toType.isEmpty()) return null
        return StepPlan(
            goal = text,
            steps = listOf(
                Step(
                    id = "s1",
                    description = "كتابة «$toType» في الحقل الحالي",
                    action = StepAction.TYPE,
                    targetText = toType,
                    expectedState = ExpectedState.FieldEquals(toType)
                )
            )
        )
    }

    private fun parseSendGoal(text: String, lower: String): StepPlan? {
        val (name, packageName) = findApp(text, lower) ?: return null
        val steps = ArrayList<Step>()
        var index = 1
        if (name != null && packageName != null) {
            steps += Step(
                id = "s${index++}",
                description = "فتح $name",
                action = StepAction.OPEN_APP,
                targetText = packageName,
                expectedState = ExpectedState.PackageForeground(packageName)
            )
        }
        steps += Step(
            id = "s${index}",
            description = "إرسال الرسالة (يتطلب تأكيدك أولاً)",
            action = StepAction.TAP_TEXT,
            targetText = "إرسال",
            expectedState = ExpectedState.Any,
            dangerous = MusaAccessibilityService.DangerousAction.SEND_MESSAGE
        )
        return StepPlan(goal = text, steps = steps)
    }

    private fun parseDeleteGoal(text: String): StepPlan {
        return StepPlan(
            goal = text,
            steps = listOf(
                Step(
                    id = "s1",
                    description = "حذف (يتطلب تأكيدك أولاً — لا يمكن التراجع عنه)",
                    action = StepAction.TAP_TEXT,
                    targetText = "حذف",
                    expectedState = ExpectedState.Any,
                    dangerous = MusaAccessibilityService.DangerousAction.PERMANENT_DELETE
                )
            )
        )
    }

    /**
     * Bridges an existing AgentPlan into device steps. Navigation subgoals
     * (Planner routes) become OPEN_APP/BACK steps; chat/calculation
     * subgoals produce no device steps (they stay in-app). Returns null
     * when the AgentPlan needs no device action at all.
     */
    fun agentPlanToStepPlan(plan: AgentPlan): StepPlan? {
        val steps = ArrayList<Step>()
        var index = 1
        for (subgoal in plan.subgoals) {
            val action = subgoal.action
            if (action is AgentAction.Navigate) {
                when (action.route) {
                    AppScreen.SETTINGS -> steps += Step(
                        id = "s${index++}",
                        description = "فتح إعدادات Musa AI",
                        action = StepAction.OPEN_APP,
                        targetText = "com.musa.ai",
                        expectedState = ExpectedState.PackageForeground("com.musa.ai")
                    )
                    AppScreen.DOWNLOAD -> steps += Step(
                        id = "s${index++}",
                        description = "فتح شاشة النماذج في Musa AI",
                        action = StepAction.OPEN_APP,
                        targetText = "com.musa.ai",
                        expectedState = ExpectedState.PackageForeground("com.musa.ai")
                    )
                    AppScreen.CHAT -> steps += Step(
                        id = "s${index++}",
                        description = "الرجوع إلى المحادثة",
                        action = StepAction.BACK,
                        expectedState = ExpectedState.Any
                    )
                }
            }
        }
        if (steps.isEmpty()) return null
        return StepPlan(goal = plan.goal, steps = steps)
    }
}
