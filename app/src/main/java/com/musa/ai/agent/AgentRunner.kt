package com.musa.ai.agent

import com.musa.ai.data.AgentLedger

/**
 * AgentRunner (PocketPal `AgentRunner` pattern): owns ONE agent run.
 *
 * Loop, per Mobile-Agent-v2/E:
 *   Planner writes the checklist → Operator emits ONE action →
 *   execute it → Reflector compares before/after → update the checklist
 *   → checkpoint in the ledger → next subgoal.
 *
 * Durability (LangGraph patterns, hand-built in Kotlin — no Kotlin-native
 * LangGraph exists): the ledger records the idempotency intent BEFORE
 * any side-effecting step and the result AFTER it, so a resumed run
 * skips completed steps instead of repeating them. Two consecutive
 * no-change reflections stop the loop and trigger ONE re-plan; a second
 * failure ends the run with a question to the user instead of looping
 * forever.
 */
class AgentRunner(
    private val planner: Planner = Planner(),
    private val operator: Operator,
    private val reflector: Reflector = Reflector(),
    private val ledger: AgentLedger,
    /** Current visible state, supplied by the host (ViewModel). */
    private val currentScreenState: () -> ScreenState,
    private val onEvent: (AgentEvent) -> Unit = {}
) {

    companion object {
        /** Hard cap on steps per run — a runaway loop is a bug, not a plan. */
        const val MAX_STEPS = 8
        /** Consecutive no-change reflections before re-planning. */
        const val MAX_CONSECUTIVE_NO_CHANGE = 2
    }

    /**
     * Run [goal] from [startRoute]. When [resumeRunId] is given, completed
     * steps of that run are skipped (checkpoint & resume).
     */
    suspend fun run(
        goal: String,
        startRoute: AppScreen = AppScreen.CHAT,
        resumeRunId: String? = null
    ): AgentRunResult {
        val startMs = System.currentTimeMillis()
        val runId = resumeRunId ?: ledger.beginRun(goal)
        var progress = planner.plan(goal, startRoute).toProgress()

        // Resume: mark already-completed steps as DONE so they are skipped.
        if (resumeRunId != null) {
            val doneKeys = ledger.completedStepKeys(resumeRunId)
            progress = progress.copy(
                subgoals = progress.subgoals.map { subgoal ->
                    val key = AgentLedger.makeIdempotencyKey(runId, subgoal.id, subgoal.action.toString())
                    if (key in doneKeys) subgoal.copy(status = SubgoalStatus.DONE) else subgoal
                }
            )
        }

        var consecutiveNoChange = 0
        var replanned = false
        var stepsDone = 0

        repeat(MAX_STEPS) {
            val subgoal = progress.nextPending ?: return finish(
                runId, goal, progress, completed = true,
                summary = "تم إنجاز المهمة بنجاح.",
                startMs = startMs
            )
            progress = progress.withStatus(subgoal.id, SubgoalStatus.IN_PROGRESS)
            onEvent(AgentEvent.StepStarted(subgoal.description))

            // Record the intent BEFORE the side effect (LangGraph rule).
            val argsJson = subgoal.action.toString()
            val intent = ledger.recordIntent(runId, stepsDone, subgoal.id, argsJson)
            if (intent.alreadyDone) {
                progress = progress.withStatus(subgoal.id, SubgoalStatus.DONE)
                stepsDone++
                onEvent(AgentEvent.StepDone(subgoal.description, "تم تخطيها — كانت منجزة من قبل."))
                return@repeat
            }

            val before = currentScreenState()
            val action = operator.nextAction(progress) ?: return finish(
                runId, goal, progress, completed = true,
                summary = "تم إنجاز المهمة بنجاح.",
                startMs = startMs
            )
            val result = operator.execute(action)
            val after = currentScreenState()

            when (val reflection = reflector.reflect(before, after, result)) {
                is Reflection.Confirmed -> {
                    consecutiveNoChange = 0
                    ledger.recordResult(intent.key, result.text)
                    progress = progress.withStatus(subgoal.id, SubgoalStatus.DONE)
                    stepsDone++
                    onEvent(AgentEvent.StepDone(subgoal.description, result.text))
                }
                is Reflection.NoChange -> {
                    consecutiveNoChange++
                    ledger.recordFailure(intent.key, reflection.detail)
                    progress = progress.withStatus(subgoal.id, SubgoalStatus.FAILED)
                    onEvent(AgentEvent.StepFailed(subgoal.description, reflection.detail))
                    if (consecutiveNoChange >= MAX_CONSECUTIVE_NO_CHANGE) {
                        if (!replanned) {
                            replanned = true
                            consecutiveNoChange = 0
                            onEvent(AgentEvent.Replanned("الشاشة لم تتغير مرتين متتاليتين — إعادة التخطيط."))
                            val newPlan = planner.replan(progress, subgoal.id, reflection.detail)
                            progress = newPlan.toProgress()
                        } else {
                            return finish(
                                runId, goal, progress, completed = false,
                                summary = "تعذّر إكمال المهمة: ${reflection.detail} — أحتاج مساعدتك.",
                                startMs = startMs
                            )
                        }
                    }
                }
                is Reflection.Failed -> {
                    ledger.recordFailure(intent.key, reflection.error)
                    progress = progress.withStatus(subgoal.id, SubgoalStatus.FAILED)
                    onEvent(AgentEvent.StepFailed(subgoal.description, reflection.error))
                    return finish(
                        runId, goal, progress, completed = false,
                        summary = "توقفت المهمة عند خطوة «${subgoal.description}»: ${reflection.error}",
                        startMs = startMs
                    )
                }
            }
        }

        return finish(
            runId, goal, progress, completed = progress.isComplete,
            summary = if (progress.isComplete) {
                "تم إنجاز المهمة بنجاح."
            } else {
                "وصلت للحد الأقصى من الخطوات ($MAX_STEPS) ولم تكتمل المهمة بعد."
            },
            startMs = startMs
        )
    }

    private suspend fun finish(
        runId: String,
        goal: String,
        progress: TaskProgress,
        completed: Boolean,
        summary: String,
        startMs: Long
    ): AgentRunResult {
        val result = AgentRunResult(
            runId = runId,
            goal = goal,
            completed = completed,
            stepsDone = progress.doneCount,
            stepsTotal = progress.totalCount,
            summary = summary,
            durationMs = System.currentTimeMillis() - startMs
        )
        ledger.updateRunStatus(runId, if (completed) "DONE" else "FAILED")
        onEvent(AgentEvent.RunFinished(result))
        return result
    }
}
