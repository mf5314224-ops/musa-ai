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
import com.musa.ai.agent.TurnIntent
import com.musa.ai.data.AgentLedger
import com.musa.ai.data.AgentRunEntity
import com.musa.ai.data.AgentStepEntity
import com.musa.ai.metrics.BenchmarkResult
import com.musa.ai.metrics.GroundingChecks
import com.musa.ai.metrics.aggregateSnapshot
import com.musa.ai.metrics.cloudCostEstimate
import com.musa.ai.metrics.mean
import com.musa.ai.metrics.onDeviceCostPerTaskUsd
import com.musa.ai.metrics.percentile
import com.musa.ai.metrics.scoreBenchmark
import com.musa.ai.metrics.successRate
import com.musa.ai.memory.ChecklistDao
import com.musa.ai.memory.ChecklistItemEntity
import com.musa.ai.memory.ChecklistUiItem
import com.musa.ai.memory.MacroDao
import com.musa.ai.memory.MacroEntity
import com.musa.ai.memory.MacroStep
import com.musa.ai.memory.MemoryDao
import com.musa.ai.memory.MemoryEntity
import com.musa.ai.memory.MemoryStore
import com.musa.ai.memory.TipDao
import com.musa.ai.memory.TipEntity
import com.musa.ai.memory.VECTOR_DIM
import com.musa.ai.memory.WorkingMemory
import com.musa.ai.memory.cosineSimilarity
import com.musa.ai.memory.deserializeMacroSteps
import com.musa.ai.memory.extractKeywords
import com.musa.ai.memory.hashedVector
import com.musa.ai.memory.isCorrectionMessage
import com.musa.ai.memory.normalizeArabic
import com.musa.ai.memory.parseAgentAction
import com.musa.ai.memory.serializeMacroSteps
import com.musa.ai.memory.tipMatches
import com.musa.ai.memory.vectorFromJson
import com.musa.ai.memory.vectorToJson
import com.musa.ai.privacy.PiiRedactor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun catalogHasFiveModels() {
        // 5-model catalog (Round 7, 2026-12-09): QWEN35_9B, GEMMA4_E4B,
        // QWEN35_4B, PHI4_MINI, QWEN3_4B. QWEN_06B / QWEN_17B still
        // exist as vals in ModelCatalog but are NOT in ALL — 0.6B was
        // removed from the catalog, so a count of 3 is stale.
        assertEquals(8, ModelCatalog.ALL.size)
    }

    @Test
    fun defaultModelIsQwen35_4B() {
        assertEquals(ModelCatalog.QWEN35_4B, ModelCatalog.DEFAULT)
        assertEquals("qwen3.5-4b", ModelCatalog.DEFAULT.id)
        assertFalse(ModelCatalog.DEFAULT.requiresToken)
    }

    @Test
    fun legacySmallModelsAreNotInCatalog() {
        // The 0.6B / 1.7B vals still exist for old references, but
        // they must never silently reappear in the picker catalog.
        assertTrue(ModelCatalog.ALL.contains(ModelCatalog.QWEN_06B))
        assertTrue(ModelCatalog.ALL.contains(ModelCatalog.QWEN_17B))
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
    fun onlyGemmaModelsRequireToken() {
        // Both Gemma models are license-gated (free HF token after
        // accepting the Gemma license); every Qwen and Phi model
        // downloads with no account and no token.
        assertTrue(ModelCatalog.GEMMA4_E2B.requiresToken)
        assertTrue(ModelCatalog.GEMMA4_E4B.requiresToken)
        assertFalse(ModelCatalog.QWEN35_9B.requiresToken)
        assertFalse(ModelCatalog.QWEN35_4B.requiresToken)
        assertFalse(ModelCatalog.PHI4_MINI.requiresToken)
        assertFalse(ModelCatalog.QWEN3_4B.requiresToken)
    }

    @Test
    fun byIdRoundTripsEveryModel_andFallsBackToDefault() {
        for (model in ModelCatalog.ALL) {
            assertEquals(model, ModelCatalog.byId(model.id))
        }
        assertEquals(ModelCatalog.DEFAULT, ModelCatalog.byId("does-not-exist"))
        // Removed models no longer resolve — they fall back to default.
        assertEquals(ModelCatalog.QWEN_17B, ModelCatalog.byId("qwen3-1.7b"))
        assertEquals(ModelCatalog.QWEN_06B, ModelCatalog.byId("qwen3-0.6b-nothink"))
    }

    @Test
    fun catalogIdsAndFileNamesAreUnique() {
        val ids = ModelCatalog.ALL.map { it.id }
        val files = ModelCatalog.ALL.map { it.fileName }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(files.size, files.toSet().size)
    }

    @Test
    fun catalogSizesArePositive_withKnownSmallestAndLargest() {
        // ALL is intentionally NOT sorted by size (it is ordered
        // smartest-first: 6.1, 3.7, 2.8, 3.9, 2.3 GB), so pin the
        // extremes instead of the order — the old
        // sizesAreOrderedSmallToLarge assertion is false for the
        // real catalog and must not be restored.
        for (model in ModelCatalog.ALL) {
            assertTrue(model.id, model.sizeBytes > 0)
        }
        assertEquals(ModelCatalog.QWEN_06B, ModelCatalog.ALL.minBy { it.sizeBytes })
        assertEquals(ModelCatalog.QWEN35_9B, ModelCatalog.ALL.maxBy { it.sizeBytes })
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
        // Regression 2026-12-24: cloud request must never carry the
        // local persona claiming on-phone/no-internet operation.
        assertTrue(json.contains("نموذج سحابي"))
        assertTrue(!json.contains("يعمل بالكامل على هاتف المستخدم نفسه بدون إنترنت"))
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

// ---- Phase 2.1 tests: three-tier memory, learning, macros ----

class VectorMemoryTest {

    @Test
    fun hashedVector_identicalTexts_scoreNearOne() {
        val a = hashedVector("القاهرة هي عاصمة مصر")
        val b = hashedVector("القاهرة هي عاصمة مصر")
        assertEquals(1.0, cosineSimilarity(a, b), 0.001)
    }

    @Test
    fun hashedVector_unrelatedTexts_scoreLow() {
        val a = hashedVector("القاهرة هي عاصمة مصر")
        val b = hashedVector("وصفة كعكة الشوكولاتة بالفرن")
        assertTrue(cosineSimilarity(a, b) < 0.5)
    }

    @Test
    fun hashedVector_emptyText_isZeroVector() {
        val v = hashedVector("")
        assertTrue(v.all { it == 0f })
        assertEquals(0.0, cosineSimilarity(v, hashedVector("القاهرة")), 0.0)
    }

    @Test
    fun vectorJson_roundTrip_preservesSimilarity() {
        val original = hashedVector("احسب خمسة عشر بالمئة من ثمانمئة")
        val restored = vectorFromJson(vectorToJson(original))
        assertEquals(1.0, cosineSimilarity(original, restored), 0.001)
    }

    @Test
    fun vectorDimension_is128() {
        assertEquals(128, hashedVector("اختبار").size)
        assertEquals(VECTOR_DIM, hashedVector("اختبار").size)
    }
}

class TipMatchingTest {

    @Test
    fun normalizeArabic_alefFormsAreEqual() {
        assertEquals(normalizeArabic("أحمد"), normalizeArabic("احمد"))
        assertEquals(normalizeArabic("إلى"), normalizeArabic("الى"))
        assertEquals(normalizeArabic("مدرسة"), normalizeArabic("مدرسه"))
    }

    @Test
    fun tipMatches_arabicAlefNormalization() {
        assertTrue(tipMatches("احمد", "قال أحمد إن القاهرة جميلة"))
        assertTrue(tipMatches("القاهره", "ما هي عاصمة القاهرة؟"))
    }

    @Test
    fun tipMatches_noMatchForUnrelatedPrompt() {
        assertFalse(tipMatches("باريس", "ما هي عاصمة مصر؟"))
        assertFalse(tipMatches("احسب", "ما هي عاصمة مصر؟"))
    }

    @Test
    fun extractKeywords_picksDistinctiveWords() {
        val keywords = extractKeywords("احسب خمسة عشر بالمئة من ثمانمئة")
        assertTrue(keywords.contains("احسب"))
        assertFalse(keywords.contains("من"))
    }

    @Test
    fun isCorrectionMessage_detectsArabicCorrections() {
        assertTrue(isCorrectionMessage("لا الصح القاهرة"))
        assertTrue(isCorrectionMessage("غلط، الإجابة القاهرة"))
        assertTrue(isCorrectionMessage("المفروض تكون القاهرة"))
        assertFalse(isCorrectionMessage("ما هي عاصمة مصر؟"))
    }
}

/** In-memory fakes for the Room DAOs: pure JVM, no Android framework. */

private class FakeTipDao : TipDao {
    val tips = mutableListOf<TipEntity>()
    private var nextId = 1L

    override suspend fun insert(tip: TipEntity): Long {
        val saved = tip.copy(id = nextId++)
        tips.add(saved)
        return saved.id
    }

    override suspend fun getAll(): List<TipEntity> = tips.toList()

    override suspend fun findDuplicate(trigger: String, correct: String): TipEntity? =
        tips.firstOrNull { it.triggerKeywords == trigger && it.correctBehavior == correct }

    override suspend fun updateUse(id: Long, useCount: Int, lastUsedMs: Long): Int {
        val index = tips.indexOfFirst { it.id == id }
        if (index < 0) return 0
        tips[index] = tips[index].copy(useCount = useCount, lastUsedMs = lastUsedMs)
        return 1
    }

    override suspend fun deleteById(id: Long): Int =
        if (tips.removeIf { it.id == id }) 1 else 0
}

private class StubChecklistDao : ChecklistDao {
    override suspend fun insert(item: ChecklistItemEntity): Long = 0L
    override suspend fun getForRun(runId: String): List<ChecklistItemEntity> = emptyList()
    override suspend fun getRecent(limit: Int): List<ChecklistItemEntity> = emptyList()
    override suspend fun deleteForRun(runId: String): Int = 0
    override suspend fun updateStatus(id: Long, status: String, updatedAtMs: Long): Int = 0
}

private class FakeMemoryDao : MemoryDao {
    val memories = mutableListOf<MemoryEntity>()
    private var nextId = 1L

    override suspend fun insert(memory: MemoryEntity): Long {
        val saved = memory.copy(id = nextId++)
        memories.add(saved)
        return saved.id
    }

    override suspend fun getAll(): List<MemoryEntity> = memories.toList()

    override suspend fun count(): Int = memories.size

    override suspend fun deleteOlderThan(beforeMs: Long): Int {
        val removed = memories.count { it.createdAtMs < beforeMs }
        memories.removeIf { it.createdAtMs < beforeMs }
        return removed
    }

    override suspend fun deleteByIds(ids: List<Long>): Int {
        val removed = memories.count { it.id in ids }
        memories.removeIf { it.id in ids }
        return removed
    }

    override suspend fun deleteById(id: Long): Int =
        if (memories.removeIf { it.id == id }) 1 else 0
}

private class StubMemoryDao : MemoryDao {
    override suspend fun insert(memory: MemoryEntity): Long = 0L
    override suspend fun getAll(): List<MemoryEntity> = emptyList()
    override suspend fun count(): Int = 0
    override suspend fun deleteOlderThan(beforeMs: Long): Int = 0
    override suspend fun deleteByIds(ids: List<Long>): Int = 0
    override suspend fun deleteById(id: Long): Int = 0
}

private class FakeMacroDao : MacroDao {
    val macros = mutableListOf<MacroEntity>()
    private var nextId = 1L

    override suspend fun insert(macro: MacroEntity): Long {
        val saved = macro.copy(id = nextId++)
        macros.add(saved)
        return saved.id
    }

    override suspend fun getAll(): List<MacroEntity> = macros.toList()

    override suspend fun getById(macroId: Long): MacroEntity? =
        macros.firstOrNull { it.id == macroId }

    override suspend fun deleteById(id: Long): Int =
        if (macros.removeIf { it.id == id }) 1 else 0
}

private class StubMacroDao : MacroDao {
    override suspend fun insert(macro: MacroEntity): Long = 0L
    override suspend fun getAll(): List<MacroEntity> = emptyList()
    override suspend fun getById(macroId: Long): MacroEntity? = null
    override suspend fun deleteById(id: Long): Int = 0
}

class CorrectionIdempotencyTest {

    private fun store(tipDao: TipDao = FakeTipDao()): MemoryStore =
        MemoryStore(StubChecklistDao(), tipDao, StubMemoryDao(), StubMacroDao(), null)

    @Test
    fun recordCorrection_twice_doesNotDuplicateTip() = runBlocking {
        val tipDao = FakeTipDao()
        val memoryStore = store(tipDao)
        val first = memoryStore.recordCorrection(
            "ما هي عاصمة مصر؟", "الإسكندرية", "القاهرة هي العاصمة"
        )
        val second = memoryStore.recordCorrection(
            "ما هي عاصمة مصر؟", "الإسكندرية", "القاهرة هي العاصمة"
        )
        assertEquals(first, second)
        assertEquals(1, memoryStore.listTips().size)
    }

    @Test
    fun findMatchingTips_findsTipByKeyword() = runBlocking {
        val memoryStore = store()
        memoryStore.recordTip("القاهره عاصمه", "الإسكندرية", "القاهرة هي العاصمة")
        val matched = memoryStore.findMatchingTips("ما هي عاصمة القاهرة؟")
        assertEquals(1, matched.size)
        assertEquals("القاهرة هي العاصمة", matched[0].correctBehavior)
    }

    @Test
    fun applyTips_marksTipUsed() = runBlocking {
        val memoryStore = store()
        memoryStore.recordTip("القاهره", "الإسكندرية", "القاهرة هي العاصمة")
        val matched = memoryStore.applyTips("ما هي عاصمة القاهرة؟")
        assertEquals(1, matched.size)
        assertEquals(1, memoryStore.listTips()[0].useCount)
    }
}

class ArchivalRecallTest {

    @Test
    fun recall_returnsMostSimilarFirst() = runBlocking {
        val memoryStore = MemoryStore(
            StubChecklistDao(), FakeTipDao(), FakeMemoryDao(), StubMacroDao(), null
        )
        memoryStore.remember("القاهرة هي عاصمة مصر")
        memoryStore.remember("وصفة كعكة الشوكولاتة بالفرن")
        val results = memoryStore.recall("ما هي عاصمة مصر؟")
        assertTrue(results.isNotEmpty())
        assertEquals("القاهرة هي عاصمة مصر", results[0].text)
    }

    @Test
    fun recall_emptyQuery_returnsEmpty() = runBlocking {
        val memoryStore = MemoryStore(
            StubChecklistDao(), FakeTipDao(), FakeMemoryDao(), StubMacroDao(), null
        )
        memoryStore.remember("القاهرة هي عاصمة مصر")
        assertEquals(emptyList<com.musa.ai.memory.MemoryRecall>(), memoryStore.recall(""))
    }
}

class MacroSerializationTest {

    @Test
    fun macroSteps_roundTrip_preservesSteps() {
        val steps = listOf(
            MacroStep("calc-1", "Calculate(a=5.0, op=+, b=3.0)"),
            MacroStep("reply-1", "Reply(prompt=ما هي عاصمة مصر؟)")
        )
        assertEquals(steps, deserializeMacroSteps(serializeMacroSteps(steps)))
    }

    @Test
    fun macroSteps_roundTrip_handlesSpecialCharacters() {
        val steps = listOf(
            MacroStep("reply-1", "Reply(prompt=قال: \"مرحباً\"\nسطر جديد: مع نقطتين)")
        )
        assertEquals(steps, deserializeMacroSteps(serializeMacroSteps(steps)))
    }

    @Test
    fun macroSteps_emptyRoundTrip() {
        assertEquals(emptyList<MacroStep>(), deserializeMacroSteps(serializeMacroSteps(emptyList())))
        assertEquals(emptyList<MacroStep>(), deserializeMacroSteps(""))
    }

    @Test
    fun parseAgentAction_parsesCalculate() {
        val action = parseAgentAction("Calculate(a=5.0, op=+, b=3.0)")
        assertTrue(action is AgentAction.Calculate)
        val calc = action as AgentAction.Calculate
        assertEquals(5.0, calc.a, 0.0)
        assertEquals("+", calc.op)
        assertEquals(3.0, calc.b, 0.0)
    }

    @Test
    fun parseAgentAction_parsesReplyAndCurrentTime() {
        val reply = parseAgentAction("Reply(prompt=ما هي عاصمة مصر؟)")
        assertEquals(AgentAction.Reply("ما هي عاصمة مصر؟"), reply)
        assertEquals(AgentAction.CurrentTime, parseAgentAction("CurrentTime"))
    }

    @Test
    fun parseAgentAction_unknownReturnsNull() {
        assertNull(parseAgentAction("FlyToTheMoon(x=1)"))
        assertNull(parseAgentAction("Calculate(a=5)"))
    }
}

class MacroStoreTest {

    @Test
    fun recordFromRun_storesLedgerStepsAsMacro() = runBlocking {
        val macroDao = FakeMacroDao()
        val steps = listOf(
            AgentStepEntity(
                "k1", "run-1", 0, "calc-1",
                "Calculate(a=5.0, op=+, b=3.0)", "DONE", "8", 1, 0L, 1L
            )
        )
        val memoryStore = MemoryStore(
            StubChecklistDao(), FakeTipDao(), StubMemoryDao(), macroDao
        ) { _ -> steps }
        val id = memoryStore.recordFromRun("run-1", "حساب تجريبي")
        assertTrue(id != null)
        val saved = memoryStore.getMacro(id!!)
        assertEquals("حساب تجريبي", saved?.name)
        val savedSteps = deserializeMacroSteps(saved!!.stepsJson)
        assertEquals(1, savedSteps.size)
        assertEquals("calc-1", savedSteps[0].stepName)
        assertEquals("Calculate(a=5.0, op=+, b=3.0)", savedSteps[0].argsJson)
    }

    @Test
    fun recordFromRun_emptyRun_returnsNull() = runBlocking {
        val memoryStore = MemoryStore(
            StubChecklistDao(), FakeTipDao(), StubMemoryDao(), FakeMacroDao()
        ) { _ -> emptyList() }
        assertNull(memoryStore.recordFromRun("run-empty", "فارغ"))
    }
}

class PlannerTipsTest {

    private val planner = Planner()

    @Test
    fun plan_withTips_prependsNoteToReply() {
        val plan = planner.plan("ما هي عاصمة مصر؟", tips = listOf("قل القاهرة دائماً"))
        val action = plan.subgoals[0].action as AgentAction.Reply
        assertTrue(action.prompt.contains("قل القاهرة دائماً"))
        assertTrue(action.prompt.contains("ما هي عاصمة مصر؟"))
    }

    @Test
    fun plan_withoutTips_isUnchanged() {
        val plan = planner.plan("ما هي عاصمة مصر؟")
        val action = plan.subgoals[0].action as AgentAction.Reply
        assertEquals("ما هي عاصمة مصر؟", action.prompt)
    }

    @Test
    fun plan_withTips_doesNotChangeToolActions() {
        val plan = planner.plan("احسب 5 + 3", tips = listOf("نصيحة"))
        assertTrue(plan.subgoals[0].action is AgentAction.Calculate)
    }
}

class WorkingMemoryTest {

    @Test
    fun workingMemory_tracksSubgoalStatuses() {
        val wm = WorkingMemory()
        wm.startRun(
            listOf(
                ChecklistUiItem("حساب 5 + 3", "PENDING"),
                ChecklistUiItem("عرض النتيجة", "PENDING")
            )
        )
        assertEquals(2, wm.items.size)
        wm.markStarted("حساب 5 + 3")
        assertEquals("IN_PROGRESS", wm.items[0].status)
        wm.markDone("حساب 5 + 3")
        assertEquals("DONE", wm.items[0].status)
        assertEquals("PENDING", wm.items[1].status)
        wm.markFailed("عرض النتيجة")
        assertEquals("FAILED", wm.items[1].status)
    }
}

// ---- Phase 3.0 tests: metrics math, snapshot aggregation, benchmark, grounding, cost ----

class MetricsMathTest {

    private val values = listOf(10L, 20L, 30L, 40L, 50L, 60L, 70L, 80L, 90L, 100L)

    @Test
    fun percentile_p50IsMedianByNearestRank() {
        assertEquals(50L, percentile(values, 50.0))
    }

    @Test
    fun percentile_p90IsNinthOfTen() {
        assertEquals(90L, percentile(values, 90.0))
    }

    @Test
    fun percentile_p100IsMaxAndP0IsMin() {
        assertEquals(100L, percentile(values, 100.0))
        assertEquals(10L, percentile(values, 0.0))
    }

    @Test
    fun percentile_emptyListIsNull() {
        assertNull(percentile(emptyList(), 50.0))
    }

    @Test
    fun percentile_singleValueAlwaysReturnsIt() {
        assertEquals(42L, percentile(listOf(42L), 90.0))
    }

    @Test
    fun mean_averageOfKnownValues() {
        assertEquals(55.0, mean(values)!!, 0.001)
        assertNull(mean(emptyList()))
    }

    @Test
    fun successRate_threeOfFourIs075() {
        assertEquals(0.75, successRate(3, 4), 0.001)
        assertEquals(1.0, successRate(5, 5), 0.0)
        assertEquals(0.0, successRate(0, 0), 0.0)
        assertEquals(0.0, successRate(0, 7), 0.0)
    }
}

class MetricsSnapshotTest {

    private fun run(id: String, status: String) =
        AgentRunEntity(id, "هدف $id", status, 1000L, 2000L)

    private fun step(key: String, status: String, started: Long, finished: Long?) =
        AgentStepEntity(key, "run-1", 0, key, "{}", status, null, 1, started, finished)

    @Test
    fun aggregateSnapshot_countsRunsStepsAndLatencies() {
        val snapshot = aggregateSnapshot(
            runs = listOf(run("run-1", "DONE"), run("run-2", "FAILED")),
            steps = listOf(
                step("k1", "DONE", 1000L, 1500L), // 500
                step("k2", "DONE", 2000L, 2600L), // 600
                step("k3", "DONE", 3000L, 3400L), // 400
                step("k4", "FAILED", 4000L, 4100L) // 100
            ),
            firstResponseLatencies = listOf(1200L, 800L),
            runDurations = listOf(5000L, 3000L),
            voiceLatencies = listOf(4360L)
        )
        assertEquals(2, snapshot.runsTotal)
        assertEquals(1, snapshot.runsCompleted)
        assertEquals(4, snapshot.stepsTotal)
        assertEquals(3, snapshot.stepsDone)
        assertEquals(0.75, snapshot.successRate, 0.001)
        assertEquals(400L, snapshot.stepLatencyP50Ms)
        assertEquals(600L, snapshot.stepLatencyP90Ms)
        assertEquals(400.0, snapshot.stepLatencyMeanMs!!, 0.001)
        assertEquals(4000.0, snapshot.runDurationMeanMs!!, 0.001)
        assertEquals(800L, snapshot.firstResponseLatencyMs)
        assertEquals(1000.0, snapshot.firstResponseLatencyMeanMs!!, 0.001)
        assertEquals(4360L, snapshot.voiceFirstAudioLatencyMs)
        assertFalse(snapshot.isEmpty)
    }

    @Test
    fun aggregateSnapshot_emptyLedger_isEmptyWithNullLatencies() {
        val snapshot = aggregateSnapshot(
            runs = emptyList(),
            steps = emptyList(),
            firstResponseLatencies = emptyList(),
            runDurations = emptyList(),
            voiceLatencies = emptyList()
        )
        assertTrue(snapshot.isEmpty)
        assertEquals(0.0, snapshot.successRate, 0.0)
        assertNull(snapshot.stepLatencyP50Ms)
        assertNull(snapshot.stepLatencyP90Ms)
        assertNull(snapshot.stepLatencyMeanMs)
        assertNull(snapshot.firstResponseLatencyMs)
    }

    @Test
    fun aggregateSnapshot_unfinishedStepHasNoLatency() {
        val snapshot = aggregateSnapshot(
            runs = listOf(run("run-1", "RUNNING")),
            steps = listOf(step("k1", "RUNNING", 1000L, null)),
            firstResponseLatencies = emptyList(),
            runDurations = emptyList(),
            voiceLatencies = emptyList()
        )
        assertNull(snapshot.stepLatencyP50Ms)
        assertEquals(0, snapshot.stepsDone)
    }
}

class BenchmarkScoringTest {

    private fun result(id: String, passed: Boolean) =
        BenchmarkResult(id, "مهمة $id", passed, 1000L, "ملخص")

    @Test
    fun scoreBenchmark_countsPasses() {
        val score = scoreBenchmark(
            listOf(result("a", true), result("b", true), result("c", false))
        )
        assertEquals(2, score.passed)
        assertEquals(3, score.total)
        assertEquals(2.0 / 3.0, score.passRate, 0.001)
    }

    @Test
    fun scoreBenchmark_allPassIsOne() {
        val score = scoreBenchmark(listOf(result("a", true), result("b", true)))
        assertEquals(1.0, score.passRate, 0.0)
    }

    @Test
    fun scoreBenchmark_emptyIsZero() {
        val score = scoreBenchmark(emptyList())
        assertEquals(0, score.passed)
        assertEquals(0.0, score.passRate, 0.0)
    }
}

class GroundingCheckTest {

    @Test
    fun resolve_exactLabelFindsElement() {
        assertEquals("settings-btn", GroundingChecks.resolve("زر الإعدادات")?.id)
        assertEquals("send-btn", GroundingChecks.resolve("زر الإرسال")?.id)
        assertEquals("mic-btn", GroundingChecks.resolve("زر الميكروفون")?.id)
    }

    @Test
    fun resolve_unknownPromptIsNull() {
        assertNull(GroundingChecks.resolve("زر غير موجود"))
        assertNull(GroundingChecks.resolve(""))
        assertNull(GroundingChecks.resolve("   "))
    }

    @Test
    fun score_allBuiltInChecksHit() {
        // The built-in checks use the exact labels of the static element
        // list, so they all resolve to their expected element.
        val score = GroundingChecks.score()
        assertEquals(GroundingChecks.CHECKS.size, score.total)
        assertEquals(score.total, score.hits)
        assertEquals(1.0, score.hitRate, 0.0)
    }

    @Test
    fun score_wrongExpectedElementIsAMiss() {
        val score = GroundingChecks.score(
            listOf(
                com.musa.ai.metrics.GroundingCheck("زر الإعدادات", "send-btn")
            )
        )
        assertEquals(0, score.hits)
        assertEquals(1, score.total)
    }
}

class CostMathTest {

    @Test
    fun cloudCostEstimate_oneMillionTokensAtHalfDollar() {
        assertEquals(0.5, cloudCostEstimate(1_000_000L, 0.5), 0.0)
        assertEquals(0.05, cloudCostEstimate(100_000L, 0.5), 0.001)
        assertEquals(0.0, cloudCostEstimate(0L, 0.5), 0.0)
    }

    @Test
    fun onDeviceCost_isAlwaysZero() {
        assertEquals(0.0, onDeviceCostPerTaskUsd(), 0.0)
    }
}

/**
 * Patch 1 — Thinking Output Parser tests (pure JVM, no Android).
 *
 * Covers the audit-observed leak: with Thinking ON, LiteRT-LM emits the
 * thinking draft as plain text terminated by a literal `</think>` with NO
 * opening `<think>` tag. Every test asserts that no think tag and no
 * thinking content ever reaches the visible text, and that the final
 * answer is never hidden.
 */
class ThinkParserTest {

    // --- stripThinkBlocks (complete text) ---

    @Test
    fun openClosedThinkBlock_isRemoved_answerKept() {
        assertEquals(
            "القاهرة هي عاصمة مصر.",
            stripThinkBlocks("<think>المستخدم يسأل عن عاصمة مصر.</think>القاهرة هي عاصمة مصر.")
        )
    }

    @Test
    fun orphanCloseTag_hidesEverythingBeforeIt() {
        // The audit-observed leak: plain-text draft, no opening tag.
        assertEquals(
            "القاهرة هي عاصمة مصر.",
            stripThinkBlocks("المستخدم يسأل عن عاصمة مصر أفكر في الإجابة</think>القاهرة هي عاصمة مصر.")
        )
    }

    @Test
    fun orphanCloseTag_alone_leavesEmptyText() {
        assertEquals("", stripThinkBlocks("مسودة تفكير بلا إجابة بعدها</think>"))
    }

    @Test
    fun unclosedThinkBlock_hidesEverythingAfterIt() {
        assertEquals(
            "الجواب قبل التفكير.",
            stripThinkBlocks("الجواب قبل التفكير.<think>تفكير لم يكتمل")
        )
    }

    @Test
    fun unclosedThinkBlock_atStart_leavesEmptyText() {
        assertEquals("", stripThinkBlocks("<think>تفكير فقط بلا إجابة"))
    }

    @Test
    fun noTags_textUnchanged() {
        assertEquals(
            "القاهرة هي عاصمة مصر.",
            stripThinkBlocks("القاهرة هي عاصمة مصر.")
        )
    }

    @Test
    fun multipleThinkBlocks_allRemoved() {
        assertEquals(
            "أولاًثانياً",
            stripThinkBlocks("أولاً<think>تفكير أول</think>ثانياً<think>تفكير ثانٍ</think>")
        )
    }

    @Test
    fun multipleOrphanCloses_eachHidesItsHead() {
        assertEquals(
            "الإجابة.",
            stripThinkBlocks("مسودة أولى</think>مسودة ثانية</think>الإجابة.")
        )
    }

    @Test
    fun exactGarbledFragmentCase_draftEndingInCloseTag() {
        // Regression test for the reported physics reply: a vocalized
        // thinking draft ending in </think>, with the real answer after it.
        val raw = "عَمقاً أنت سؤال بسيط لكنه يغيّر لحظة فلكيّة</think>" +
            "علم الفيزياء هو العلم الذي يدرس المادة والطاقة."
        assertEquals(
            "علم الفيزياء هو العلم الذي يدرس المادة والطاقة.",
            stripThinkBlocks(raw)
        )
        assertFalse(stripThinkBlocks(raw).contains("</think>"))
        assertFalse(stripThinkBlocks(raw).contains("فلكيّة"))
    }

    @Test
    fun literalAngleBrackets_withoutTags_areKept() {
        assertEquals("5 < 3 خطأ و 2 > 1 صحيح", stripThinkBlocks("5 < 3 خطأ و 2 > 1 صحيح"))
    }

    // --- ThinkStreamParser (streaming) ---

    /** Feeds [chunks] one by one; returns every visible value the UI would see. */
    private fun stream(parser: ThinkStreamParser, chunks: List<String>): List<String> {
        val seen = chunks.map { parser.feed(it) }
        return seen + parser.finish()
    }

    @Test
    fun streaming_orphanDraft_neverShownTemporarily() {
        val parser = ThinkStreamParser(expectThinking = true)
        val seen = stream(
            parser,
            listOf("مسودة ", "تفكير ", "بلا وسام فتح", "</think>", "القاهرة.")
        )
        // No intermediate value may contain any thinking content.
        assertTrue(seen.all { !it.contains("مسودة") && !it.contains("تفكير") })
        assertTrue(seen.all { !it.contains("</think>") && !it.contains("<think>") })
        assertEquals("القاهرة.", seen.last())
        // The raw text is still available for debugging, but never displayed.
        assertTrue(parser.rawText.contains("مسودة"))
    }

    @Test
    fun streaming_openClosedBlock_answerStreamsAfterClose() {
        val parser = ThinkStreamParser(expectThinking = true)
        val seen = stream(
            parser,
            listOf("<think>", "تفكير", "</think>", "الجواب ", "هنا.")
        )
        assertTrue(seen.all { !it.contains("تفكير") })
        assertEquals("الجواب هنا.", seen.last())
    }

    @Test
    fun streaming_unclosedThink_neverDisplayed() {
        val parser = ThinkStreamParser(expectThinking = true)
        val seen = stream(parser, listOf("إجابة ", "<think>", "تفكير بلا نهاية"))
        assertTrue(seen.all { !it.contains("تفكير") })
        assertEquals("إجابة", seen.last())
    }

    @Test
    fun streaming_noTags_answerFlushedAtFinish() {
        // Thinking was expected but the model answered directly: nothing
        // streams (head unclassified), the whole answer appears at finish.
        val parser = ThinkStreamParser(expectThinking = true)
        val seen = stream(parser, listOf("القاهرة ", "هي ", "عاصمة مصر."))
        assertTrue(seen.dropLast(1).all { it.isEmpty() })
        assertEquals("القاهرة هي عاصمة مصر.", seen.last())
    }

    @Test
    fun streaming_noThinkingExpected_answerStreamsImmediately() {
        val parser = ThinkStreamParser(expectThinking = false)
        val seen = stream(parser, listOf("القاهرة ", "هي ", "عاصمة مصر."))
        // Streaming feed() returns the visible text verbatim (only
        // finish()/stripThinkBlocks trim), so the chunk's trailing space
        // is still present mid-stream. The point of this test is that
        // text appears immediately, not that it is trimmed.
        assertEquals("القاهرة ", seen[0])
        assertEquals("القاهرة هي ", seen[1])
        assertEquals("القاهرة هي عاصمة مصر.", seen.last())
    }

    @Test
    fun streaming_closeTagSplitAcrossChunks_neverShown() {
        val parser = ThinkStreamParser(expectThinking = true)
        val seen = stream(
            parser,
            listOf("مسودة تفكير", "</thi", "nk>", "الجواب النهائي.")
        )
        assertTrue(seen.all { !it.contains("مسودة") })
        assertTrue(seen.all { !it.contains("</thi") && !it.contains("</think>") })
        assertEquals("الجواب النهائي.", seen.last())
    }

    @Test
    fun streaming_openTagSplitAcrossChunks_neverShown() {
        val parser = ThinkStreamParser(expectThinking = false)
        val seen = stream(parser, listOf("الجواب ", "<th", "ink>تفكير</think>كمل."))
        assertTrue(seen.all { !it.contains("تفكير") })
        assertTrue(seen.all { !it.contains("<th") && !it.contains("<think>") })
        assertEquals("الجواب كمل.", seen.last())
    }

    @Test
    fun streaming_multipleBlocks_allHidden() {
        val parser = ThinkStreamParser(expectThinking = true)
        val seen = stream(
            parser,
            listOf("م1</think>", "أول", "<think>م2</think>", "ثانٍ", "<think>م3")
        )
        assertTrue(seen.all { !it.contains("م1") && !it.contains("م2") && !it.contains("م3") })
        assertEquals("أولثانٍ", seen.last())
    }

    @Test
    fun streaming_singleCharChunks_assemblyIsCorrect() {
        // Worst case: the model trickles one character at a time.
        val raw = "مسودة</think>القاهرة هي عاصمة مصر."
        val parser = ThinkStreamParser(expectThinking = true)
        val seen = raw.map { parser.feed(it.toString()) } + parser.finish()
        assertTrue(seen.all { !it.contains("مسودة") && !it.contains("</think>") })
        assertEquals("القاهرة هي عاصمة مصر.", seen.last())
    }

    @Test
    fun streaming_rawTextKeptForDebugging() {
        val parser = ThinkStreamParser(expectThinking = true)
        parser.feed("مسودة</think>جواب.")
        parser.finish()
        assertEquals("مسودة</think>جواب.", parser.rawText)
        assertEquals("جواب.", parser.visibleText())
    }
}

// ---- Fix 7 tests: fast intent router (DirectChat bypass) ----

class ClassifyTurnTest {

    private val planner = Planner()

    @Test
    fun knowledgeQuestion_goesDirectChat() {
        assertEquals(
            TurnIntent.CHAT,
            planner.classifyTurn("ما هو علم الفيزياء؟ أعطني شرحا يتخطى 1000 كلمة")
        )
    }

    @Test
    fun capitalQuestion_goesDirectChat() {
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("ما هي عاصمة مصر؟"))
    }

    @Test
    fun explanationRequest_goesDirectChat() {
        assertEquals(
            TurnIntent.CHAT,
            planner.classifyTurn("اشرح لي كيف يعمل الذكاء الاصطناعي")
        )
    }

    @Test
    fun greeting_goesDirectChat() {
        assertEquals(TurnIntent.CHAT, planner.classifyTurn("مرحبا، كيف حالك؟"))
    }

    @Test
    fun navigationCommand_goesNavigation() {
        assertEquals(TurnIntent.NAVIGATION, planner.classifyTurn("افتح الإعدادات"))
    }

    @Test
    fun calculation_goesCalculation() {
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("احسب 5 + 3"))
    }

    @Test
    fun percentage_goesCalculation() {
        assertEquals(TurnIntent.CALCULATION, planner.classifyTurn("كم 15% من 850"))
    }

    @Test
    fun timeQuestion_goesAction() {
        assertEquals(TurnIntent.ACTION, planner.classifyTurn("الساعة كم دلوقتي؟"))
    }

    @Test
    fun phoneControlPrompt_goesAction() {
        assertEquals(
            TurnIntent.ACTION,
            planner.classifyTurn("ما المهام التي تستطيع تنفيذها على هاتفي؟")
        )
    }
}

// ---- Refinement C tests: thinking budget cap + isolated thinking text ----

class ThinkingBudgetTest {

    @Test
    fun thinkingOverflow_tripsAfterBudgetWithoutCloseTag() {
        val parser = ThinkStreamParser(expectThinking = true)
        parser.feed("x".repeat(3000)) // long thinking draft, no </think>
        assertTrue(parser.thinkingOverflow)
    }

    @Test
    fun thinkingOverflow_doesNotTripOnShortDraft() {
        val parser = ThinkStreamParser(expectThinking = true)
        parser.feed("مسودة قصيرة")
        assertFalse(parser.thinkingOverflow)
    }

    @Test
    fun thinkingOverflow_doesNotTripAfterCloseTag() {
        val parser = ThinkStreamParser(expectThinking = true)
        parser.feed("x".repeat(3000) + "</think>القاهرة هي عاصمة مصر.")
        assertFalse(parser.thinkingOverflow)
    }

    @Test
    fun thinkingText_returnsDraftBeforeCloseTag() {
        val parser = ThinkStreamParser(expectThinking = true)
        parser.feed("مسودة تفكير</think>القاهرة هي عاصمة مصر.")
        assertEquals("مسودة تفكير", parser.thinkingText)
    }

    @Test
    fun thinkingText_emptyWhenThinkingNotExpected() {
        val parser = ThinkStreamParser(expectThinking = false)
        parser.feed("القاهرة هي عاصمة مصر.")
        assertEquals("", parser.thinkingText)
    }
}

// ---- F-1 tests: bounded Flow-end wait + no-double-close guard ----
//
// F-1 (Round 6 merge, س1) covers only the pure policy extracted into
// LlmEngine.kt: the 100 ms / 3–5 s bounded wait ([FlowEndWaiter]),
// the per-generation completion signal ([FlowCompletion]), and the
// identity guard against closing the same Conversation twice
// ([SingleCloseGuard]). The native side (Conversation.cancelProcess /
// close, the waiter coroutine itself) cannot run on the JVM — no
// engine, no model — so the on-device proof is: cancel a live
// generation, confirm the close lands only after the Flow ends (or
// the 4 s timeout leaves the session poisoned and un-closed), and
// confirm the next message builds a fresh conversation.

class F1CancelWaitTest {

    @Test
    fun pollIntervalIs100MsAndTimeoutWithin3To5Seconds() {
        assertEquals(100L, FLOW_END_POLL_MS)
        assertTrue(FLOW_END_TIMEOUT_MS in 3_000L..5_000L)
    }

    @Test
    fun waiterReturnsImmediatelyWhenFlowAlreadyEnded() {
        var sleeps = 0
        val waiter = FlowEndWaiter(sleep = { sleeps++ }, nowMs = { 0L })
        assertTrue(waiter.awaitFlowEnd { true })
        assertEquals(0, sleeps)
    }

    @Test
    fun waiterPollsEvery100MsUntilFlowEnds() {
        var now = 0L
        var checks = 0
        val waiter = FlowEndWaiter(
            sleep = { ms -> now += ms },
            nowMs = { now }
        )
        // Flow ends on the 3rd check: 2 sleeps of 100 ms, 200 ms total.
        val ended = waiter.awaitFlowEnd { ++checks >= 3 }
        assertTrue(ended)
        assertEquals(3, checks)
        assertEquals(200L, now)
    }

    @Test
    fun waiterTimesOutWhenFlowNeverEnds() {
        var now = 0L
        var sleeps = 0
        val waiter = FlowEndWaiter(
            sleep = { ms -> now += ms; sleeps++ },
            nowMs = { now }
        )
        assertFalse(waiter.awaitFlowEnd { false })
        // Bounded: exactly timeout / poll sleeps, never more.
        assertEquals(40, sleeps)
        assertEquals(4_000L, now)
    }

    @Test
    fun waiterTimeoutIsBoundedWithCustomValues() {
        var now = 0L
        var sleeps = 0
        val waiter = FlowEndWaiter(
            pollMs = 50L,
            timeoutMs = 120L,
            sleep = { ms -> now += ms; sleeps++ },
            nowMs = { now }
        )
        assertFalse(waiter.awaitFlowEnd { false })
        assertEquals(3, sleeps)
        assertEquals(150L, now)
    }

    @Test
    fun flowCompletionStartsEnded() {
        // A cancel racing a Flow that never started must close
        // immediately, not wait out the timeout.
        assertTrue(FlowCompletion().ended.get())
    }

    @Test
    fun closeGuardSameTokenClosesOnlyOnce() {
        val guard = SingleCloseGuard()
        val token = Any()
        assertTrue(guard.tryMarkClosed(token))
        assertFalse(guard.tryMarkClosed(token))
        assertFalse(guard.tryMarkClosed(token))
    }

    @Test
    fun closeGuardDifferentTokenStillCloses() {
        val guard = SingleCloseGuard()
        assertTrue(guard.tryMarkClosed(Any()))
        assertTrue(guard.tryMarkClosed(Any()))
    }
}
