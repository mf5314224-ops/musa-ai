package com.musa.ai

import com.musa.ai.agent.AgentAction
import com.musa.ai.data.AgentStepEntity
import com.musa.ai.memory.ChecklistDao
import com.musa.ai.memory.ChecklistItemEntity
import com.musa.ai.memory.ChecklistUiItem
import com.musa.ai.memory.MacroDao
import com.musa.ai.memory.MacroEntity
import com.musa.ai.memory.MemoryDao
import com.musa.ai.memory.MemoryEntity
import com.musa.ai.memory.MemoryStore
import com.musa.ai.memory.TipDao
import com.musa.ai.memory.TipEntity
import com.musa.ai.memory.deserializeMacroSteps
import com.musa.ai.memory.parseAgentAction
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST_PLAN §3-د / §2-هـ — memory: tips (add/delete), macro
 * (save/run/delete), memory search.
 *
 * Tests the real store: [MemoryStore] (memory/MemoryStore.kt) over the
 * real DAO interfaces (memory/MemoryEntities.kt), with in-memory fakes
 * in the same style as UnitTests.kt (FakeTipDao / FakeMacroDao there).
 * Pure JVM, no Android framework, no network.
 *
 * "Run" of a macro is covered at the level this store owns: the saved
 * steps parse back into the exact [AgentAction]s ChatViewModel.runMacro
 * feeds to the agent loop. Executing those actions needs the
 * AgentRunner + engine and is not a unit test.
 */
class MemoryStoreTest {

    // ---- In-memory fakes for the Room DAOs (same pattern as UnitTests.kt) ----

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

    private class FakeChecklistDao : ChecklistDao {
        val items = mutableListOf<ChecklistItemEntity>()
        private var nextId = 1L

        override suspend fun insert(item: ChecklistItemEntity): Long {
            val saved = item.copy(id = nextId++)
            items.add(saved)
            return saved.id
        }

        override suspend fun getForRun(runId: String): List<ChecklistItemEntity> =
            items.filter { it.runId == runId }.sortedBy { it.orderIndex }

        override suspend fun getRecent(limit: Int): List<ChecklistItemEntity> =
            items.sortedByDescending { it.updatedAtMs }.take(limit)

        override suspend fun deleteForRun(runId: String): Int {
            val removed = items.count { it.runId == runId }
            items.removeIf { it.runId == runId }
            return removed
        }

        override suspend fun updateStatus(id: Long, status: String, updatedAtMs: Long): Int {
            val index = items.indexOfFirst { it.id == id }
            if (index < 0) return 0
            items[index] = items[index].copy(status = status, updatedAtMs = updatedAtMs)
            return 1
        }
    }

    private fun store(
        tipDao: TipDao = FakeTipDao(),
        memoryDao: MemoryDao = FakeMemoryDao(),
        macroDao: MacroDao = FakeMacroDao(),
        checklistDao: ChecklistDao = FakeChecklistDao(),
        stepsForRun: (suspend (String) -> List<AgentStepEntity>)? = null
    ): MemoryStore = MemoryStore(checklistDao, tipDao, memoryDao, macroDao, stepsForRun)

    // ---- Tips: add / list / delete (§2-هـ row 1) ----

    @Test
    fun addTip_thenListsIt() = runBlocking {
        val memoryStore = store()
        val id = memoryStore.recordTip("القاهره عاصمه", "الإسكندرية", "القاهرة هي العاصمة")
        assertTrue(id > 0)
        val tips = memoryStore.listTips()
        assertEquals(1, tips.size)
        assertEquals("القاهرة هي العاصمة", tips[0].correctBehavior)
        assertEquals("الإسكندرية", tips[0].wrongBehavior)
        assertEquals(0, tips[0].useCount)
    }

    @Test
    fun deleteTip_removesItAndReportsOne() = runBlocking {
        val memoryStore = store()
        val id = memoryStore.recordTip("القاهره", "الإسكندرية", "القاهرة هي العاصمة")
        assertEquals(1, memoryStore.deleteTip(id))
        assertTrue(memoryStore.listTips().isEmpty())
    }

    @Test
    fun deleteTip_unknownId_reportsZero() = runBlocking {
        val memoryStore = store()
        assertEquals(0, memoryStore.deleteTip(999L))
    }

    @Test
    fun addTip_sameTriggerAndCorrectionTwice_storesOnce() = runBlocking {
        val memoryStore = store()
        val first = memoryStore.recordTip("القاهره", "الإسكندرية", "القاهرة هي العاصمة")
        val second = memoryStore.recordTip("القاهره", "الإسكندرية", "القاهرة هي العاصمة")
        assertEquals(first, second)
        assertEquals(1, memoryStore.listTips().size)
    }

    @Test
    fun addTip_blankTriggerOrCorrection_returnsMinusOne() = runBlocking {
        val memoryStore = store()
        assertEquals(-1, memoryStore.recordTip("", "غلط", "صح"))
        assertEquals(-1, memoryStore.recordTip("القاهره", "غلط", "   "))
        assertTrue(memoryStore.listTips().isEmpty())
    }

    @Test
    fun recordCorrection_learnsTipFromCorrection() = runBlocking {
        val memoryStore = store()
        val id = memoryStore.recordCorrection(
            "ما هي عاصمة مصر؟", "الإسكندرية", "القاهرة هي العاصمة"
        )
        assertTrue(id > 0)
        assertEquals(1, memoryStore.listTips().size)
        assertEquals("القاهرة هي العاصمة", memoryStore.listTips()[0].correctBehavior)
    }

    @Test
    fun recordCorrection_twice_doesNotDuplicateTip() = runBlocking {
        val memoryStore = store()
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
    fun recordCorrection_blankCorrection_returnsMinusOne() = runBlocking {
        val memoryStore = store()
        assertEquals(-1, memoryStore.recordCorrection("ما هي عاصمة مصر؟", "الإسكندرية", "  "))
        assertTrue(memoryStore.listTips().isEmpty())
    }

    @Test
    fun findMatchingTips_matchesByKeywordAndApplyCountsUse() = runBlocking {
        val memoryStore = store()
        memoryStore.recordTip("القاهره", "الإسكندرية", "القاهرة هي العاصمة")
        memoryStore.recordTip("باريس", "لندن", "باريس هي عاصمة فرنسا")
        val matched = memoryStore.findMatchingTips("ما هي عاصمة القاهرة؟")
        assertEquals(1, matched.size)
        assertEquals("القاهرة هي العاصمة", matched[0].correctBehavior)
        assertTrue(memoryStore.findMatchingTips("ما هي عاصمة مصر؟").isEmpty())
        assertTrue(memoryStore.findMatchingTips("").isEmpty())
        val applied = memoryStore.applyTips("ما هي عاصمة القاهرة؟")
        assertEquals(1, applied.size)
        assertEquals(1, memoryStore.listTips()[0].useCount)
    }

    // ---- Checklist: the current task list the Memory screen shows ----

    @Test
    fun saveChecklist_roundTripsInOrder() = runBlocking {
        val memoryStore = store()
        memoryStore.saveChecklist(
            "run-1",
            listOf(
                ChecklistUiItem("حساب 5 + 3", "PENDING"),
                ChecklistUiItem("عرض النتيجة", "PENDING")
            )
        )
        val saved = memoryStore.getChecklist("run-1")
        assertEquals(2, saved.size)
        assertEquals("حساب 5 + 3", saved[0].subgoalText)
        assertEquals("عرض النتيجة", saved[1].subgoalText)
        assertEquals("PENDING", saved[0].status)
    }

    @Test
    fun saveChecklist_twice_replacesPreviousRunItems() = runBlocking {
        val memoryStore = store()
        memoryStore.saveChecklist("run-1", listOf(ChecklistUiItem("خطوة قديمة", "DONE")))
        memoryStore.saveChecklist("run-1", listOf(ChecklistUiItem("خطوة جديدة", "PENDING")))
        val saved = memoryStore.getChecklist("run-1")
        assertEquals(1, saved.size)
        assertEquals("خطوة جديدة", saved[0].subgoalText)
    }

    @Test
    fun getLastChecklist_returnsMostRecentRunOnly() = runBlocking {
        // Deterministic: insert rows with explicit updatedAtMs instead
        // of relying on two saveChecklist calls landing in different
        // milliseconds.
        val checklistDao = FakeChecklistDao()
        val now = System.currentTimeMillis()
        checklistDao.insert(
            ChecklistItemEntity(
                runId = "run-old", subgoalText = "قديمة",
                status = "DONE", orderIndex = 0, updatedAtMs = now - 10_000L
            )
        )
        checklistDao.insert(
            ChecklistItemEntity(
                runId = "run-new", subgoalText = "جديدة 1",
                status = "PENDING", orderIndex = 0, updatedAtMs = now
            )
        )
        checklistDao.insert(
            ChecklistItemEntity(
                runId = "run-new", subgoalText = "جديدة 2",
                status = "PENDING", orderIndex = 1, updatedAtMs = now
            )
        )
        val memoryStore = store(checklistDao = checklistDao)
        val last = memoryStore.getLastChecklist()
        assertEquals(2, last.size)
        assertTrue(last.all { it.runId == "run-new" })
    }

    // ---- Macros: save / run (parse-back) / delete (§2-هـ row 2) ----

    private fun sampleSteps() = listOf(
        AgentStepEntity(
            "k1", "run-1", 0, "calc-1",
            "Calculate(a=5.0, op=+, b=3.0)", "DONE", "8", 1, 0L, 1L
        ),
        AgentStepEntity(
            "k2", "run-1", 1, "reply-1",
            "Reply(prompt=ما هي عاصمة مصر؟)", "DONE", null, 1, 1L, 2L
        )
    )

    @Test
    fun saveMacroFromRun_thenListsIt() = runBlocking {
        val memoryStore = store(stepsForRun = { _ -> sampleSteps() })
        val id = memoryStore.recordFromRun("run-1", "حساب تجريبي")
        assertNotNull(id)
        val saved = memoryStore.getMacro(id!!)
        assertEquals("حساب تجريبي", saved?.name)
        assertEquals(2, deserializeMacroSteps(saved!!.stepsJson).size)
        assertEquals(1, memoryStore.listMacros().size)
    }

    @Test
    fun saveMacroFromRun_emptyRun_returnsNull() = runBlocking {
        val memoryStore = store(stepsForRun = { _ -> emptyList() })
        assertNull(memoryStore.recordFromRun("run-empty", "فارغ"))
        assertTrue(memoryStore.listMacros().isEmpty())
    }

    @Test
    fun runMacro_savedStepsParseBackToSameActions() = runBlocking {
        // This is the replay half of ChatViewModel.runMacro: the macro's
        // recorded steps must parse back into the exact actions the
        // agent loop ran originally, in the same order.
        val memoryStore = store(stepsForRun = { _ -> sampleSteps() })
        val id = memoryStore.recordFromRun("run-1", "حساب تجريبي")!!
        val saved = memoryStore.getMacro(id)!!
        val actions = deserializeMacroSteps(saved.stepsJson)
            .mapNotNull { parseAgentAction(it.argsJson) }
        assertEquals(2, actions.size)
        val calc = actions[0] as AgentAction.Calculate
        assertEquals(5.0, calc.a, 0.0)
        assertEquals("+", calc.op)
        assertEquals(3.0, calc.b, 0.0)
        assertEquals(AgentAction.Reply("ما هي عاصمة مصر؟"), actions[1])
    }

    @Test
    fun deleteMacro_removesItAndReportsOne() = runBlocking {
        val memoryStore = store(stepsForRun = { _ -> sampleSteps() })
        val id = memoryStore.recordFromRun("run-1", "حساب تجريبي")!!
        assertEquals(1, memoryStore.deleteMacro(id))
        assertNull(memoryStore.getMacro(id))
        assertTrue(memoryStore.listMacros().isEmpty())
    }

    @Test
    fun deleteMacro_unknownId_reportsZero() = runBlocking {
        val memoryStore = store()
        assertEquals(0, memoryStore.deleteMacro(999L))
    }

    // ---- Memory search (§2-هـ row 3) ----

    @Test
    fun searchMemory_returnsMostSimilarFirst() = runBlocking {
        val memoryStore = store()
        memoryStore.remember("القاهرة هي عاصمة مصر")
        memoryStore.remember("وصفة كعكة الشوكولاتة بالفرن")
        val results = memoryStore.recall("ما هي عاصمة مصر؟")
        assertTrue(results.isNotEmpty())
        assertEquals("القاهرة هي عاصمة مصر", results[0].text)
        assertTrue(results[0].score > 0.0)
    }

    @Test
    fun searchMemory_emptyQuery_returnsEmpty() = runBlocking {
        val memoryStore = store()
        memoryStore.remember("القاهرة هي عاصمة مصر")
        assertEquals(emptyList<com.musa.ai.memory.MemoryRecall>(), memoryStore.recall(""))
        assertEquals(emptyList<com.musa.ai.memory.MemoryRecall>(), memoryStore.recall("   "))
    }

    @Test
    fun searchMemory_blankText_isNotStored() = runBlocking {
        val memoryStore = store()
        assertEquals(-1, memoryStore.remember("   "))
        assertEquals(emptyList<com.musa.ai.memory.MemoryRecall>(), memoryStore.recall("القاهرة"))
    }

    @Test
    fun searchMemory_topK_limitsResults() = runBlocking {
        val memoryStore = store()
        repeat(4) { memoryStore.remember("القاهرة هي عاصمة مصر رقم $it") }
        val results = memoryStore.recall("ما هي عاصمة مصر؟", topK = 2)
        assertEquals(2, results.size)
    }

    @Test
    fun pruneOld_dropsMemoriesOlderThan90Days() = runBlocking {
        val dao = FakeMemoryDao()
        val now = System.currentTimeMillis()
        val dayMs = 24L * 60L * 60L * 1000L
        dao.insert(
            MemoryEntity(text = "قديمة", createdAtMs = now - 100 * dayMs, vectorJson = "")
        )
        dao.insert(
            MemoryEntity(text = "حديثة", createdAtMs = now - 10 * dayMs, vectorJson = "")
        )
        val memoryStore = store(memoryDao = dao)
        memoryStore.pruneOld()
        assertEquals(1, dao.count())
        assertEquals("حديثة", dao.getAll()[0].text)
    }

    @Test
    fun pruneOld_capsTotalAtMaxCountKeepingNewest() = runBlocking {
        val dao = FakeMemoryDao()
        val now = System.currentTimeMillis()
        repeat(4) { i ->
            dao.insert(
                MemoryEntity(
                    text = "ذاكرة $i",
                    createdAtMs = now + i,
                    vectorJson = ""
                )
            )
        }
        val memoryStore = store(memoryDao = dao)
        memoryStore.pruneOld(maxAgeDays = 365, maxCount = 2)
        assertEquals(2, dao.count())
        val texts = dao.getAll().map { it.text }
        assertTrue(texts.contains("ذاكرة 3"))
        assertTrue(texts.contains("ذاكرة 2"))
        assertFalse(texts.contains("ذاكرة 0"))
    }
}
