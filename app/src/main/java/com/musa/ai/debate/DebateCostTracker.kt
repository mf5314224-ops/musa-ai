package com.musa.ai.debate

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ============================================================================
// C-005 — DebateCostTracker: confirmed/unknown cost split + ceiling + alert
// ----------------------------------------------------------------------------
// Number:       C-005
// Title:        DebateCostTracker — confirmed/unknown cost split, ceiling
//               picker logic, per-round + cumulative cost, default-stop on
//               unknown, in-app alert state
// Path:         app/src/main/java/com/musa/ai/debate/DebateCostTracker.kt
// Problem:      Round 1 counted only known costs and treated a missing
//               cost as a silent side-counter. ChatGPT (Round 1 critique,
//               objection 3) showed the owner could then read "ceiling
//               $1" as a guarantee while part of the spend was uncounted:
//               cost comes only from usage.costUsd in the middleman
//               response, and when the server omits it the true cost is
//               unknown — never zero, never estimated. The tracker must
//               split confirmed from unknown, stop new cloud calls by
//               default when a cost is unknown, show per-round and
//               cumulative cost, let the owner pick a ceiling BEFORE
//               starting with the explicit caveat that it cannot be
//               guaranteed without provider cost data, and expose a clear
//               in-app alert state — a low-importance foreground
//               notification alone is not enough.
// Dependencies: kotlinx-coroutines-android 1.8.1 (already in the app,
//               for StateFlow). C-003 CostGuard is the underlying
//               ceiling counter for known costs; this tracker owns the
//               confirmed/unknown split and the alert policy on top of it.
//               No new dependency.
// Integration:  1) DebateOrchestrator constructs one (default parameter)
//               from DebateConfig.costCeilingUsd / stopOnUnknownCost and
//               calls recordRoundCost() after every round and
//               shouldAllowCloudCall() before every critic call.
//               2) The ceiling picker in C-006 calls pickCeiling() before
//               the loop starts and shows CEILING_CAVEAT verbatim.
//               3) The UI (C-006) collects alertState and renders the
//               alert prominently; it never relies on the foreground
//               notification to tell the owner about cost.
// Test:         Unit test (JUnit, no Android): recordRoundCost(0.002,
//               null) adds 0.002 to the confirmed total, counts 1 unknown
//               call, and sets shouldAllowCloudCall() false by default;
//               acknowledgeUnknownCost(true) re-allows exactly one call;
//               pickCeiling(1.0) is accepted and pickCeiling(-1.0) is
//               rejected; per-round cost is stored per round number and
//               cumulative equals the sum of per-round confirmed costs;
//               exceeding the ceiling sets alertState to
//               CEILING_EXCEEDED; recordRoundCost(null, null) counts 2
//               unknown calls and adds 0.0 confirmed.
// Security / performance note: Costs are never invented, estimated from
//               token counts, or read from any other source — only
//               usage.costUsd from the middleman response. Unknown is a
//               first-class value, not a zero. All state is in-memory
//               doubles/ints plus one StateFlow; recording a round is
//               O(1) plus one map put. No network, no file, no permission.
// Impact (numbers): confirmed and unknown are never mixed — 0 invented
//               dollars; default-stop blocks 100% of new cloud calls after
//               the first unknown-cost call until the owner decides;
//               per-round + cumulative cost are available within the same
//               round the cost arrives; the alert state updates
//               synchronously with the recording call (no polling delay).
// Gemini Round 1 fix (2026-12-06, flaw 5): restoreState() loads the
//               durable totals from Room on start (see C-001
//               restoreFromResumePoint) so a restart can never zero the
//               confirmed total or the unknown-call count. The per-round
//               breakdown map is NOT restored — only the cumulative
//               totals are durable; per-round costs before the restart
//               stay in the Room log rows, not in this map.
// ============================================================================

/** In-app cost alert state. The UI (C-006) renders this prominently; the foreground notification is not the alert. */
enum class CostAlertState {
    NONE,
    /** Cumulative confirmed cost passed the owner's alarm threshold (80% of the ceiling when a ceiling is set). */
    ALARM,
    /** A call arrived with no server-reported cost. New cloud calls are blocked by default until the owner decides. */
    UNKNOWN_COST_STOP,
    /** Cumulative confirmed cost passed the ceiling the owner picked. */
    CEILING_EXCEEDED
}

/** Result of the owner picking a cost ceiling before starting. */
data class CeilingPickResult(
    val accepted: Boolean,
    val ceilingUsd: Double?,
    /** Shown verbatim next to the picker whenever a ceiling is picked. */
    val caveat: String,
    val message: String
)

/**
 * Tracks debate cost with the confirmed/unknown split ChatGPT required.
 * Confirmed = sum of server-reported usage.costUsd values. Unknown = the
 * count of critic calls whose response omitted usage.costUsd. Unknown
 * costs are NEVER added to the confirmed total and NEVER estimated.
 */
class DebateCostTracker(
    ceilingUsd: Double? = null,
    /** Default-stop on unknown cost: true = block new cloud calls when a call's cost is unknown (ChatGPT's default). */
    val stopOnUnknownCost: Boolean = true
) {
    companion object {
        /**
         * Caveat shown to the owner at ceiling-pick time, verbatim. A
         * ceiling is a budget the tracker enforces over CONFIRMED costs
         * only; it cannot be guaranteed when the provider omits cost data.
         */
        const val CEILING_CAVEAT: String =
            "هذا السقف ينطبق على التكلفة المؤكدة فقط. إذا لم يرسل المزوّد بيانات التكلفة، " +
                "تُسجَّل التكلفة كمجهولة ولا تدخل في السقف، لذلك لا يمكن ضمان السقف بالكامل."
    }

    private val _alertState = MutableStateFlow(CostAlertState.NONE)
    /** Observable alert state for prominent in-app display (C-006). */
    val alertState: StateFlow<CostAlertState> = _alertState.asStateFlow()

    private var ceiling: Double? = ceilingUsd
    private var confirmedTotal: Double = 0.0
    private var unknownCalls: Int = 0
    private val perRoundConfirmed: MutableMap<Int, Double> = mutableMapOf()
    private var roundCounter: Int = 0

    /**
     * One-shot owner approval after an unknown-cost stop: when the owner
     * explicitly allows continuing, exactly one next cloud call is
     * permitted; after it, the block applies again unless the owner
     * approves again. Never a permanent unblock.
     */
    private var ownerApprovedOneCall: Boolean = false

    /** The ceiling the owner picked, or null when no ceiling was set. */
    fun ceilingUsd(): Double? = ceiling

    /**
     * Owner picks a ceiling BEFORE starting. A null ceiling means alarm
     * only (no ceiling). A negative ceiling or NaN is rejected. The
     * returned caveat must be shown to the owner with the picker.
     */
    fun pickCeiling(ceilingUsd: Double?): CeilingPickResult {
        if (ceilingUsd != null && (ceilingUsd.isNaN() || ceilingUsd < 0.0)) {
            return CeilingPickResult(
                accepted = false,
                ceilingUsd = ceiling,
                caveat = CEILING_CAVEAT,
                message = "Ceiling rejected: it must be zero or more, or empty for no ceiling."
            )
        }
        ceiling = ceilingUsd
        refreshAlert()
        return CeilingPickResult(
            accepted = true,
            ceilingUsd = ceiling,
            caveat = CEILING_CAVEAT,
            message = if (ceiling == null) {
                "No ceiling set. Costs are still tracked and unknown costs still block new calls by default."
            } else {
                "Ceiling set to $${ceilingUsd}. " + CEILING_CAVEAT
            }
        )
    }

    /**
     * Records one round's two critic costs. A null cost means the server
     * omitted usage.costUsd: it counts as one unknown call and adds 0.0
     * to the confirmed total. Returns the alert state after recording.
     */
    fun recordRoundCost(geminiCostUsd: Double?, chatGptCostUsd: Double?): CostAlertState {
        roundCounter++
        var roundConfirmed = 0.0
        if (geminiCostUsd != null) {
            roundConfirmed += geminiCostUsd
        } else {
            unknownCalls++
        }
        if (chatGptCostUsd != null) {
            roundConfirmed += chatGptCostUsd
        } else {
            unknownCalls++
        }
        confirmedTotal += roundConfirmed
        perRoundConfirmed[roundCounter] = roundConfirmed
        refreshAlert()
        return _alertState.value
    }

    /** Records a single confirmed cost without a round number (used by tests and by callers without a round context). */
    fun recordConfirmed(costUsd: Double): CostAlertState {
        confirmedTotal += costUsd
        refreshAlert()
        return _alertState.value
    }

    /** Records a single unknown-cost call. */
    fun recordUnknown(): CostAlertState {
        unknownCalls++
        refreshAlert()
        return _alertState.value
    }

    /** Confirmed total across all rounds (server-reported costs only). */
    fun confirmedTotalUsd(): Double = confirmedTotal

    /** Number of critic calls whose cost was unknown (server omitted usage.costUsd). */
    fun unknownCostCallCount(): Int = unknownCalls

    /** Confirmed cost of one round (1-based), or null when that round was never recorded. */
    fun perRoundCostUsd(round: Int): Double? = perRoundConfirmed[round]

    /** Cumulative confirmed cost: the sum of every per-round confirmed cost. */
    fun cumulativeCostUsd(): Double = perRoundConfirmed.values.sum()

    /** True when the confirmed total passed the owner's ceiling. */
    fun isCeilingExceeded(): Boolean = ceiling != null && confirmedTotal > ceiling!!

    /**
     * Whether a new cloud (critic) call may start. False by default after
     * any unknown-cost call (when stopOnUnknownCost is true), false when
     * the ceiling is exceeded, and false until the owner picks a ceiling
     * only if a ceiling is required by the caller — this tracker does not
     * require one. The ask-the-owner path is [acknowledgeUnknownCost]:
     * the owner decides, and a "yes" permits exactly one call.
     */
    fun shouldAllowCloudCall(): Boolean {
        if (isCeilingExceeded()) return false
        if (stopOnUnknownCost && unknownCalls > 0 && !ownerApprovedOneCall) return false
        return true
    }

    /**
     * Owner's answer to the unknown-cost question. approve = allow exactly
     * one next cloud call, then the block applies again. deny = keep
     * blocking new cloud calls. Either way the unknown count is kept —
     * approving a call never rewrites history.
     */
    fun acknowledgeUnknownCost(ownerAllowsContinue: Boolean) {
        ownerApprovedOneCall = ownerAllowsContinue
        refreshAlert()
    }

    /** Consumes the one-shot approval after the permitted call starts. Callers that bypass this keep the approval for the next call instead. */
    fun consumeOneCallApproval() {
        ownerApprovedOneCall = false
        refreshAlert()
    }

    /** Clears the alert display (e.g. when the owner starts a fresh run). Totals are kept — use [resetTotals] to clear those. */
    fun resetAlert() {
        ownerApprovedOneCall = false
        refreshAlert()
    }

    /**
     * Restores the durable cost totals after a restart (Gemini Round 1
     * flaw 5). [confirmedTotalUsd] is the sum of every known cost in
     * the Room debate log and [unknownCostCalls] the count of
     * round-complete rows with a null cost (DebateStore, C-002). The
     * ceiling is NOT changed here. [completedRounds] seeds the
     * per-round key counter so new per-round entries cannot collide
     * with pre-restart round numbers; the per-round breakdown itself
     * is not restored (only the cumulative totals are durable — the
     * pre-restart per-round figures stay in the Room log rows).
     */
    fun restoreState(confirmedTotalUsd: Double, unknownCostCalls: Int, completedRounds: Int) {
        confirmedTotal = confirmedTotalUsd
        unknownCalls = unknownCostCalls
        roundCounter = completedRounds
        ownerApprovedOneCall = false
        refreshAlert()
    }

    /** Clears all totals and per-round costs. Only the owner (via reset) should call this. */
    fun resetTotals() {
        confirmedTotal = 0.0
        unknownCalls = 0
        perRoundConfirmed.clear()
        roundCounter = 0
        ownerApprovedOneCall = false
        refreshAlert()
    }

    private fun refreshAlert() {
        _alertState.value = when {
            isCeilingExceeded() -> CostAlertState.CEILING_EXCEEDED
            stopOnUnknownCost && unknownCalls > 0 && !ownerApprovedOneCall -> CostAlertState.UNKNOWN_COST_STOP
            ceiling != null && confirmedTotal > ceiling!! * 0.8 -> CostAlertState.ALARM
            else -> CostAlertState.NONE
        }
    }
}
