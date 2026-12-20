package com.musa.ai

import com.musa.ai.agent.AgentAction
import com.musa.ai.agent.AppScreen
import com.musa.ai.agent.Planner
import com.musa.ai.agent.TurnIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST_PLAN §3-د / §2-ب — intent classification (CHAT vs calculation vs
 * navigation).
 *
 * Tests the real router: [Planner.classifyTurn] (agent/Planner.kt), the
 * single decider ChatViewModel routes on at the start of every turn
 * (Fix 7). The plan-agreement tests also check that [Planner.plan]
 * decomposes the same three TEST_PLAN example sentences into the
 * matching action, so the router and the planner cannot drift apart.
 *
 * Pure JVM, no Android framework, no network. Style matches
 * ClassifyTurnTest in UnitTests.kt (same class under test, new cases).
 */
class ChatIntentRouterTest {

    private val planner = Planner()

    // ---- The three TEST_PLAN §2-ب example sentences ----

    @Test
    fun plainChat_goesDirectChat() {
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("ما هي عاصمة مصر؟"))
    }

    @Test
    fun percentageExample_goesCalculation() {
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("احسب 15% من 850"))
    }

    @Test
    fun navigationExample_goesNavigation() {
        assertEquals(TurnIntent.NAVIGATION, planner.classifyTurn("افتح الإعدادات"))
    }

    // ---- Plain chat: more phrasings stay on the direct-chat path ----

    @Test
    fun greetingAndExplanation_goesDirectChat() {
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("مرحبا، كيف حالك؟"))
        assertEquals(
            TurnIntent.CHAT,
            planner.classifyTurn("اشرح لي كيف يعمل الذكاء الاصطناعي")
        )
        assertEquals(
            TurnIntent.CHAT,
            planner.classifyTurn("ما هو علم الفيزياء؟ أعطني شرحا يتخطى 1000 كلمة")
        )
    }

    @Test
    fun pureGreeting_goesDirectChatNeverTimeTask() {
        // Regression 2026-12-19: «اهلا» was routed to a time task.
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("اهلا"))
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("أهلاً!"))
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("السلام عليكم"))
    }

    @Test
    fun chatMentioningNumbersWithoutCalculation_goesDirectChat() {
        // A year and a plain number are not a calculation: no operator,
        // no percent marker, no calculation word.
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("ماذا حدث في عام 2026؟"))
    }

    // ---- Calculation: percentage and arithmetic phrasings ----

    @Test
    fun percentageQuestionForm_goesCalculation() {
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("كم 15% من 850"))
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("كم 15 بالمئة من 850"))
    }

    @Test
    fun arithmeticForms_goesCalculation() {
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("احسب 5 + 3"))
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("احسب 20 / 5"))
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("12 * 4"))
    }

    @Test
    fun dateIsNotACalculation() {
        // "التاريخ 2026-12-05" looks like subtraction but is a date:
        // parseCalculation refuses it, and the time word routes it to
        // ACTION (current time/date), never CALCULATION.
        assertEquals(TurnIntent.ACTION, planner.classifyTurn("التاريخ 2026-12-05"))
    }

    // ---- Navigation: settings / models screen / back to chat ----

    @Test
    fun openModelsScreen_goesNavigation() {
        assertEquals(TurnIntent.NAVIGATION, planner.classifyTurn("افتح شاشة النماذج"))
        assertEquals(TurnIntent.NAVIGATION, planner.classifyTurn("حمّل نموذج جديد"))
    }

    @Test
    fun backToChat_goesNavigation() {
        assertEquals(TurnIntent.NAVIGATION, planner.classifyTurn("ارجع للمحادثة"))
    }

    @Test
    fun navigationWinsOverCalculation() {
        // Phone-task signals win over everything else (Planner KDoc):
        // an explicit navigation command is a task even when the same
        // sentence also contains a calculation.
        assertEquals(
            TurnIntent.NAVIGATION,
            planner.classifyTurn("افتح الإعدادات واحسب 5 + 3")
        )
    }

    // ---- Action: time reads and phone verbs (not chat, not calc) ----

    @Test
    fun timeQuestion_goesAction() {
        assertEquals(TurnIntent.ACTION, planner.classifyTurn("الساعة كم دلوقتي؟"))
        assertEquals(TurnIntent.ACTION, planner.classifyTurn("كم الساعة؟"))
    }

    @Test
    fun phoneControlPrompt_goesAction() {
        assertEquals(
            TurnIntent.ACTION,
            planner.classifyTurn("ما المهام التي تستطيع تنفيذها على هاتفي؟")
        )
    }

    // ---- Router and planner agree on the same sentence ----

    @Test
    fun plan_percentageExample_isPercentageAction() {
        val plan = planner.plan("احسب 15% من 850")
        assertEquals(1, plan.subgoals.size)
        val action = plan.subgoals[0].action as AgentAction.Percentage
        assertEquals(15.0, action.percent, 0.0)
        assertEquals(850.0, action.value, 0.0)
    }

    @Test
    fun plan_navigationExample_navigatesToSettings() {
        val plan = planner.plan("افتح الإعدادات", AppScreen.CHAT)
        assertEquals(listOf(AppScreen.CHAT, AppScreen.SETTINGS), plan.utgRoute)
        val action = plan.subgoals[0].action as AgentAction.Navigate
        assertEquals(AppScreen.SETTINGS, action.route)
    }

    @Test
    fun plan_plainChat_isSingleReply() {
        val plan = planner.plan("ما هي عاصمة مصر؟")
        assertEquals(1, plan.subgoals.size)
        val action = plan.subgoals[0].action as AgentAction.Reply
        assertEquals("ما هي عاصمة مصر؟", action.prompt)
    }

    @Test
    fun plan_timeQuestion_isCurrentTimeAction() {
        val plan = planner.plan("الساعة كم دلوقتي؟")
        assertEquals(1, plan.subgoals.size)
        assertTrue(plan.subgoals[0].action is AgentAction.CurrentTime)
    }
}
