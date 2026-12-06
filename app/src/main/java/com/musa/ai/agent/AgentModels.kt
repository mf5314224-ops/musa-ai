package com.musa.ai.agent

/**
 * Shared types for the Musa AI agent loop (Phase 2.0).
 *
 * Design follows Mobile-Agent-v2 (Wang et al., arXiv:2406.01014):
 * the loop is split into three roles — Planner, Operator, Reflector —
 * instead of one prompt doing everything. The measured gain in the paper
 * is >30% task completion over a single-agent loop, and each role keeps
 * only the context it needs, so the small on-device model stays fast.
 *
 * Everything here is pure Kotlin with no Android dependencies, so the
 * whole loop is unit-testable on the JVM.
 */

/**
 * Fix 7 — fast intent routing at the start of a turn (2026-12-06).
 * IntentRouter is the SINGLE decider (Correction B): CHAT is a knowledge
 * / conversational question with no phone action — it bypasses the
 * Planner → Operator → Reflector loop entirely and goes straight to
 * on-device/cloud chat. ACTION is an explicit phone task (navigation is
 * split out as NAVIGATION; calculations as CALCULATION) and enters the
 * loop. Planner.plan() only DECOMPOSES a task the router already
 * decided — it never re-classifies, so the two logics cannot disagree.
 */
enum class TurnIntent { CHAT, ACTION, CALCULATION, NAVIGATION }

/** One step the Operator can emit. The Operator emits exactly one action per turn. */
sealed interface AgentAction {
    /** Answer the user with the on-device model. */
    data class Reply(val prompt: String) : AgentAction

    /** Run a calculation through MusaTools (no model call needed). */
    data class Calculate(val a: Double, val op: String, val b: Double) : AgentAction

    /** Run a percentage calculation through MusaTools. */
    data class Percentage(val percent: Double, val value: Double) : AgentAction

    /** Read the current date/time through MusaTools. */
    object CurrentTime : AgentAction

    /** Navigate to another screen of this app (route from AppUtg). */
    data class Navigate(val route: AppScreen) : AgentAction

    /** The agent cannot proceed without the user — ask a question. */
    data class AskUser(val question: String) : AgentAction
}

/** Result of executing one [AgentAction]. */
data class ActionResult(
    val action: AgentAction,
    val success: Boolean,
    /** Human-readable result (Arabic) shown to the user or fed back to the plan. */
    val text: String,
    /** True when the action was expected to change the visible screen. */
    val expectsScreenChange: Boolean
)

enum class SubgoalStatus { PENDING, IN_PROGRESS, DONE, FAILED, SKIPPED }

/** One subgoal in the plan. `args` carries the structured parameters the Operator needs. */
data class Subgoal(
    val id: String,
    val description: String,
    val action: AgentAction,
    val status: SubgoalStatus = SubgoalStatus.PENDING
)

/**
 * Pure-text task progress (Mobile-Agent-v2 "task progress" + "focus content").
 * The decision step reads ONLY this condensed text, never the raw history —
 * the same idea as the phone-side memory unit (76% compression measured).
 */
data class TaskProgress(
    val goal: String,
    val subgoals: List<Subgoal>,
    /** Short note about what matters right now (e.g. "user waits for the result"). */
    val focusContent: String = ""
) {
    val doneCount: Int get() = subgoals.count { it.status == SubgoalStatus.DONE }
    val totalCount: Int get() = subgoals.size
    val isComplete: Boolean get() = subgoals.all {
        it.status == SubgoalStatus.DONE || it.status == SubgoalStatus.SKIPPED
    }
    val nextPending: Subgoal? get() = subgoals.firstOrNull {
        it.status == SubgoalStatus.PENDING || it.status == SubgoalStatus.IN_PROGRESS
    }

    fun withStatus(subgoalId: String, status: SubgoalStatus): TaskProgress =
        copy(subgoals = subgoals.map { if (it.id == subgoalId) it.copy(status = status) else it })

    /** Compact text form, for prompts and for the ledger. */
    fun toText(): String {
        val sb = StringBuilder()
        sb.append("الهدف: ").append(goal).append('\n')
        for ((index, subgoal) in subgoals.withIndex()) {
            val mark = when (subgoal.status) {
                SubgoalStatus.DONE -> "✓"
                SubgoalStatus.FAILED -> "✗"
                SubgoalStatus.IN_PROGRESS -> "…"
                SubgoalStatus.SKIPPED -> "—"
                SubgoalStatus.PENDING -> "○"
            }
            sb.append("${index + 1}. [$mark] ${subgoal.description}\n")
        }
        if (focusContent.isNotBlank()) sb.append("التركيز الآن: ").append(focusContent)
        return sb.toString().trimEnd()
    }
}

/** A full plan: the goal, its subgoals, and the UTG route (if navigation is needed). */
data class AgentPlan(
    val goal: String,
    val subgoals: List<Subgoal>,
    /** Screens to visit, in order, when the task needs navigation. Empty for chat-only tasks. */
    val utgRoute: List<AppScreen> = emptyList()
) {
    fun toProgress(): TaskProgress = TaskProgress(goal = goal, subgoals = subgoals)
}

/** Minimal observable screen state, used by the Reflector to verify an action. */
data class ScreenState(
    val route: AppScreen,
    /** Hash of the visible content that matters (route + last message + engine state). */
    val contentHash: String,
    val messageCount: Int
)

/** What the Reflector concluded after comparing before/after screen states. */
sealed interface Reflection {
    /** The action visibly worked (screen changed, or a read action returned a value). */
    data class Confirmed(val detail: String) : Reflection

    /** The screen did not change although the action should have changed it. */
    data class NoChange(val detail: String) : Reflection

    /** The action failed outright (error text) — do not retry it as-is. */
    data class Failed(val error: String) : Reflection
}

/** Final outcome of one agent run. */
data class AgentRunResult(
    val runId: String,
    val goal: String,
    val completed: Boolean,
    val stepsDone: Int,
    val stepsTotal: Int,
    /** Arabic summary shown to the user. */
    val summary: String,
    val durationMs: Long
)

/** Events the runner emits so the UI can show live progress. */
sealed interface AgentEvent {
    data class StepStarted(val description: String) : AgentEvent
    data class StepDone(val description: String, val result: String) : AgentEvent
    data class StepFailed(val description: String, val error: String) : AgentEvent
    data class Replanned(val reason: String) : AgentEvent
    data class RunFinished(val result: AgentRunResult) : AgentEvent
}
