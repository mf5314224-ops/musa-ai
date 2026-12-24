package com.musa.ai.shadow

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed class ShadowTrialState {
    data object Idle : ShadowTrialState()
    data object Suggesting : ShadowTrialState()

    /** The ONLY state from which execution can start, via approve(). */
    data class AwaitingApproval(val suggestion: ShadowStepSuggestion) : ShadowTrialState()

    /** Shown to Mahmoud with the reason; has no approve path at all. */
    data class BlockedShown(
        val reasonAr: String,
        val suggestion: ShadowStepSuggestion? = null
    ) : ShadowTrialState()

    data class Executing(val suggestion: ShadowStepSuggestion) : ShadowTrialState()
    data class StepFinished(val record: ShadowStepRecord) : ShadowTrialState()
    data class Finished(val reasonAr: String) : ShadowTrialState()
    data class Failed(val reasonAr: String) : ShadowTrialState()
}

/**
 * Shadow-trial state machine. Guarantees, all unit-tested:
 *
 *  - ONE step at a time: while a suggestion awaits approval (or is
 *    executing), asking for the next step does nothing.
 *  - Approval required: the executor is reachable only from
 *    [ShadowTrialState.AwaitingApproval] through [approve], and
 *    approving consumes that suggestion — a second approve tap, or an
 *    approve with nothing pending, executes nothing.
 *  - Blocked suggestions are display-only; there is no code path from
 *    [ShadowTrialState.BlockedShown] to the executor.
 *  - Reject and stop never execute. Stop works from every state and
 *    also blocks an approval that races with it.
 *  - Hard cap of [ShadowTrialLimits.MAX_STEPS] executed/approved steps.
 *  - After an approved step the trial pauses in StepFinished; the next
 *    suggestion is requested only when Mahmoud asks, against a fresh
 *    screen snapshot (never blind chaining, never trusting "done"
 *    from the model alone — DONE still needs his approval to finish).
 */
class ShadowTrialController(
    private val screenSource: ShadowScreenSource,
    private val modelClient: ShadowModelClient,
    private val stepExecutor: ShadowStepExecutor,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _state = MutableStateFlow<ShadowTrialState>(ShadowTrialState.Idle)
    val state: StateFlow<ShadowTrialState> = _state.asStateFlow()

    private val _history = MutableStateFlow<List<ShadowStepRecord>>(emptyList())
    val history: StateFlow<List<ShadowStepRecord>> = _history.asStateFlow()

    private val mutex = Mutex()

    private var task: String = ""
    private var sessionActive: Boolean = false
    private var stepsTaken: Int = 0
    private var suggestionsMade: Int = 0

    val modelLabelAr: String get() = modelClient.modelLabelAr
    val currentStepNumber: Int get() = stepsTaken + 1

    fun readiness(): ShadowModelReadiness = modelClient.readiness()

    /** Starts a fresh trial. Executes nothing; only arms the machine. */
    suspend fun start(task: String) = mutex.withLock {
        this.task = task.trim().take(ShadowTrialLimits.MAX_TASK_CHARS)
        sessionActive = this.task.isNotEmpty()
        stepsTaken = 0
        suggestionsMade = 0
        _history.value = emptyList()
        _state.value = if (sessionActive) {
            ShadowTrialState.Idle
        } else {
            ShadowTrialState.Failed("اكتب المهمة الأول — مثال: افتح الساعة.")
        }
    }

    /**
     * Reads the current screen (text only), asks the local model for
     * ONE step, parses it, and runs the safety gate. The result is
     * either AwaitingApproval or BlockedShown/Failed — never execution.
     */
    suspend fun requestNextStep() {
        val prepared: Triple<String, ShadowScreenSnapshot, Int>? = mutex.withLock {
            val current = _state.value
            if (!sessionActive) return
            if (current is ShadowTrialState.Suggesting ||
                current is ShadowTrialState.AwaitingApproval ||
                current is ShadowTrialState.Executing
            ) {
                return // one pending step at a time
            }
            if (stepsTaken >= ShadowTrialLimits.MAX_STEPS) {
                finishLocked("وصلنا لآخر عدد خطوات في التجربة (${ShadowTrialLimits.MAX_STEPS}).")
                return
            }
            if (suggestionsMade >= ShadowTrialLimits.MAX_SUGGESTIONS) {
                finishLocked(
                    "وصلنا لآخر عدد اقتراحات في التجربة (${ShadowTrialLimits.MAX_SUGGESTIONS}). وقفنا بأمان."
                )
                return
            }
            val readiness = modelClient.readiness()
            if (readiness is ShadowModelReadiness.NotReady) {
                _state.value = ShadowTrialState.Failed(readiness.reasonAr)
                return
            }
            val snapshot = screenSource.readSnapshot()
            if (snapshot == null) {
                _state.value = ShadowTrialState.Failed(
                    "خدمة إمكانية الوصول مش شغالة أو الشاشة مش مقروءة — فعّلها من الإعدادات الأول."
                )
                return
            }
            suggestionsMade++
            _state.value = ShadowTrialState.Suggesting
            Triple(task, snapshot, stepsTaken)
        }
        val (currentTask, snapshot, stepIndex) = prepared ?: return

        val prompt = ShadowPromptBuilder.build(
            task = currentTask,
            snapshot = snapshot,
            previousStepSummaries = _history.value
                .filter { it.decision == ShadowStepDecision.APPROVED }
                .map { it.summaryAr },
            stepIndex = stepIndex
        )

        val rawResult = try {
            modelClient.suggestRaw(prompt)
        } catch (e: CancellationException) {
            mutex.withLock {
                if (_state.value is ShadowTrialState.Suggesting) {
                    _state.value = ShadowTrialState.Idle
                }
            }
            throw e
        }

        mutex.withLock {
            // Stopped (or superseded) while the model was thinking:
            // the suggestion is discarded, never shown as approvable.
            if (!sessionActive || _state.value !is ShadowTrialState.Suggesting) return@withLock

            val raw = rawResult.getOrNull()
            if (raw == null) {
                _state.value = ShadowTrialState.Failed(
                    rawResult.exceptionOrNull()?.message
                        ?: "النموذج المحلي فشل — مفيش خطوة."
                )
                return@withLock
            }

            when (val parsed = ShadowSuggestionParser.parse(
                rawModelText = raw,
                task = currentTask,
                stepIndex = stepIndex,
                modelLabelAr = modelClient.modelLabelAr,
                nowMs = clockMs()
            )) {
                is ShadowSuggestionParser.ParseResult.Rejected -> {
                    recordLocked(
                        stepIndex = stepIndex,
                        summaryAr = "اقتراح مرفوض قبل العرض",
                        reasonAr = parsed.reasonAr,
                        decision = ShadowStepDecision.BLOCKED,
                        resultAr = parsed.reasonAr
                    )
                    _state.value = ShadowTrialState.BlockedShown(parsed.reasonAr)
                }
                is ShadowSuggestionParser.ParseResult.Parsed -> {
                    when (val verdict = ShadowSafetyGate.evaluate(
                        suggestion = parsed.suggestion,
                        snapshot = snapshot,
                        sessionActive = sessionActive,
                        stepsAlreadyTaken = stepsTaken
                    )) {
                        is ShadowVerdict.Allowed ->
                            _state.value = ShadowTrialState.AwaitingApproval(verdict.suggestion)
                        is ShadowVerdict.Blocked -> {
                            recordLocked(
                                stepIndex = stepIndex,
                                summaryAr = parsed.suggestion.summaryAr(),
                                reasonAr = parsed.suggestion.reasonAr,
                                decision = ShadowStepDecision.BLOCKED,
                                resultAr = verdict.reasonAr
                            )
                            _state.value = ShadowTrialState.BlockedShown(
                                reasonAr = verdict.reasonAr,
                                suggestion = parsed.suggestion
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Mahmoud approved the pending suggestion: execute exactly that one
     * step, then pause. Calling this in any other state is a no-op.
     */
    suspend fun approve() {
        val suggestion: ShadowStepSuggestion = mutex.withLock {
            val current = _state.value
            if (!sessionActive || current !is ShadowTrialState.AwaitingApproval) {
                return
            }
            // Consume the suggestion BEFORE executing: a double tap or a
            // racing second approve finds Executing, not AwaitingApproval.
            _state.value = ShadowTrialState.Executing(current.suggestion)
            current.suggestion
        }

        val result = try {
            stepExecutor.execute(suggestion)
        } catch (e: CancellationException) {
            mutex.withLock {
                recordLocked(
                    suggestion.stepIndex, suggestion.summaryAr(), suggestion.reasonAr,
                    ShadowStepDecision.EXECUTION_FAILED, "اتلغت أثناء التنفيذ."
                )
                if (sessionActive) _state.value = ShadowTrialState.Idle
            }
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }

        mutex.withLock {
            stepsTaken++
            val record = result.fold(
                onSuccess = { output ->
                    recordLocked(
                        suggestion.stepIndex, suggestion.summaryAr(), suggestion.reasonAr,
                        ShadowStepDecision.APPROVED, output
                    )
                },
                onFailure = { error ->
                    recordLocked(
                        suggestion.stepIndex, suggestion.summaryAr(), suggestion.reasonAr,
                        ShadowStepDecision.EXECUTION_DENIED,
                        error.message ?: "التنفيذ اترفض أو فشل."
                    )
                }
            )
            _state.value = when {
                !sessionActive -> ShadowTrialState.Finished("وقفت التجربة.")
                suggestion.actionType == ShadowActionType.DONE && result.isSuccess ->
                    ShadowTrialState.Finished("المهمة خلصت بموافقتك. راجع الخطوات تحت وقول صح ولا غلط.")
                stepsTaken >= ShadowTrialLimits.MAX_STEPS ->
                    ShadowTrialState.Finished(
                        "وصلنا لآخر عدد خطوات في التجربة (${ShadowTrialLimits.MAX_STEPS})."
                    )
                else -> ShadowTrialState.StepFinished(record)
            }
            if (_state.value is ShadowTrialState.Finished) sessionActive = false
        }
    }

    /** Mahmoud rejected the pending suggestion: record it, execute nothing. */
    suspend fun reject() = mutex.withLock {
        val current = _state.value
        if (current !is ShadowTrialState.AwaitingApproval) return@withLock
        val record = recordLocked(
            current.suggestion.stepIndex,
            current.suggestion.summaryAr(),
            current.suggestion.reasonAr,
            ShadowStepDecision.REJECTED,
            "رفضتها — ما اتنفذش حاجة."
        )
        _state.value = ShadowTrialState.StepFinished(record)
    }

    /** Immediate stop from any state. A pending suggestion is discarded. */
    suspend fun stop() = mutex.withLock {
        finishLocked("وقفت التجربة. مفيش خطوة هتتنفذ.")
    }

    private fun finishLocked(reasonAr: String) {
        sessionActive = false
        _state.value = ShadowTrialState.Finished(reasonAr)
    }

    private fun recordLocked(
        stepIndex: Int,
        summaryAr: String,
        reasonAr: String,
        decision: ShadowStepDecision,
        resultAr: String
    ): ShadowStepRecord {
        val record = ShadowStepRecord(
            stepIndex = stepIndex,
            summaryAr = summaryAr,
            reasonAr = reasonAr,
            decision = decision,
            resultAr = resultAr,
            atMs = clockMs()
        )
        _history.value = _history.value + record
        return record
    }
}
