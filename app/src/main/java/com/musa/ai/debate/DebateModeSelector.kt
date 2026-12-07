package com.musa.ai.debate

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ============================================================================
// C-008 — DebateModeSelector: continuous vs batch mode + batch execution
// ----------------------------------------------------------------------------
// Number:       C-008
// Title:        DebateModeSelector — continuous vs batch mode selection +
//               batch execution (defined list, stop when done, summary)
// Path:         app/src/main/java/com/musa/ai/debate/DebateModeSelector.kt
// Problem:      Round 1 had only the infinite loop: the owner could never
//               say "do this list and stop when it is done". ChatGPT
//               (Round 1 critique, objection 1) asked for exactly that —
//               a defined batch that ends. Musa's decision keeps the
//               owner-ordered infinite loop as the DEFAULT (CONTINUOUS)
//               and adds BATCH as an available option the owner can
//               choose, not the other way round. Without a real batch
//               mode the owner has no way to bound a run, and without
//               keeping CONTINUOUS the default the owner's explicit order
//               ("the debate never ends; the only stop is my word") would
//               be inverted.
// Dependencies: kotlinx-coroutines-android 1.8.1 (already in the app,
//               for StateFlow). C-001 DebateItem / RoundResult, C-003
//               DebateTaskQueue. No new dependency.
// Integration:  1) DebateOrchestrator holds `mode: DebateMode`
//               (default CONTINUOUS from DebateConfig.mode) and
//               startBatch(items) loads the defined list into the queue.
//               2) The mode selector UI (a future settings row, or the
//               C-006 screen's caller) calls selectMode() before start();
//               switching mode mid-run is rejected — stop first, then
//               switch. 3) BatchRunner is the standalone runner used by
//               tests and by any caller that wants batch semantics without
//               the full orchestrator: it runs the list in order, never
//               refills, and returns a BatchSummary.
// Test:         Unit test (JUnit, no Android, fake runOne): BatchRunner
//               with 3 items runs exactly 3 rounds in order and returns
//               a summary with itemsPlanned 3, roundsCompleted 3;
//               with an empty list it returns 0 rounds and the note
//               "no items"; selectMode(BATCH) then selectMode(CONTINUOUS)
//               while running is rejected; DebateMode default is
//               CONTINUOUS.
// Security / performance note: Batch mode bounds the work by
//               construction — at most items.size * 5 rounds (the C-003
//               round cap) and at most 2 critic calls per round. No
//               refill, no network beyond the critic calls the batch
//               itself needs, no new permission. Mode selection is local
//               state only.
// Impact (numbers): 2 modes (was 1); BATCH stops cleanly after exactly
//               the defined list — 0 refill tasks, 0 extra rounds;
//               CONTINUOUS stays the default, so existing behaviour is
//               unchanged unless the owner chooses BATCH; a 3-item batch
//               costs at most 3 items x 5 rounds x 2 calls = 30 critic
//               calls in the worst stuck case, 6 in the normal case.
// ============================================================================

/**
 * Debate mode. CONTINUOUS is the owner-ordered default: the loop never
 * ends, refills its queue, and stops only on the owner's word. BATCH is
 * the available option: run a defined list, then stop cleanly with a
 * summary. Do NOT invert this — ChatGPT asked for batch as the default
 * and Musa's decision kept CONTINUOUS as the default.
 */
enum class DebateMode {
    CONTINUOUS,
    BATCH
}

/** Summary produced when a BATCH run finishes. */
data class BatchSummary(
    val itemsPlanned: Int,
    val roundsCompleted: Long,
    val confirmedCostUsd: Double,
    val unknownCostCalls: Int,
    val note: String
) {
    fun render(): String = buildString {
        appendLine("انتهت الدفعة المحددة.")
        appendLine("عناصر مخططة: $itemsPlanned — جولات مكتملة: $roundsCompleted")
        appendLine("التكلفة المؤكدة: $${"%.4f".format(confirmedCostUsd)} — مكالمات بتكلفة مجهولة: $unknownCostCalls")
        appendLine(note)
    }.trimEnd()
}

/** Mode selection state. The orchestrator reads [selectedMode]; the UI writes it via [selectMode]. */
class DebateModeSelector(
    initialMode: DebateMode = DebateMode.CONTINUOUS
) {
    private val _selectedMode = MutableStateFlow(initialMode)
    val selectedMode: StateFlow<DebateMode> = _selectedMode.asStateFlow()

    /** True while a run is in progress; mode cannot be switched mid-run — stop first, then switch. */
    @Volatile
    var isRunning: Boolean = false
        private set

    fun markRunning(running: Boolean) {
        isRunning = running
    }

    /**
     * Selects a mode. Returns false and keeps the old mode when a run is
     * in progress — switching mid-run would leave the queue half-refilled
     * and the summary wrong, so the owner must stop first.
     */
    fun selectMode(mode: DebateMode): Boolean {
        if (isRunning) return false
        _selectedMode.value = mode
        return true
    }

    /** One-line description of a mode, for the settings row. */
    fun describe(mode: DebateMode): String = when (mode) {
        DebateMode.CONTINUOUS -> "مستمر (الافتراضي بأمر المالك): لا ينتهي أبداً، ويعيد ملء المهام تلقائياً. التوقف الوحيد كلمة «توقف» منك."
        DebateMode.BATCH -> "دفعة محددة: ينفّذ قائمة مهام محددة ثم يتوقف نظيفاً مع ملخص. لا إعادة ملء."
    }
}

/**
 * Standalone batch runner: executes a defined list of items in order
 * with the caller's one-round function, never refills, and stops cleanly
 * when the list is done. The orchestrator (C-001) implements the same
 * semantics in its loop; this class is the testable core of that
 * behaviour and the runner for callers that do not need the full loop.
 */
class BatchRunner {

    /**
     * Runs [items] in order. [runOne] is one debate round for one item.
     * [onProgress] is called after every round with (done, total).
     * Returns a summary: planned items, rounds actually completed,
     * confirmed cost and unknown-cost calls accumulated by the caller
     * through [confirmedCostUsd] / [unknownCostCalls] providers, or 0.0 / 0
     * when the caller does not track cost.
     */
    suspend fun run(
        items: List<DebateItem>,
        runOne: suspend (DebateItem) -> RoundResult,
        confirmedCostUsd: () -> Double = { 0.0 },
        unknownCostCalls: () -> Int = { 0 },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): BatchSummary {
        if (items.isEmpty()) {
            return BatchSummary(
                itemsPlanned = 0,
                roundsCompleted = 0,
                confirmedCostUsd = 0.0,
                unknownCostCalls = 0,
                note = "Batch complete: no items in the defined list, nothing ran."
            )
        }
        var rounds = 0L
        for ((index, item) in items.withIndex()) {
            runOne(item)
            rounds++
            onProgress(index + 1, items.size)
        }
        return BatchSummary(
            itemsPlanned = items.size,
            roundsCompleted = rounds,
            confirmedCostUsd = confirmedCostUsd(),
            unknownCostCalls = unknownCostCalls(),
            note = "Batch complete: defined list finished, no refill in BATCH mode."
        )
    }
}
