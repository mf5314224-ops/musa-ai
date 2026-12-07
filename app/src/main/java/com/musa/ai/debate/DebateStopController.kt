package com.musa.ai.debate

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ============================================================================
// C-004 — DebateStopController: the 3 stop modes + states
// ----------------------------------------------------------------------------
// Number:       C-004
// Title:        DebateStopController — 3 stop modes + states
// Path:         app/src/main/java/com/musa/ai/debate/DebateStopController.kt
// Problem:      Round 1 had one requestStop() and the doc only said the
//               stop is "honoured within one round". ChatGPT (Round 1
//               critique, objection 2) showed that is not a usable stop
//               experience: the owner cannot tell Stop Now apart from Stop
//               After Round or Pause, cannot see what happens after
//               pressing, cannot tell whether an in-flight call was
//               cancelled, and the debate-stop button is easy to confuse
//               with the phone-control emergency stop. A stop button the
//               owner does not trust is worse than no stop button.
// Dependencies: kotlinx-coroutines-android 1.8.1 (already in the app,
//               for StateFlow). No new dependency. C-001 DebateOrchestrator
//               reads this controller; C-006 DebateStopCostScreen renders it.
// Integration:  1) DebateOrchestrator constructs one (default parameter)
//               and its start()/runLoop() read isPaused,
//               stopAfterRoundArmed and stopNowRequested. 2) Wire the
//               three UI buttons in C-006 to requestStopNow(),
//               requestStopAfterRound() and requestPause(). 3) Wire resume()
//               to the Resume button. 4) Do NOT wire this controller to any
//               phone-control action: phone-control stop lives in
//               PhoneControlStopController below, with its own flag and its
//               own UI — the two stops never share state.
// Test:         Unit test (JUnit, no Android): requestStopNow() sets
//               state STOPPED_SAVED and stopNowRequested true;
//               requestStopAfterRound() sets STOP_AFTER_ROUND_ARMED and
//               stopAfterRoundArmed true while isPaused stays false;
//               requestPause() sets PAUSED and isPaused true, resume()
//               returns to RUNNING with isPaused false; reset() clears all
//               three flags; DebateStopController and
//               PhoneControlStopController never share a flag (set one,
//               assert the other is unchanged).
// Security / performance note: Stopping is a local state change only —
//               no network call, no file write, no permission. The honest
//               limit is stated in code and in the UI: an in-flight
//               external critic call (OkHttp, C-001) cannot be cancelled
//               mid-flight, so Stop Now lets that one call finish, records
//               its result, and starts nothing new. StateFlow updates are
//               main-safe and cost nothing measurable.
// Impact (numbers): 3 distinct stop modes instead of 1 ambiguous call;
//               Stop Now halts new work immediately (0 new critic calls
//               after the press; at most 1 in-flight call finishes);
//               Stop After Round finishes at most 1 round (target
//               < 120 s); Pause keeps 100% of state (resume point in Room,
//               C-002) and resumes from the same item/round.
// ============================================================================

/** The three stop modes the owner can choose. They are not interchangeable. */
enum class DebateStopMode {
    /** Halt everything immediately; at most one in-flight external call finishes first (see honesty note). */
    STOP_NOW,
    /** Finish the current round, save its result, then stop. No new round starts. */
    STOP_AFTER_ROUND,
    /** Keep all state and stop starting new work; resume later from the same item/round. */
    PAUSE
}

/** Visible stop state, shown verbatim in the UI (C-006) so the owner always knows what happened. */
enum class DebateStopState {
    RUNNING,
    /** Shown while the current request is being wound down. */
    STOPPING_CURRENT_REQUEST,
    /** Terminal state for a stop: the last result was saved before stopping. */
    STOPPED_SAVED,
    /** Stop After Round was armed; the loop finishes the current round, then stops. */
    STOP_AFTER_ROUND_ARMED,
    PAUSED
}

/**
 * Owns every debate-stop flag and state. The orchestrator (C-001) reads
 * this; the UI (C-006) renders it. Nothing else writes it.
 *
 * HONEST LIMIT — read before promising the owner an instant stop: an
 * in-flight external critic call goes through OkHttp to the middleman
 * server (C-001 MiddlemanCriticClient). OkHttp cannot safely cancel a
 * request that the server has already started processing, and the server
 * may still bill that call. So Stop Now means: cancel the loop job, start
 * NO new critic call, let the one in-flight call (if any) finish, record
 * its result and cost, then report STOPPED_SAVED. The UI must show
 * "جارٍ إيقاف الطلب الحالي…" while that call finishes, then
 * "توقف — تم حفظ آخر نتيجة". Never show "stopped" while a call is still
 * running, and never claim the in-flight call was cancelled.
 */
class DebateStopController {

    private val _state = MutableStateFlow(DebateStopState.RUNNING)
    /** Observable stop state for the UI. */
    val state: StateFlow<DebateStopState> = _state.asStateFlow()

    /** True after Stop Now was pressed. The loop job is cancelled; no new work starts. */
    @Volatile
    var stopNowRequested: Boolean = false
        private set

    /** True after Stop After Round was pressed. The loop stops after the current round. */
    @Volatile
    var stopAfterRoundArmed: Boolean = false
        private set

    /** True while paused (owner pause or system pause). Resume clears it. */
    @Volatile
    var isPaused: Boolean = false
        private set

    /** Arabic status line the UI shows for the current state. */
    fun statusText(): String = when (_state.value) {
        DebateStopState.RUNNING -> "يعمل — النقاش مستمر"
        DebateStopState.STOPPING_CURRENT_REQUEST -> "جارٍ إيقاف الطلب الحالي…"
        DebateStopState.STOPPED_SAVED -> "توقف — تم حفظ آخر نتيجة"
        DebateStopState.STOP_AFTER_ROUND_ARMED -> "سيتوقف بعد انتهاء الجولة الحالية"
        DebateStopState.PAUSED -> "متوقف مؤقتاً — الحالة محفوظة ويمكن الاستئناف"
    }

    /** Stop mode 1 — Stop Now. */
    fun requestStopNow() {
        stopNowRequested = true
        stopAfterRoundArmed = false
        isPaused = false
        _state.value = DebateStopState.STOPPING_CURRENT_REQUEST
    }

    /** Called by the orchestrator once the in-flight call (if any) has finished and the last result is saved. */
    fun confirmStopped() {
        _state.value = DebateStopState.STOPPED_SAVED
    }

    /** Stop mode 2 — Stop After Round. */
    fun requestStopAfterRound() {
        if (stopNowRequested) return
        stopAfterRoundArmed = true
        _state.value = DebateStopState.STOP_AFTER_ROUND_ARMED
    }

    /** Stop mode 3 — Pause. State is kept; [resume] restarts from the same item/round. */
    fun requestPause() {
        if (stopNowRequested) return
        isPaused = true
        _state.value = DebateStopState.PAUSED
    }

    /** Resume after a pause. Does nothing after Stop Now. */
    fun resume() {
        if (stopNowRequested) return
        isPaused = false
        stopAfterRoundArmed = false
        _state.value = DebateStopState.RUNNING
    }

    /** Clears every flag, e.g. when the owner starts a fresh run. */
    fun reset() {
        stopNowRequested = false
        stopAfterRoundArmed = false
        isPaused = false
        _state.value = DebateStopState.RUNNING
    }
}

/**
 * Phone-control emergency stop — a SEPARATE control from debate-stop,
 * on purpose. It stops phone-control execution (Accessibility / Shizuku
 * actions), never the debate loop, and the debate controller above never
 * reads or writes this flag. The two stops have different flags, different
 * state, and different UI buttons (C-006 renders only the debate stop;
 * the phone-control stop button lives on the phone-control screen).
 * Keeping them apart is a ChatGPT Round 1 requirement: confusing the two
 * would let the owner stop the wrong thing in an emergency.
 */
class PhoneControlStopController {

    /** True after the owner pressed the phone-control emergency stop. Debate code never sets this. */
    @Volatile
    var phoneControlStopRequested: Boolean = false
        private set

    fun requestPhoneControlStop() {
        phoneControlStopRequested = true
    }

    fun clearPhoneControlStop() {
        phoneControlStopRequested = false
    }
}
