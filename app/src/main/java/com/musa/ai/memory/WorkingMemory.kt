package com.musa.ai.memory

/**
 * Phase 2.1 — Tier 1 working memory: the live checklist of the run
 * currently executing.
 *
 * Pure in-memory state (no Android, no Room): the AgentRunner updates
 * it as subgoals start/finish, the ViewModel copies the snapshot into
 * ChatUiState so the chat screen can show the live checklist, and the
 * finished checklist is persisted to Room by the MemoryStore.
 *
 * Status strings match [ChecklistItemEntity.status]: PENDING |
 * IN_PROGRESS | DONE | FAILED.
 */
data class ChecklistUiItem(val text: String, val status: String)

class WorkingMemory {

    private val _items = mutableListOf<ChecklistUiItem>()

    /** Snapshot of the current checklist (a copy — safe to hand to the UI). */
    val items: List<ChecklistUiItem> get() = _items.toList()

    /** Start a run: replace the checklist with the plan's subgoals. */
    fun startRun(items: List<ChecklistUiItem>) {
        _items.clear()
        _items.addAll(items)
    }

    fun markStarted(text: String) = update(text, "IN_PROGRESS")

    fun markDone(text: String) = update(text, "DONE")

    fun markFailed(text: String) = update(text, "FAILED")

    private fun update(text: String, status: String) {
        val index = _items.indexOfFirst { it.text == text }
        if (index >= 0) _items[index] = _items[index].copy(status = status)
    }
}
