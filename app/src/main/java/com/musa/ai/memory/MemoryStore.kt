package com.musa.ai.memory

import com.musa.ai.data.AgentLedger
import com.musa.ai.data.AgentStepEntity

/**
 * Phase 2.1 — the three-tier memory store + macros, on top of Room.
 *
 * Tier 1 — working checklist: live subgoal state, written by the
 *   AgentRunner via [WorkingMemory] and persisted per run here.
 * Tier 2 — tips: learned corrections. [recordCorrection] turns a user
 *   correction into a tip; [applyTips] finds the tips matching a prompt
 *   and counts their use so the Planner can be fed the correction.
 * Tier 3 — archival vector memory: [remember]/[recall] over 128-dim
 *   hashed bag-of-words vectors (see [hashedVector]) — an honest
 *   lightweight vector store: no model download, no network.
 * Macros — [recordFromRun] snapshots a completed run's ledger steps;
 *   replay parses them back into actions (see [parseAgentAction]).
 *
 * The primary constructor takes the DAOs directly so unit tests can
 * pass in-memory fakes; the secondary constructor wires the real
 * [AgentLedger] (the single Room database owner).
 */
data class MemoryRecall(val text: String, val score: Double, val createdAtMs: Long)

class MemoryStore(
    private val checklistDao: ChecklistDao,
    private val tipDao: TipDao,
    private val memoryDao: MemoryDao,
    private val macroDao: MacroDao,
    private val stepsForRun: (suspend (String) -> List<AgentStepEntity>)?
) {

    constructor(ledger: AgentLedger) : this(
        ledger.checklistDao(),
        ledger.tipDao(),
        ledger.memoryDao(),
        ledger.macroDao(),
        { runId -> ledger.getStepsForRun(runId) }
    )

    // ---- Tier 1: working checklist ----

    suspend fun saveChecklist(runId: String, items: List<ChecklistUiItem>) {
        checklistDao.deleteForRun(runId)
        val now = System.currentTimeMillis()
        items.forEachIndexed { index, item ->
            checklistDao.insert(
                ChecklistItemEntity(
                    runId = runId,
                    subgoalText = item.text,
                    status = item.status,
                    orderIndex = index,
                    updatedAtMs = now
                )
            )
        }
    }

    suspend fun getChecklist(runId: String): List<ChecklistItemEntity> =
        checklistDao.getForRun(runId)

    /** Checklist of the most recent run (for the Memory screen). */
    suspend fun getLastChecklist(): List<ChecklistItemEntity> {
        val recent = checklistDao.getRecent(50)
        val runId = recent.firstOrNull()?.runId ?: return emptyList()
        return recent.filter { it.runId == runId }
    }

    // ---- Tier 2: tips / learned corrections ----

    /**
     * Store a tip. Idempotent: the same trigger + correction returns the
     * existing tip's id instead of inserting a duplicate. Returns -1
     * when the trigger or the correction is blank.
     */
    suspend fun recordTip(
        triggerKeywords: String,
        wrongBehavior: String,
        correctBehavior: String
    ): Long {
        val trigger = normalizeArabic(triggerKeywords)
        val correct = correctBehavior.trim().take(1000)
        if (trigger.isBlank() || correct.isBlank()) return -1
        val existing = tipDao.findDuplicate(trigger, correct)
        if (existing != null) return existing.id
        val now = System.currentTimeMillis()
        return tipDao.insert(
            TipEntity(
                triggerKeywords = trigger,
                wrongBehavior = wrongBehavior.trim().take(500),
                correctBehavior = correct,
                useCount = 0,
                createdAtMs = now,
                lastUsedMs = now
            )
        )
    }

    /** All tips whose trigger keywords appear in [prompt]. */
    suspend fun findMatchingTips(prompt: String): List<TipEntity> {
        if (prompt.isBlank()) return emptyList()
        return tipDao.getAll().filter { tip -> tipMatches(tip.triggerKeywords, prompt) }
    }

    /** [findMatchingTips] + count each match as used. Returns the matches. */
    suspend fun applyTips(prompt: String): List<TipEntity> {
        val matched = findMatchingTips(prompt)
        val now = System.currentTimeMillis()
        for (tip in matched) tipDao.updateUse(tip.id, tip.useCount + 1, now)
        return matched
    }

    /**
     * Learn from a correction: the trigger is the distinctive keywords
     * of the original prompt (falling back to the correction itself),
     * the wrong behavior is the model's reply, the correct behavior is
     * the user's correction. Idempotent via [recordTip].
     */
    suspend fun recordCorrection(
        originalPrompt: String,
        wrongReply: String,
        correction: String
    ): Long {
        val cleanCorrection = correction.trim()
        if (cleanCorrection.isEmpty()) return -1
        val keywords = extractKeywords(originalPrompt)
        val trigger = if (keywords.isNotEmpty()) {
            keywords.joinToString(" ")
        } else {
            extractKeywords(cleanCorrection).joinToString(" ")
        }
        if (trigger.isBlank()) return -1
        return recordTip(trigger, wrongReply, cleanCorrection)
    }

    suspend fun listTips(): List<TipEntity> = tipDao.getAll()

    suspend fun deleteTip(id: Long): Int = tipDao.deleteById(id)

    // ---- Tier 3: archival vector memory ----

    /** Store one fact/memory. Returns the row id, or -1 for blank text. */
    suspend fun remember(text: String): Long {
        val clean = text.trim()
        if (clean.isEmpty()) return -1
        return memoryDao.insert(
            MemoryEntity(
                text = clean.take(2000),
                createdAtMs = System.currentTimeMillis(),
                vectorJson = vectorToJson(hashedVector(clean))
            )
        )
    }

    /** Top-[topK] memories by cosine similarity to [query] (score > 0 only). */
    suspend fun recall(query: String, topK: Int = 5): List<MemoryRecall> {
        val queryVector = hashedVector(query)
        if (queryVector.all { it == 0f }) return emptyList()
        return memoryDao.getAll()
            .map { entity ->
                MemoryRecall(
                    text = entity.text,
                    score = cosineSimilarity(queryVector, vectorFromJson(entity.vectorJson)),
                    createdAtMs = entity.createdAtMs
                )
            }
            .filter { it.score > 0.0 }
            .sortedByDescending { it.score }
            .take(topK)
    }

    /** Drop memories older than [maxAgeDays], then cap the total at [maxCount]. */
    suspend fun pruneOld(maxAgeDays: Int = 90, maxCount: Int = 500) {
        val cutoff = System.currentTimeMillis() - maxAgeDays * 24L * 60L * 60L * 1000L
        memoryDao.deleteOlderThan(cutoff)
        val count = memoryDao.count()
        if (count > maxCount) {
            val excess = memoryDao.getAll()
                .sortedBy { it.createdAtMs }
                .take(count - maxCount)
                .map { it.id }
            if (excess.isNotEmpty()) memoryDao.deleteByIds(excess)
        }
    }

    // ---- Macros ----

    /**
     * Snapshot a completed run's ledger steps as a macro.
     * Returns the macro id, or null when the run has no steps.
     */
    suspend fun recordFromRun(runId: String, name: String): Long? {
        val steps = stepsForRun?.invoke(runId).orEmpty()
        if (steps.isEmpty()) return null
        val macroSteps = steps.map { MacroStep(it.stepName, it.argsJson) }
        return macroDao.insert(
            MacroEntity(
                name = name.trim().ifBlank { "ماكرو" },
                createdAtMs = System.currentTimeMillis(),
                stepsJson = serializeMacroSteps(macroSteps)
            )
        )
    }

    suspend fun listMacros(): List<MacroEntity> = macroDao.getAll()

    suspend fun getMacro(id: Long): MacroEntity? = macroDao.getById(id)

    suspend fun deleteMacro(id: Long): Int = macroDao.deleteById(id)
}
