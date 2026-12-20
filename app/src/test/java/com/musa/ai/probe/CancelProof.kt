package com.musa.ai.probe

/**
 * C-045 — cancel-mid-run proof as a pure verifier (unit-testable on
 * the JVM, no Android, no engine, no Room).
 *
 * The problem: `ChatViewModel.newChat()` cancels `cloudJob` and
 * `generationJob`, and clearing the ViewModel cancels
 * `viewModelScope` — but a cancelled coroutine is a claim, not a
 * proof. The proof is in OBSERVED events: after the cancel, no
 * further chunk may arrive for the cancelled run, no partial answer
 * may be persisted as a final row, no reply may appear in the
 * conversation the user left, and the next message must start in a
 * clean cell (a new message id, empty text) instead of continuing
 * the cancelled partial text.
 *
 * The device test (see council/round6/C-045_DEVICE_PROOFS_THINKING_OCR.md
 * §5) records these events by observation — on-screen text, the
 * relaunch restore (an interrupted row shows "(انقطع التوليد — أعد
 * المحاولة)", never a completed answer) — and feeds them here. The
 * verifier decides PASS / FAIL with one named reason per violation,
 * so a failed proof says exactly what went wrong instead of
 * collapsing into a single boolean.
 *
 * Event vocabulary (one entry per observation, in time order):
 * - GENERATION_STARTED: a generation began for [runId].
 * - CHUNK_ARRIVED: a visible chunk arrived for [runId] (a Token
 *   update that changed the streaming cell). Any CHUNK_ARRIVED
 *   for the cancelled run AFTER the cancel is a failure — the
 *   stream did not stop.
 * - CANCEL_REQUESTED: the user left the conversation (new chat,
 *   navigation, or opening another conversation) while [runId]
 *   was streaming. The FIRST one is the cancel point.
 * - PERSISTED_AS_FINAL: the cancelled run's partial text was
 *   written to Room as a completed answer (completeAssistantMessage
 *   / saveAssistantCompleted). A cancelled run must NEVER be
 *   persisted as final — its row stays streaming and the relaunch
 *   restore marks it interrupted.
 * - NEXT_MESSAGE_STARTED: the user sent a new message after the
 *   cancel. [detail] is "clean" when the new cell is a fresh
 *   message (new id, empty text) and "reused-cancelled-cell" when
 *   the new message continues the cancelled run's cell or id.
 * - REPLY_IN_LEFT_CONVERSATION: a reply (or a chunk of one)
 *   appeared in the conversation the user left — observed after
 *   navigating back to it or after relaunch-restore.
 */
enum class CancelEventKind {
    GENERATION_STARTED,
    CHUNK_ARRIVED,
    CANCEL_REQUESTED,
    PERSISTED_AS_FINAL,
    NEXT_MESSAGE_STARTED,
    REPLY_IN_LEFT_CONVERSATION
}

/** One observed event in the cancel proof, in time order. */
data class CancelEvent(
    val kind: CancelEventKind,
    /** The generation this event belongs to ("cancelled" run or the next one). */
    val runId: String,
    /** Wall-clock ms of the observation (only ordering matters). */
    val atMs: Long,
    /** Extra detail — "clean" / "reused-cancelled-cell" for NEXT_MESSAGE_STARTED. */
    val detail: String = ""
)

/** The verdict of one cancel proof: pass, or the named failures. */
data class CancelVerdict(
    val passed: Boolean,
    val failures: List<String>
) {
    fun toLine(): String =
        if (passed) "[cancel-proof] PASS"
        else "[cancel-proof] FAIL: ${failures.joinToString("; ")}"
}

/**
 * Verifies one cancel proof for [cancelledRunId] against the
 * recorded [events] (time order). Fails when:
 * - no generation was ever recorded for the run (no evidence);
 * - no cancel was ever recorded (the test never cancelled);
 * - any chunk arrived for the run after the first cancel;
 * - the run's partial text was persisted as a final answer;
 * - a reply appeared in the conversation the user left;
 * - no next message was started after the cancel (the
 *   clean-start check was not exercised), or the next message
 *   reused the cancelled run's cell.
 * A PASS means the stream stopped, nothing partial was persisted
 * as final, nothing leaked into the left conversation, and the
 * next message started clean.
 */
fun verifyCancel(events: List<CancelEvent>, cancelledRunId: String): CancelVerdict {
    val failures = mutableListOf<String>()
    val runEvents = events.filter { it.runId == cancelledRunId }
    if (runEvents.none { it.kind == CancelEventKind.GENERATION_STARTED }) {
        failures += "no GENERATION_STARTED recorded for run $cancelledRunId (no evidence)"
    }
    val cancelAt = runEvents
        .filter { it.kind == CancelEventKind.CANCEL_REQUESTED }
        .minOfOrNull { it.atMs }
    if (cancelAt == null) {
        failures += "no CANCEL_REQUESTED recorded for run $cancelledRunId (test never cancelled)"
    } else {
        val lateChunks = runEvents.count {
            it.kind == CancelEventKind.CHUNK_ARRIVED && it.atMs > cancelAt
        }
        if (lateChunks > 0) {
            failures += "$lateChunks chunk(s) arrived after the cancel — the stream did not stop"
        }
    }
    if (runEvents.any { it.kind == CancelEventKind.PERSISTED_AS_FINAL }) {
        failures += "partial answer persisted as a final row for run $cancelledRunId"
    }
    if (runEvents.any { it.kind == CancelEventKind.REPLY_IN_LEFT_CONVERSATION }) {
        failures += "a reply appeared in the conversation the user left (run $cancelledRunId)"
    }
    val nextMessages = events.filter { it.kind == CancelEventKind.NEXT_MESSAGE_STARTED }
    when {
        nextMessages.isEmpty() ->
            failures += "no next message started after the cancel — clean-start check not exercised"
        nextMessages.any { it.runId == cancelledRunId } ->
            failures += "next message reused the cancelled run's id ($cancelledRunId)"
        nextMessages.any { it.detail == "reused-cancelled-cell" } ->
            failures += "next message continued the cancelled run's cell instead of starting clean"
    }
    return CancelVerdict(passed = failures.isEmpty(), failures = failures)
}
