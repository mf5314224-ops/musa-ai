package com.musa.ai

import com.musa.ai.agent.AgentAction
import com.musa.ai.agent.AppScreen
import com.musa.ai.agent.AppUtg
import com.musa.ai.agent.Planner
import com.musa.ai.agent.Reflector
import com.musa.ai.agent.ScreenState
import com.musa.ai.agent.Subgoal
import com.musa.ai.agent.SubgoalStatus
import com.musa.ai.agent.TaskProgress
import com.musa.ai.data.AgentLedger
import com.musa.ai.privacy.PiiRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun catalogHasThreeModels() {
        assertEquals(3, ModelCatalog.ALL.size)
    }

    @Test
    fun defaultModelIsQwen06B() {
        assertEquals("qwen3-0.6b-nothink", ModelCatalog.DEFAULT.id)
        assertFalse(ModelCatalog.DEFAULT.requiresToken)
    }

    @Test
    fun allUrlsAreHttpsHuggingFaceResolveLinks() {
        for (model in ModelCatalog.ALL) {
            assertTrue(model.id, model.url.startsWith("https://huggingface.co/"))
            assertTrue(model.id, "/resolve/main/" in model.url)
            assertTrue(model.id, model.url.endsWith(".litertlm"))
            assertTrue(model.id, model.fileName.endsWith(".litertlm"))
            assertTrue(model.id, model.sizeBytes > 0)
        }
    }

    @Test
    fun onlyGemmaRequiresToken() {
        assertTrue(ModelCatalog.GEMMA4_E2B.requiresToken)
        assertFalse(ModelCatalog.QWEN_06B.requiresToken)
        assertFalse(ModelCatalog.QWEN_17B.requiresToken)
    }

    @Test
    fun byIdFallsBackToDefault() {
        assertEquals(ModelCatalog.DEFAULT, ModelCatalog.byId("does-not-exist"))
        assertEquals(ModelCatalog.QWEN_17B, ModelCatalog.byId("qwen3-1.7b"))
    }

    @Test
    fun sizesAreOrderedSmallToLarge() {
        val sizes = ModelCatalog.ALL.map { it.sizeBytes }
        assertEquals(sizes.sorted(), sizes)
    }
}

class TextUtilsTest {

    @Test
    fun stripThinkBlocks_removesCompleteBlock() {
        val input = "أولاً <think>تفكير داخلي طويل</think> الإجابة النهائية."
        assertEquals("أولاً  الإجابة النهائية.", stripThinkBlocks(input))
    }

    @Test
    fun stripThinkBlocks_removesUnclosedBlock() {
        val input = "بداية <think>تفكير لم يكتمل"
        assertEquals("بداية", stripThinkBlocks(input))
    }

    @Test
    fun stripThinkBlocks_leavesPlainTextUntouched() {
        val input = "إجابة عادية بدون أي تفكير."
        assertEquals(input, stripThinkBlocks(input))
    }
}

class MusaToolsTest {

    private val tools = MusaTools()

    @Test
    fun calculate_addSubtractMultiplyDivide() {
        assertEquals(7.0, tools.calculate(3.0, "+", 4.0), 0.0)
        assertEquals(5.0, tools.calculate(9.0, "-", 4.0), 0.0)
        assertEquals(42.0, tools.calculate(6.0, "*", 7.0), 0.0)
        assertEquals(4.0, tools.calculate(20.0, "/", 5.0), 0.0)
    }

    @Test
    fun percentage_fifteenPercentOf850() {
        assertEquals(127.5, tools.percentage(15.0, 850.0), 0.001)
    }

    @Test
    fun now_returnsNonEmptyTimestamp() {
        assertTrue(tools.now().isNotBlank())
        assertTrue(tools.now().length >= 10)
    }
}

class GeminiCloudClientTest {

    @Test
    fun buildRequestJson_containsPromptAndSystemPrompt() {
        val json = GeminiCloudClient.buildRequestJson(
            "ما هي عاصمة مصر؟",
            listOf("user" to "مرحباً", "model" to "أهلاً بيك")
        )
        assertTrue(json.contains("ما هي عاصمة مصر؟"))
        assertTrue(json.contains("مرحباً"))
        assertTrue(json.contains("موسى"))
        assertTrue(json.contains("generationConfig"))
    }

    @Test
    fun parseReply_extractsText() {
        val json = """
            {"candidates":[{"content":{"parts":[{"text":"القاهرة هي العاصمة."}],"role":"model"}}]}
        """.trimIndent()
        assertEquals("القاهرة هي العاصمة.", GeminiCloudClient.parseReply(json))
    }

    @Test
    fun parseReply_emptyOnNoCandidates() {
        assertEquals("", GeminiCloudClient.parseReply("""{"candidates":[]}"""))
    }
}

// ---- Phase 2.0 tests ----

class PiiRedactorTest {

    private val redactor = PiiRedactor()

    @Test
    fun redact_emailAndPhone_replacedWithPlaceholders() {
        val result = redactor.redact("تواصل معي على mahmoud@example.com أو 01012345678")
        assertTrue(result.text.contains("EMAIL_001"))
        assertTrue(result.text.contains("PHONE_001"))
        assertFalse(result.text.contains("mahmoud@example.com"))
        assertFalse(result.text.contains("01012345678"))
        assertEquals("mahmoud@example.com", result.mapping["EMAIL_001"])
        assertEquals("01012345678", result.mapping["PHONE_001"])
    }

    @Test
    fun redact_nationalIdAndCard_replaced() {
        val result = redactor.redact("رقمي القومي 29901011234567 وبطاقتي 4242424242424242")
        assertTrue(result.text.contains("NATIONAL_ID_001"))
        assertTrue(result.text.contains("CARD_001"))
        assertFalse(result.text.contains("29901011234567"))
        assertFalse(result.text.contains("4242424242424242"))
    }

    @Test
    fun redact_ordinaryLongNumber_notTreatedAsCard() {
        // 1234567890123 fails the Luhn check → left alone.
        val result = redactor.redact("رقم الطلب 1234567890123")
        assertTrue(result.text.contains("1234567890123"))
        assertFalse(result.text.contains("CARD_"))
    }

    @Test
    fun redact_googleApiKey_blockedAndRecorded() {
        val key = "AIza" + "A".repeat(35)
        val result = redactor.redact("المفتاح هو $key")
        assertFalse(result.text.contains(key))
        assertTrue(result.text.contains("SECRET_001"))
        assertTrue(result.blockedSecrets.contains("SECRET"))
        assertTrue(redactor.containsSecret(key))
    }

    @Test
    fun restore_roundTripReturnsOriginal() {
        val original = "إيميلي mahmoud@example.com ورقمي 01012345678"
        val result = redactor.redact(original)
        assertEquals(original, redactor.restore(result.text, result.mapping))
    }

    @Test
    fun inspectResponse_restoresPlaceholdersAndMasksSecrets() {
        val redacted = redactor.redact("إيميلي mahmoud@example.com")
        val key = "AIza" + "B".repeat(35)
        val inspected = redactor.inspectResponse(
            "سأراسلك على EMAIL_001، والمفتاح $key",
            redacted.mapping
        )
        assertTrue(inspected.contains("mahmoud@example.com"))
        assertFalse(inspected.contains(key))
        assertTrue(inspected.contains("[مفتاح محجوب]"))
    }

    @Test
    fun minimiseHistory_keepsLastTurnsAndTruncates() {
        val history = (1..10).map { "user" to "رسالة رقم $it" }
        val kept = redactor.minimiseHistory(history, maxTurns = 6)
        assertEquals(6, kept.size)
        assertEquals("رسالة رقم 5", kept.first().second)
        assertEquals("رسالة رقم 10", kept.last().second)
    }

    @Test
    fun passesLuhn_visaTestCardPasses() {
        assertTrue(redactor.passesLuhn("4242424242424242"))
        assertFalse(redactor.passesLuhn("1234567890123"))
    }
}

class AppUtgTest {

    @Test
    fun shortestPath_chatToSettings_isDirect() {
        assertEquals(
            listOf(AppScreen.CHAT, AppScreen.SETTINGS),
            AppUtg.shortestPath(AppScreen.CHAT, AppScreen.SETTINGS)
        )
    }

    @Test
    fun shortestPath_chatToDownload_goesViaSettings() {
        assertEquals(
            listOf(AppScreen.CHAT, AppScreen.SETTINGS, AppScreen.DOWNLOAD),
            AppUtg.shortestPath(AppScreen.CHAT, AppScreen.DOWNLOAD)
        )
    }

    @Test
    fun shortestPath_sameScreen_isSingleNode() {
        assertEquals(listOf(AppScreen.CHAT), AppUtg.shortestPath(AppScreen.CHAT, AppScreen.CHAT))
    }

    @Test
    fun nextHop_chatToDownload_isSettings() {
        assertEquals(AppScreen.SETTINGS, AppUtg.nextHop(AppScreen.CHAT, AppScreen.DOWNLOAD))
    }

    @Test
    fun navigationSubgoals_onePerHop() {
        val subgoals = AppUtg.navigationSubgoals(AppScreen.CHAT, AppScreen.DOWNLOAD)
        assertEquals(2, subgoals.size)
        assertTrue(subgoals[0].action is AgentAction.Navigate)
        assertEquals(AppScreen.SETTINGS, (subgoals[0].action as AgentAction.Navigate).route)
        assertEquals(AppScreen.DOWNLOAD, (subgoals[1].action as AgentAction.Navigate).route)
    }
}

class TaskProgressTest {

    private fun progress() = TaskProgress(
        goal = "احسب 5 + 3",
        subgoals = listOf(
            Subgoal("calc-1", "حساب 5 + 3", AgentAction.Calculate(5.0, "+", 3.0)),
            Subgoal("reply-1", "عرض النتيجة", AgentAction.Reply("جاهزة"))
        )
    )

    @Test
    fun toText_showsChecklistWithMarks() {
        val text = progress().withStatus("calc-1", SubgoalStatus.DONE).toText()
        assertTrue(text.contains("الهدف: احسب 5 + 3"))
        assertTrue(text.contains("[✓] حساب 5 + 3"))
        assertTrue(text.contains("[○] عرض النتيجة"))
    }

    @Test
    fun isComplete_onlyWhenAllDoneOrSkipped() {
        val p = progress()
        assertFalse(p.isComplete)
        assertEquals(0, p.doneCount)
        val done = p.withStatus("calc-1", SubgoalStatus.DONE)
            .withStatus("reply-1", SubgoalStatus.SKIPPED)
        assertTrue(done.isComplete)
        assertEquals(1, done.doneCount)
    }

    @Test
    fun nextPending_returnsFirstOpenSubgoal() {
        val p = progress().withStatus("calc-1", SubgoalStatus.DONE)
        assertEquals("reply-1", p.nextPending?.id)
    }
}

class ReflectorTest {

    private val reflector = Reflector()

    @Test
    fun reflect_screenChanged_confirms() {
        val before = ScreenState(AppScreen.CHAT, "aaa", 1)
        val after = ScreenState(AppScreen.CHAT, "bbb", 2)
        val result = com.musa.ai.agent.ActionResult(
            AgentAction.Navigate(AppScreen.SETTINGS), true, "تم", true
        )
        val reflection = reflector.reflect(before, after, result)
        assertTrue(reflection is com.musa.ai.agent.Reflection.Confirmed)
    }

    @Test
    fun reflect_screenUnchangedAfterNavigation_isNoChange() {
        val state = ScreenState(AppScreen.CHAT, "aaa", 1)
        val result = com.musa.ai.agent.ActionResult(
            AgentAction.Navigate(AppScreen.SETTINGS), true, "تم", true
        )
        val reflection = reflector.reflect(state, state, result)
        assertTrue(reflection is com.musa.ai.agent.Reflection.NoChange)
    }

    @Test
    fun reflect_readAction_confirmsWithoutScreenChange() {
        val state = ScreenState(AppScreen.CHAT, "aaa", 1)
        val result = com.musa.ai.agent.ActionResult(
            AgentAction.Calculate(5.0, "+", 3.0), true, "5 + 3 = 8", false
        )
        val reflection = reflector.reflect(state, state, result)
        assertTrue(reflection is com.musa.ai.agent.Reflection.Confirmed)
    }

    @Test
    fun reflect_failedAction_isFailed() {
        val state = ScreenState(AppScreen.CHAT, "aaa", 1)
        val result = com.musa.ai.agent.ActionResult(
            AgentAction.Calculate(5.0, "/", 0.0), false, "قسمة على صفر", false
        )
        val reflection = reflector.reflect(state, state, result)
        assertTrue(reflection is com.musa.ai.agent.Reflection.Failed)
    }

    @Test
    fun screenHash_isDeterministic16Hex() {
        val h1 = Reflector.screenHash(AppScreen.CHAT, "مرحباً", 3)
        val h2 = Reflector.screenHash(AppScreen.CHAT, "مرحباً", 3)
        val h3 = Reflector.screenHash(AppScreen.CHAT, "أهلاً", 3)
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
        assertEquals(16, h1.length)
        assertTrue(h1.all { it in '0'..'9' || it in 'a'..'f' })
    }
}

class IdempotencyKeyTest {

    @Test
    fun makeIdempotencyKey_deterministic16Hex() {
        val k1 = AgentLedger.makeIdempotencyKey("run-1", "calc", "{}")
        val k2 = AgentLedger.makeIdempotencyKey("run-1", "calc", "{}")
        assertEquals(k1, k2)
        assertEquals(16, k1.length)
        assertTrue(k1.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun makeIdempotencyKey_differsAcrossArgs() {
        val k1 = AgentLedger.makeIdempotencyKey("run-1", "calc", """{"a":5}""")
        val k2 = AgentLedger.makeIdempotencyKey("run-1", "calc", """{"a":6}""")
        val k3 = AgentLedger.makeIdempotencyKey("run-2", "calc", """{"a":5}""")
        assertNotEquals(k1, k2)
        assertNotEquals(k1, k3)
    }
}

class PlannerTest {

    private val planner = Planner()

    @Test
    fun plan_calculation_parsesOperands() {
        val plan = planner.plan("احسب 5 + 3")
        assertEquals(1, plan.subgoals.size)
        val action = plan.subgoals[0].action
        assertTrue(action is AgentAction.Calculate)
        val calc = action as AgentAction.Calculate
        assertEquals(5.0, calc.a, 0.0)
        assertEquals("+", calc.op)
        assertEquals(3.0, calc.b, 0.0)
    }

    @Test
    fun plan_percentage_parsesPercentAndValue() {
        val plan = planner.plan("كم 15% من 850")
        assertEquals(1, plan.subgoals.size)
        val action = plan.subgoals[0].action as AgentAction.Percentage
        assertEquals(15.0, action.percent, 0.0)
        assertEquals(850.0, action.value, 0.0)
    }

    @Test
    fun plan_timeQuestion_isCurrentTime() {
        val plan = planner.plan("الساعة كم دلوقتي؟")
        assertEquals(1, plan.subgoals.size)
        assertTrue(plan.subgoals[0].action is AgentAction.CurrentTime)
    }

    @Test
    fun plan_openSettings_routesViaUtg() {
        val plan = planner.plan("افتح الإعدادات", AppScreen.CHAT)
        assertEquals(listOf(AppScreen.CHAT, AppScreen.SETTINGS), plan.utgRoute)
        assertEquals(1, plan.subgoals.size)
        val action = plan.subgoals[0].action as AgentAction.Navigate
        assertEquals(AppScreen.SETTINGS, action.route)
    }

    @Test
    fun plan_openQuestion_isSingleReply() {
        val plan = planner.plan("ما هي عاصمة مصر؟")
        assertEquals(1, plan.subgoals.size)
        val action = plan.subgoals[0].action as AgentAction.Reply
        assertEquals("ما هي عاصمة مصر؟", action.prompt)
    }

    @Test
    fun parseCalculation_dateIsNotACalculation() {
        assertNull(planner.parseCalculation("التاريخ 2026-12-05"))
    }

    @Test
    fun parsePercentage_arabicWordsWork() {
        val parsed = planner.parsePercentage("كم 15 بالمئة من 850")
        assertEquals(15.0 to 850.0, parsed)
    }
}
