package com.musa.ai.agent

/**
 * Planner (Mobile-Agent-v2 role 1): turns a user goal into a subgoal
 * checklist before anything is executed.
 *
 * v2.0 decomposes deterministically with rules — no model call is spent
 * on planning a task the app already knows how to do. The plan is a
 * pure-text checklist ([TaskProgress]) that the Operator and Reflector
 * share, so no role carries the whole history.
 *
 * A later version can ask the on-device model to plan open-ended goals;
 * [plan] already returns the same [AgentPlan] shape for both paths.
 */
class Planner {

    companion object {
        private val CALCULATE_WORDS = listOf(
            "احسب", "اجمع", "اطرح", "اضرب", "اقسم", "حساب", "calculate", "compute"
        )
        private val PERCENT_WORDS = listOf("بالمئة", "بالمائة", "نسبة", "percent", "%")
        private val TIME_WORDS = listOf(
            "الساعة", "الوقت", "التاريخ", "النهاردة", "اليوم", "time", "date", "today"
        )
        private val GREETINGS = setOf(
            "اهلا", "أهلا", "اهلاً", "أهلاً", "مرحبا", "مرحباً", "سلام",
            "السلام عليكم", "صباح الخير", "مساء الخير", "هاي", "hello", "hi"
        )
        private val SETTINGS_WORDS = listOf("الإعدادات", "الاعدادات", "settings")
        private val DOWNLOAD_WORDS = listOf(
            "شاشة النماذج", "تحميل نموذج", "حمّل نموذج", "حمل نموذج", "النماذج", "download"
        )
        private val CHAT_WORDS = listOf(
            "المحادثة", "الدردشة", "ارجع", "chat"
        )
        /**
         * Fix 7 — explicit phone-action verbs. Deliberately tight: broad
         * words ("غير", "اعمل", "بدل") are NOT here — as substrings they
         * would misroute ordinary conversation into the agent loop.
         * "افتح" already matches "افتحلي" and "شغل" matches "شغلي"
         * (substring check); "شغّل" needs its own entry (the shadda
         * breaks the "شغل" substring).
         */
        private val PHONE_ACTION_WORDS = listOf(
            "افتح", "شغّل", "شغل", "أغلق", "اغلق", "أرسل", "ارسل", "اتصل",
            "احفظ", "امسح", "غيّر", "نفّذ", "نفذ", "تنفيذ",
            "على هاتفي", "في الهاتف", "على التليفون", "في التليفون"
        )
    }

    /**
     * Fix 7 — fast intent router. Runs BEFORE planning, at the start of
     * the turn, and is the SINGLE decider (Correction B): the caller
     * routes on this result alone and never asks Planner.plan() whether
     * a turn is chat or a task. The DEFAULT is CHAT: the Planner's own
     * default for unknown text is a single Reply subgoal, so routing it
     * direct changes nothing except skipping the loop overhead.
     * Phone-task signals win over everything else — an explicit action
     * ("افتح الإعدادات") is a task even when phrased as a question.
     * NAVIGATION and CALCULATION are split out so the caller (and the
     * trace) can tell a nav task from a calculation from a generic
     * phone action (ACTION: time reads, phone verbs).
     */
    fun classifyTurn(text: String): TurnIntent {
        val lower = text.lowercase()
        // تحية صافية = محادثة دائمًا، مهما احتوت حروفها كلمات أخرى.
        val greeting = text.trim().trim('!', '؟', '?', '.', '،', ' ')
        if (greeting in GREETINGS) return TurnIntent.CHAT
        val isNavigation =
            SETTINGS_WORDS.any { it in text } ||
                DOWNLOAD_WORDS.any { it in text } ||
                CHAT_WORDS.any { it in text }
        if (isNavigation) return TurnIntent.NAVIGATION
        if (parsePercentage(text) != null || parseCalculation(text) != null) {
            return TurnIntent.CALCULATION
        }
        val isAction =
            TIME_WORDS.any { it in lower || it in text } ||
                PHONE_ACTION_WORDS.any { it in text }
        if (isAction) return TurnIntent.ACTION
        return TurnIntent.CHAT
    }

    /**
     * Decompose [goal] into subgoals, starting from [startRoute].
     * Navigation goals get a UTG route first (Agent+P: solve the route
     * symbolically before the LLM sees the task).
     *
     * Phase 2.1: [tips] are correct behaviors learned from past
     * corrections whose triggers matched this goal. When present they
     * are prepended as a note to Reply subgoals only — tool subgoals
     * are deterministic and must not change. With no tips the plan is
     * exactly the Phase 2.0 plan.
     */
    fun plan(
        goal: String,
        startRoute: AppScreen = AppScreen.CHAT,
        tips: List<String> = emptyList()
    ): AgentPlan {
        val base = planInternal(goal, startRoute)
        if (tips.isEmpty()) return base
        val note = "ملاحظات من تصحيحات سابقة (التزم بها):\n" +
            tips.joinToString("\n") { "- $it" }
        return base.copy(
            subgoals = base.subgoals.map { subgoal ->
                val action = subgoal.action
                if (action is AgentAction.Reply) {
                    subgoal.copy(action = action.copy(prompt = "$note\n\n${action.prompt}"))
                } else {
                    subgoal
                }
            }
        )
    }

    private fun planInternal(goal: String, startRoute: AppScreen): AgentPlan {
        val text = goal.trim()
        val lower = text.lowercase()

        // 1. Navigation goals — route on the UTG first.
        val navTarget = when {
            SETTINGS_WORDS.any { it in text } -> AppScreen.SETTINGS
            DOWNLOAD_WORDS.any { it in text } -> AppScreen.DOWNLOAD
            CHAT_WORDS.any { it in text } -> AppScreen.CHAT
            else -> null
        }
        if (navTarget != null) {
            val route = AppUtg.shortestPath(startRoute, navTarget)
            val navSubgoals = AppUtg.navigationSubgoals(startRoute, navTarget)
            return AgentPlan(goal = text, subgoals = navSubgoals, utgRoute = route)
        }

        // 2. Percentage: "15% من 850" / "كم 15 بالمئة من 850".
        // The plan is just the tool step — the runner composes the final
        // answer from the step result, no extra model call is needed.
        parsePercentage(text)?.let { (percent, value) ->
            return AgentPlan(
                goal = text,
                subgoals = listOf(
                    Subgoal(
                        id = "pct-1",
                        description = "حساب $percent% من $value",
                        action = AgentAction.Percentage(percent, value)
                    )
                )
            )
        }

        // 3. Calculation: "5 + 3" / "احسب 12 * 4".
        parseCalculation(text)?.let { (a, op, b) ->
            return AgentPlan(
                goal = text,
                subgoals = listOf(
                    Subgoal(
                        id = "calc-1",
                        description = "حساب $a $op $b",
                        action = AgentAction.Calculate(a, op, b)
                    )
                )
            )
        }

        // 4. Current time / date.
        if (TIME_WORDS.any { it in lower || it in text }) {
            return AgentPlan(
                goal = text,
                subgoals = listOf(
                    Subgoal(
                        id = "time-1",
                        description = "معرفة الوقت والتاريخ الحالي",
                        action = AgentAction.CurrentTime
                    )
                )
            )
        }

        // 5. Anything else: answer with the model (single reply subgoal).
        return AgentPlan(
            goal = text,
            subgoals = listOf(
                Subgoal(
                    id = "reply-1",
                    description = "الإجابة على سؤال المستخدم",
                    action = AgentAction.Reply(text)
                )
            )
        )
    }

    /**
     * Re-plan after a failure: drop the failed subgoal, keep the rest,
     * and add one "ask the user" subgoal so the run ends with a question
     * instead of failing silently.
     */
    fun replan(progress: TaskProgress, failedSubgoalId: String, reason: String): AgentPlan {
        val remaining = progress.subgoals.filter {
            it.id != failedSubgoalId &&
                it.status != SubgoalStatus.DONE &&
                it.status != SubgoalStatus.SKIPPED
        }
        val subgoals = remaining.mapIndexed { index, subgoal ->
            subgoal.copy(id = "replan-${index + 1}")
        } + Subgoal(
            id = "ask-1",
            description = "سؤال المستخدم عن: $reason",
            action = AgentAction.AskUser(reason)
        )
        return AgentPlan(goal = progress.goal, subgoals = subgoals)
    }

    /** Parses "15% من 850" / "15 percent of 850" / "850 * 15%". Returns (percent, value). */
    fun parsePercentage(text: String): Pair<Double, Double>? {
        val numbers = Regex("""\d+(?:\.\d+)?""").findAll(text).map { it.value.toDouble() }.toList()
        if (numbers.size < 2) return null
        val hasPercentMarker = PERCENT_WORDS.any { it in text }
        if (!hasPercentMarker) return null
        // "15% من 850" → percent is the number next to %, value is the other one.
        val percentIndex = text.indexOf('%')
        return if (percentIndex >= 0) {
            val beforePercent = text.substring(0, percentIndex)
            val percentNumber = Regex("""\d+(?:\.\d+)?""").findAll(beforePercent).lastOrNull()?.value?.toDouble()
            val valueNumber = numbers.firstOrNull { it != percentNumber } ?: numbers.last()
            if (percentNumber != null) percentNumber to valueNumber else null
        } else {
            // "15 بالمئة من 850" → first number is the percent.
            numbers[0] to numbers[1]
        }
    }

    /** Parses "5 + 3", "12 * 4", "احسب 20 / 5". Returns (a, op, b). */
    fun parseCalculation(text: String): Triple<Double, String, Double>? {
        val normalized = text
            .replace("×", "*").replace("÷", "/")
            .replace("زائد", "+").replace("ناقص", "-")
            .replace("في", "*").replace("على", "/")
        val match = Regex("""(-?\d+(?:\.\d+)?)\s*([+\-*/])\s*(-?\d+(?:\.\d+)?)""").find(normalized)
            ?: return null
        val (a, op, b) = match.destructured
        // Avoid mistaking a date (2026-12-05) or a version for a calculation:
        // require a calculation word, an operator other than '-', or spaces around the operator.
        val looksLikeDate = Regex("""\d{4}-\d{1,2}-\d{1,2}""").containsMatchIn(text)
        if (looksLikeDate && op == "-") return null
        val hasCalcWord = CALCULATE_WORDS.any { it in text } || PERCENT_WORDS.none { it in text }
        val spacedOperator = Regex("""\d\s*[+*/]\s*\d""").containsMatchIn(normalized)
        if (!hasCalcWord && !spacedOperator) return null
        return Triple(a.toDouble(), op, b.toDouble())
    }
}
