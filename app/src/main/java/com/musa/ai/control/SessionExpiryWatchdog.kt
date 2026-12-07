/*
 * C-044 — SessionExpiryWatchdog: independent session-expiry watchdog
 * ============================================================================
 * Item:        C-044 (Round 6 — FIX + UPLOAD + FIRST GREEN CI)
 * Title:       Independent session-expiry watchdog + delete the legacy path
 * Path:        app/src/main/java/com/musa/ai/control/SessionExpiryWatchdog.kt
 * Problem:     The 60-second capture-session cap was checked LAZILY.
 *              ExecutionEngine.expireSessionIfNeeded() runs only at step
 *              boundaries and after long waits inside a step. A step that
 *              takes 90 seconds keeps the session open for the whole step
 *              and only closes it after the step returns — the session is
 *              NOT closed DURING the step at 60 seconds, which is what the
 *              cap promises. There was no independent watchdog at all (no
 *              sessionWatchdog / expiryWatchdog anywhere in the code).
 * Fix:         This file is the watchdog. It is owned by one plan run,
 *              launched on the engine scope (NOT on the run coroutine, so
 *              a stuck step cannot block it), waits exactly the session's
 *              remaining time, and then closes the session with TIMEOUT —
 *              even while a step is still running. The close goes through
 *              CaptureSession.close(), the SAME idempotent entry point the
 *              engine's finally block uses, so a watchdog close and a
 *              finally close can never double-close the projection: the
 *              first close wins, the second is a no-op, and the
 *              projection is stopped exactly once (CaptureSession.close
 *              guards on its synchronized state flag). The watchdog
 *              itself fires at most once (AtomicBoolean) and only reports
 *              a force-close when ITS close was the first one — if the
 *              engine's finally (or a boundary check) already closed the
 *              session, the watchdog reports nothing.
 *              The watchdog is cancellable: a normal plan end cancels it
 *              in the run() finally block before the cap, so it never
 *              closes a session early. Its onExpired callback only sets
 *              flags and audits — it never touches the run's log list,
 *              which is owned by the run coroutine.
 * Dependencies: NONE added. kotlinx-coroutines 1.8.1 (already in the
 *              project) + C-036/C-041 (CaptureSession.close idempotency,
 *              checkExpiry, remainingMs). Pure Kotlin, no Android API:
 *              unit-testable on the JVM with a short test cap.
 * Integration steps:
 *   1. The engine creates the watchdog when the session opens and
 *      starts it (see ExecutionEngine.run()): the watchdog runs on
 *      the engine scope, independent of the run coroutine.
 *   2. The engine cancels it in the run() finally block, before
 *      closing the session, and clears the service delegate.
 *   3. The watchdog's onExpired callback marks capture stopped with
 *      reason "timeout", sets RunResult.sessionForceClosedAtCap, and
 *      audits the forced close with its reason.
 * Test:       SessionExpiryWatchdogTest (a) closes the session at the
 *              cap during a stuck step, (b) double close is harmless
 *              and a watchdog firing into an already-closed session
 *              reports nothing, (c) normal completion cancels the
 *              watchdog without closing early, (d) no fire before the
 *              cap. All use a 200-500 ms test cap — never a 60 s wait.
 * Security / performance notes:
 *   - The watchdog never aborts a step itself: it only closes the
 *     session. A step stuck in a blocking call keeps running until
 *     its own timeout / the plan's 30 s no-progress watchdog; its
 *     next session.captureFrame() returns null (dead session) and
 *     the step then fails cleanly under rule 5e instead of acting
 *     on a frame from a dead session.
 *   - One coroutine, one delay, zero polling: no battery/CPU cost
 *     while the plan runs. No new thread is created (the engine
 *     scope's Dispatchers.Default pool is reused).
 *   - The onExpired callback is invoked at most once and is wrapped
 *     in try/catch: a throwing callback can never break the close.
 * Impact in numbers:
 *   - Cap enforcement latency: 60 s + coroutine scheduling (single
 *     milliseconds), instead of "whenever the current step returns"
 *     (unbounded — a 90 s step held the session 30 s past the cap).
 *   - Close count per session: exactly 1 projection stop, even when
 *     the watchdog and the finally block race (idempotent close).
 *   - Watchdog cost: 1 coroutine + 1 delay per plan run; 0 when no
 *     session is opened (dry runs, tree-only plans).
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was
 *     run; the code uses only framework + project APIs and should
 *     compile cleanly on compileSdk 34.
 *   - The 60 s cap firing mid-step on the Honor 600 Pro (MagicOS 11)
 *     is not proven on-device; the on-device proof gate is the
 *     C-044 section of the Round 6 device protocol (long step +
 *     watchdog fire observed in the audit log).
 */

package com.musa.ai.control

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Independent watchdog for one held [CaptureSession]'s 60-second cap.
 *
 * The engine's lazy checks (expireSessionIfNeeded) only run at step
 * boundaries and after long waits inside a step, so a step that runs
 * long holds the session past the cap. This watchdog does not wait for
 * any step: it is launched on [scope] — independent of the coroutine
 * running the plan — waits exactly the session's remaining time, and
 * then closes the session with [CaptureSessionCloseReason.TIMEOUT],
 * even while a step is still stuck.
 *
 * Close safety (the hard guarantee):
 * - The watchdog closes ONLY through [CaptureSession.close], the same
 *   idempotent entry point the engine's finally block uses. That
 *   close guards on the session's synchronized state flag: the first
 *   close stops the projection, every later close returns false and
 *   does nothing. A watchdog close racing a finally close therefore
 *   stops the projection exactly once, whatever the order.
 * - The watchdog itself fires at most once ([fired] is set only after
 *   [close] returns true, and [close] returns true exactly once), and it
 *   reports a force-close through [onExpired] ONLY when its own close
 *   was the first one ([close] returned true). If the engine already
 *   closed the session (normal end, emergency stop, boundary check),
 *   the watchdog's close is a no-op and [onExpired] is never called —
 *   a boundary close is never misreported as a watchdog force-close.
 * - [cancel] stops the watchdog before it can fire: a normal plan end
 *   cancels it in the run() finally block, so it never closes a
 *   session early. Cancelling after the fire is a harmless no-op.
 * - [onExpired] runs on [scope] and is wrapped in try/catch: a
 *   throwing callback can never break the close itself.
 *
 * One watchdog per plan run, created when the session opens and
 * cancelled when the run ends. Starting twice while running is a
 * no-op; starting after [cancel] is a no-op.
 */
class SessionExpiryWatchdog(
    private val session: CaptureSession,
    private val scope: CoroutineScope,
    private val onExpired: (CaptureSession) -> Unit = {}
) {

    /** True once this watchdog has reported a force-close. At most one fire. */
    private val fired = AtomicBoolean(false)

    /** True once [cancel] ran: the watchdog must never fire afterwards. */
    private val cancelled = AtomicBoolean(false)

    /** The waiting coroutine, while it is running. */
    @Volatile
    private var job: Job? = null

    /** True once this watchdog reported a force-close (never more than once). */
    val hasFired: Boolean get() = fired.get()

    /** True while the watchdog is waiting for the cap. */
    val isRunning: Boolean get() = job?.isActive == true

    /**
     * Starts waiting for the cap. Waits exactly the session's
     * remaining time ([CaptureSession.remainingMs] — 0 when the
     * session is already at the cap, so the fire is immediate) and
     * then closes the session. A second start while running, a start
     * after [cancel], and a start after the fire are all no-ops.
     */
    fun start() {
        if (cancelled.get()) return
        if (fired.get()) return
        if (job?.isActive == true) return
        val waitMs = session.remainingMs().coerceAtLeast(0L)
        job = scope.launch {
            delay(waitMs)
            fire()
        }
    }

    /**
     * Cancels the watchdog: a normal plan end calls this in the run()
     * finally block, before closing the session, so the watchdog can
     * never fire into a session that ended normally. Cancelling after
     * the fire, or twice, is a harmless no-op.
     */
    fun cancel() {
        cancelled.set(true)
        job?.cancel()
        job = null
    }

    /**
     * The single fire point. Closes the session with TIMEOUT through
     * the idempotent [CaptureSession.close] — the same entry point the
     * engine's finally block and the lazy boundary checks use — and
     * reports the force-close only when this close was the first one.
     * An early wake (the clock moved backwards, so the session is not
     * expired yet) closes nothing and reports nothing; the engine's
     * lazy checks still cover the cap in that case.
     */
    private fun fire() {
        if (cancelled.get()) return
        if (fired.get()) return
        if (!session.isExpired()) return
        val closedByWatchdog = session.close(CaptureSessionCloseReason.TIMEOUT)
        if (!closedByWatchdog) return
        // Gemini line review (2026-12-06): fired is set ONLY after a
        // successful close. Setting it first reported hasFired == true
        // even when the session was already closed by finally (or the
        // watchdog woke early) and this fire closed nothing — which
        // contradicts the contract and fails the double-close test.
        // close() returns true exactly once, so this still fires once.
        fired.set(true)
        try {
            onExpired(session)
        } catch (e: Exception) {
            // The close callback must never break the close itself.
        }
    }
}
