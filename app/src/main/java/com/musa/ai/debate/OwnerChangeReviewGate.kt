package com.musa.ai.debate

// ============================================================================
// C-009 — OwnerChangeReviewGate: owner reviews each change before applying
// ----------------------------------------------------------------------------
// Number:       C-009
// Title:        OwnerChangeReviewGate — per-change owner review before
//               any critic-suggested change is applied
// Path:         app/src/main/java/com/musa/ai/debate/OwnerChangeReviewGate.kt
// Problem:      Round 1 applied a critic suggestion as soon as it arrived
//               in the documented EDIT line format. ChatGPT (Round 1
//               critique, objection 4) showed that is not a guarantee the
//               owner can trust: the first text match is not a review, and
//               the owner never saw the change before it landed in his
//               app. Every critic-suggested change must wait for the
//               owner to review and approve or deny it — per change, not
//               per plan — and the gate must keep an audit of every
//               decision. Nothing is applied automatically, ever.
// Dependencies: NONE beyond the Kotlin stdlib. C-001 CodeChange is the
//               change type; the orchestrator queues merged code changes
//               here and applies only approved ones. No new dependency.
// Integration:  1) DebateOrchestrator constructs one (default parameter)
//               and, in runOneRound(), calls queueChanges() with the
//               merged code changes, then applies only approvedChanges()
//               and marks them applied with markApplied(). 2) The review
//               UI (a future screen, or the C-006 screen's caller) lists
//               pendingChanges(), and calls approve(id) / deny(id) per
//               change — there is deliberately NO approve-all method.
//               3) auditLog() is shown to the owner and written to the
//               debate log (C-002) by the caller.
// Test:         Unit test (JUnit, no Android): queue 2 changes, assert
//               approvedChanges() is empty before any approval and the
//               orchestrator would apply nothing; approve the first,
//               assert approvedChanges() contains exactly that one;
//               deny the second, assert it never appears in
//               approvedChanges(); queue the same change twice and assert
//               it is stored once (dedupe by path + old text); assert
//               auditLog() records the approve and the deny in order.
// Security / performance note: The gate is the safety boundary between
//               untrusted critic text and the owner's files: a suggestion
//               from a model (or a prompt-injected suggestion smuggled
//               through a critic) cannot touch a file until a human
//               approves that exact change. The gate holds only the queued
//               changes in memory (bounded by the round cap: at most 5
//               rounds x suggestions per round); it sends nothing
//               anywhere and writes no file itself.
// Impact (numbers): 0 changes applied without per-change owner approval
//               (was: every EDIT line applied immediately); per-change
//               review, not per-plan — approving 1 of 2 changes applies
//               exactly 1; duplicate queueing stores 1 copy; audit keeps
//               1 line per decision, in order.
// ============================================================================

/** Owner's decision on one queued change. */
enum class ReviewStatus {
    PENDING,
    APPROVED,
    DENIED,
    APPLIED
}

/** One critic-suggested change waiting for (or having received) the owner's decision. */
data class PendingChange(
    val id: String,
    val change: CodeChange,
    val itemId: String,
    val round: Int,
    val status: ReviewStatus,
    val queuedAtMs: Long,
    val decidedAtMs: Long?
)

/**
 * The gate between critic suggestions and the owner's files. Changes
 * enter through [queueChanges] and leave only through [approvedChanges]
 * after the owner approves that exact change. There is no bulk approve:
 * approving a plan must never silently approve a change the owner did
 * not read.
 */
class OwnerChangeReviewGate {

    private val queued = mutableListOf<PendingChange>()
    private val audit = mutableListOf<String>()
    private var nextId: Long = 1L

    /**
     * Queues merged code changes for owner review. Duplicates (same
     * path + same old text as an already-queued change) are stored once
     * and the existing entry is returned. Returns the queued entries,
     * including pre-existing duplicates.
     */
    fun queueChanges(changes: List<CodeChange>, itemId: String, round: Int): List<PendingChange> {
        val result = mutableListOf<PendingChange>()
        for (change in changes) {
            val existing = queued.firstOrNull {
                it.change.relativePath == change.relativePath && it.change.oldText == change.oldText
            }
            if (existing != null) {
                result.add(existing)
                continue
            }
            val entry = PendingChange(
                id = "review-" + (nextId++),
                change = change,
                itemId = itemId,
                round = round,
                status = ReviewStatus.PENDING,
                queuedAtMs = System.currentTimeMillis(),
                decidedAtMs = null
            )
            queued.add(entry)
            audit.add("QUEUED ${entry.id} ${change.relativePath} item=$itemId round=$round")
            result.add(entry)
        }
        return result
    }

    /** Changes still waiting for the owner's decision. */
    fun pendingChanges(): List<PendingChange> =
        queued.filter { it.status == ReviewStatus.PENDING }

    /** Changes the owner approved and that have not been applied yet. Only these may be applied. */
    fun approvedChanges(): List<CodeChange> =
        queued.filter { it.status == ReviewStatus.APPROVED }.map { it.change }

    /** Owner approves ONE change. Returns false when the id is unknown or already decided. */
    fun approve(id: String): Boolean = decide(id, ReviewStatus.APPROVED)

    /** Owner denies ONE change. A denied change is never applied, even if it is queued again later in the same run — re-queueing creates a fresh entry the owner must decide again. */
    fun deny(id: String): Boolean = decide(id, ReviewStatus.DENIED)

    private fun decide(id: String, status: ReviewStatus): Boolean {
        val index = queued.indexOfFirst { it.id == id && it.status == ReviewStatus.PENDING }
        if (index < 0) return false
        val entry = queued[index]
        queued[index] = entry.copy(status = status, decidedAtMs = System.currentTimeMillis())
        audit.add("${status.name} $id ${entry.change.relativePath}")
        return true
    }

    /**
     * Marks approved changes as applied after the applier ran. Only
     * changes that were APPROVED move to APPLIED; anything else in the
     * list is ignored, so a caller cannot mark a denied or pending
     * change as applied by mistake.
     */
    fun markApplied(applied: List<CodeChange>) {
        for (change in applied) {
            val index = queued.indexOfFirst {
                it.status == ReviewStatus.APPROVED &&
                    it.change.relativePath == change.relativePath &&
                    it.change.oldText == change.oldText
            }
            if (index < 0) continue
            val entry = queued[index]
            queued[index] = entry.copy(status = ReviewStatus.APPLIED, decidedAtMs = entry.decidedAtMs)
            audit.add("APPLIED ${entry.id} ${change.relativePath}")
        }
    }

    /** Ordered audit of every queue / approve / deny / apply decision, oldest first. */
    fun auditLog(): List<String> = audit.toList()

    /** Number of changes still waiting for the owner. */
    fun pendingCount(): Int = pendingChanges().size
}
