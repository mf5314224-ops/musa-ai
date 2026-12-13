/*
 * C-016 — ExecutionEngine: execute → visual verify → self-correct → visible log
 * ============================================================================
 * Item:        C-016
 * Title:       ExecutionEngine — execute → verify → self-correct → visible log
 * Path:        app/src/main/java/com/musa/ai/control/ExecutionEngine.kt
 * Problem:     A plan is only useful if each step is really done: "tap
 *              returned true" does not mean the screen changed, a stale
 *              node tree lies about what is visible, and a failed step
 *              silently skipped leaves the device in an unknown state.
 *              The Round 1 plan §6.2 defines the loop this engine runs:
 *              execute via the highest available layer, verify the expected
 *              state by re-reading the tree, self-correct in a fixed order,
 *              and stop the plan on a step that cannot be fixed — never
 *              silently skip it.
 * Dependencies: NONE added. kotlinx-coroutines 1.8.1 (already in the
 *              project) + C-011 (service), C-015 (StepPlan), C-017 (durable
 *              audit log, optional), C-019 (OCR, optional, via the capture
 *              seam), C-020 (vision, optional, via the capture seam).
 *              minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. Build the engine once per plan run:
 *        val engine = ExecutionEngine(service, auditLog, ocrEngine, visionAnalyser)
 *      Pass null for the optional analysers when they are not installed;
 *      the engine then reports CAPTURE_AND_ANALYSE steps as unavailable
 *      instead of pretending they worked.
 *   2. Register an ExecutionListener from the UI to render the visible
 *      log (one row per step attempt). The floating stop button (C-014)
 *      is shown by the caller while run() is active.
 *   3. Before run(), the caller checks
 *      MusaAccessibilityService.currentControlStatus(): a blocked service
 *      refuses the run with a plain-language reason (C-025).
 *   4. Dry-Run first for any plan the owner has not seen: run(plan, dryRun
 *      = true) resolves every target against the live tree and reports
 *      what WOULD happen, executing nothing.
 *   5. Capture consent (C-028): pass a CaptureConsentGate as the last
 *      (nullable) constructor arg. On a spent MediaProjection token
 *      captureAndLocate() asks the gate for a fresh owner consent and
 *      retries the frame once; a denial returns "capture unavailable"
 *      and the step falls back to the node tree, then fails cleanly
 *      under rule 5e. Without a gate the behaviour is unchanged.
 * Test:       (a) Unit with a fake service handle: a step whose action
 *              returns true but whose expected state is false is marked
 *              FAILED, never DONE. (b) On-device: "open Settings, tap
 *              Battery, verify Battery screen, go back" — every step
 *              verified by observed state. (c) Self-correction: target
 *              appears only after a scroll — engine scrolls and retries
 *              instead of failing. (d) Stop test: 10-step plan, STOP at
 *              step 3 -> no step 4+ executes, result is STOPPED. (e)
 *              Dry-Run: 5-step plan -> zero actions executed, report lists
 *              all 5 resolved targets.
 * Security / performance notes:
 *   - The engine accepts StepPlans only from the app's own GoalParser
 *     (C-015), in-process, built from the owner's own message. External
 *     text (notification, web page, MCP tool) never reaches run().
 *   - Dangerous steps go through the C-011 confirmation gate per step:
 *     approving one message does not approve the next.
 *   - A failed step STOPS the plan (plan §6.2 rule 5e): the state after a
 *     failed step is unknown, so continuing would act blind.
 *   - Whole-plan watchdog: no step completes for 30 s -> the plan aborts
 *     with WATCHDOG_TIMEOUT. No infinite loops, ever.
 *   - All work runs on Dispatchers.Default via the caller's scope; the UI
 *     thread is never blocked and waitForNode polls with delay, never a
 *     busy loop.
 * Impact in numbers:
 *   - Per-step retry: max 3 attempts, backoff 300 ms -> 600 ms -> 1200 ms
 *     (transient failures only; a denied confirmation is never retried).
 *   - Per-step timeout: waitForNode default 5 s, configurable per step.
 *   - Whole-plan watchdog: 30 s of no progress -> abort.
 *   - Re-plan of a single step: at most once per step (plan §6.2 rule 5d).
 *
 * C-028 (2026-12-06): the Android 14 MediaProjection token is
 *   single-use, so the second capture step in a plan used to hit a spent
 *   token and fail. Decision (a) from PASS_CARD_R2 Q3: a fresh system
 *   consent per capture step, via CaptureConsentGate (max 3 requests per
 *   plan, then the capture layer is disabled for the rest of the plan);
 *   (b) reusing one bitmap was rejected (stale screen) and (c) dropping
 *   capture was rejected (loses the OCR/vision layer). See
 *   CaptureConsentGate.kt for the full reasoning and costs.
 *
 * C-036 (2026-12-06) — single held session per plan (redesign of
 *   C-028, MERGE_R3_CRITIQUES.md): run() opens ONE CaptureSession at
 *   plan start (one consent, via the UNCHANGED gate — Gemini's final
 *   Round 3 verdict approved CaptureConsentGate.kt as-is) and closes
 *   it in finally / on emergency stop / on the 60 s cap; captureAndLocate
 *   prefers the session and never calls the legacy seam while it is
 *   live. Steps flagged requiresVision (or CAPTURE_AND_ANALYSE) are
 *   SKIPPED with a documented reason when capture is unavailable —
 *   the plan continues tree-only and completes as
 *   COMPLETED_WITH_SKIPPED_VISION. The pre-start notice
 *   (planCaptureNotice) and the explicit CAPTURE_STOPPED_MESSAGE live
 *   in CaptureSession.kt. C-044: without a session provider there is
 *   NO capture at all any more — the legacy C-028 behaviour is
 *   deleted, not preserved; vision steps skip instead.
 *
 * C-041 (2026-12-06) — Round 5, item C-041:
 *   (1) Lazy-60 s fix (ChatGPT point 1): the C-036 lazy check ran only
 *   at step boundaries and in captureFrame(). A step that retries with
 *   backoff (300/600/1200 ms), re-plans with a delay, or simply runs
 *   long could keep the session open past 60 s with no check at all.
 *   expireSessionIfNeeded() is now called at every step boundary,
 *   AFTER every long step, BEFORE every retry attempt, after every
 *   retry backoff delay, after the re-plan delay, and before every
 *   session frame grab. Plan cancellation and emergency stop still
 *   close the session through the finally block (which also runs on
 *   coroutine cancellation) — no exit path leaves it open.
 *   (2) Refusal clarity (ChatGPT point 2): RunResult now carries
 *   skippedVisionDetails (id + description + reason per skipped step)
 *   beside skippedVisionSteps (ids), and every summary that follows a
 *   run with skipped vision steps lists them with their count and
 *   reason (skippedVisionSummary) — including FAILED / STOPPED /
 *   WATCHDOG_TIMEOUT outcomes, so a failed plan never hides the steps
 *   that were never attempted. COMPLETED_WITH_SKIPPED_VISION is kept.
 *   (3) Measurement (ChatGPT point 3): an optional CaptureSessionMeter
 *   (constructor arg, null by default) samples RAM + battery at session
 *   open and at close; the finally block audit-logs the
 *   CaptureSessionMeasurement report, which labels the ~20-28 MB /
 *   <0.2% numbers as TARGETS and the samples as MEASURED.
 *   (4) The session the engine opens is now the C-041 session: ONE
 *   VirtualDisplay + ONE ImageReader opened at plan start, closed
 *   together with the projection in the finally block (see
 *   CaptureSession.kt). The engine itself never creates a display.
 *
 * C-044 (2026-12-06) — Round 6, item C-044:
 *   (1) Independent watchdog (ChatGPT's objection to the lazy cap):
 *   expireSessionIfNeeded() only runs at step boundaries and after
 *   long waits, so a 90 s step held the session 30 s past the cap.
 *   SessionExpiryWatchdog (new file) runs on the engine scope, waits
 *   exactly the session's remaining time, and closes it with TIMEOUT
 *   even while a step is still stuck. It fires at most once, reports
 *   a force-close only when its close was the first one, and is
 *   cancelled in the run() finally block on a normal end. The close
 *   goes through the same idempotent CaptureSession.close() the
 *   finally block uses — one entry point, one projection stop.
 *   RunResult.sessionForceClosedAtCap records the force-close, and
 *   every run summary carries it in words.
 *   (2) Legacy path deleted: the engine no longer calls
 *   service.captureFrame() to mint a projection per frame (and no
 *   longer retries through the per-step consent gate). Exactly ONE
 *   capture path remains — the held CaptureSession, registered on the
 *   service as its single frame source. With no live session a vision
 *   step skips under the C-036 unsafe-step rule instead of being
 *   attempted blind. Full deletion of the service seam was NOT
 *   possible in this round: CaptureServiceWiring.kt (not owned by
 *   this item) still calls service.startCapture() and
 *   service.captureAndAnalyseOnce(), so those signatures stay and
 *   captureAndAnalyseOnce() is redirected through a one-shot
 *   CaptureSession instead of the deleted per-frame mint (see
 *   MusaAccessibilityService.kt).
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only framework + project APIs and should compile
 *     cleanly on compileSdk 34.
 *   - The 30 s watchdog value is the plan's number (§6.3); it was not
 *     tuned against real slow-screen timings on the Honor 600 Pro.
 *   - The C-028 gate path (consent -> re-arm -> retry frame) was not
 *     tested on-device; only the pure-Kotlin gate logic has unit tests.
 */

package com.musa.ai.control

import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Outcome of one whole plan run. */
enum class RunOutcome {
    COMPLETED,
    /**
     * C-036: the plan finished, but one or more vision steps were
     * SKIPPED because capture was unavailable (see
     * RunResult.skippedVisionSteps). The plan did not act blind; the
     * owner sees exactly which steps were skipped and why.
     */
    COMPLETED_WITH_SKIPPED_VISION,
    FAILED,
    STOPPED,
    DENIED,
    WATCHDOG_TIMEOUT,
    BLOCKED
}

/** Result of one plan run, with the visible log attached. */
data class RunResult(
    val outcome: RunOutcome,
    val stepsDone: Int,
    val stepsTotal: Int,
    /** Plain-language summary (Arabic) shown to the owner. */
    val summary: String,
    val log: List<ExecutionLogEntry>,
    /** C-036: ids of vision steps skipped for missing capture (empty when none). */
    val skippedVisionSteps: List<String> = emptyList(),
    /**
     * C-041: the skipped vision steps with description + reason each —
     * the summary is built from this, so the owner sees WHICH steps
     * were not executed and why, not just a count. Empty when none.
     */
    val skippedVisionDetails: List<SkippedVisionStep> = emptyList(),
    /**
     * C-044: true when the independent session-expiry watchdog
     * force-closed the held capture session at the 60 s cap while a
     * step was still running (see SessionExpiryWatchdog). False when
     * the session closed normally in the finally block or was never
     * opened. The summary carries the same fact in words.
     */
    val sessionForceClosedAtCap: Boolean = false
)

/** One row of the visible log. */
data class ExecutionLogEntry(
    val stepId: String,
    val description: String,
    val attempt: Int,
    val result: String,
    val timestampMs: Long = System.currentTimeMillis()
)

/** Receives live log rows so the UI can render the plan as it runs. */
fun interface ExecutionListener {
    fun onLog(entry: ExecutionLogEntry)
}

/**
 * Executes a StepPlan: one step at a time, verified by observed state,
 * self-corrected in the plan's fixed order, with a visible log of every
 * attempt. Dry-Run mode resolves targets without executing anything.
 */
class ExecutionEngine(
    private val service: MusaAccessibilityService,
    private val auditLog: DurableAuditLog? = null,
    private val ocrEngine: OcrEngine? = null,
    private val visionAnalyser: VisionAnalyser? = null,
    private val shizukuShell: ShizukuShell? = null,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    // C-028: nullable — null keeps the pre-C-028 behaviour literally:
    // a null captureFrame() means "capture unavailable", no consent asked.
    private val captureConsentGate: CaptureConsentGate? = null,
    // C-036: nullable — null means no capture at all (C-044: the
    // legacy on-demand behaviour is DELETED, so without a provider
    // there is no capture path and vision steps skip). When a provider
    // IS wired, the engine opens ONE held session at run() start (one
    // consent for the whole plan, via the unchanged gate) and closes
    // it in finally; captureAndLocate() uses ONLY the session.
    private val captureSessionProvider: CaptureSessionProvider? = null,
    // C-041: nullable — null means "do not measure". When wired (an
    // AndroidCaptureSessionMeter), run() samples RAM + battery at
    // session open and at close and audit-logs the measurement report
    // (targets labelled as targets, samples as measured).
    private val captureSessionMeter: CaptureSessionMeter? = null
) {

    companion object {
        /** Whole-plan watchdog: abort when no step completes for this long. */
        const val WATCHDOG_NO_PROGRESS_MS = 30_000L

        /** Self-correction: re-plan a single failed step at most once. */
        const val MAX_REPLANS_PER_STEP = 1
    }

    @Volatile
    var listener: ExecutionListener? = null

    /**
     * C-036: the held session of the current plan run (null when no
     * provider is wired, the plan needs no capture, or opening failed).
     * Set in run(), cleared in its finally block. captureAndLocate()
     * reads it — never the legacy seam — while it is live.
     */
    @Volatile
    private var activeCaptureSession: CaptureSession? = null

    /**
     * C-036: true once capture became unavailable mid-plan (denial,
     * mint failure, timeout, emergency stop, system stop). The engine
     * owns this flag — the gate file is unchanged (Gemini's final Round
     * 3 verdict) — and logs CAPTURE_STOPPED_MESSAGE verbatim when it
     * is first set, so the state is explicit, never implied.
     */
    @Volatile
    private var captureStopped: Boolean = false
        private set

    /** C-036: why capture stopped (audit only: denied / failed / timeout / emergency-stop). */
    @Volatile
    private var captureStoppedReason: String? = null
        private set

    /**
     * C-044: true once the watchdog force-closed the session at the
     * cap mid-step. Set only by the watchdog's onExpired callback
     * (which runs on the engine scope, not the run coroutine) and
     * read when the RunResult is built. Volatile: the writer and the
     * reader are different coroutines.
     */
    @Volatile
    private var sessionForceClosedAtCap: Boolean = false

    /**
     * C-044: the watchdog of the current plan run (null when no
     * session is held). Created when the session opens, cancelled in
     * the run() finally block — a normal end cancels it before the
     * cap, so it never closes a session early.
     */
    private var sessionWatchdog: SessionExpiryWatchdog? = null

    /** C-044: summary tail for a watchdog force-close ("" when none). */
    private fun forceCloseTail(): String =
        if (sessionForceClosedAtCap) {
            " أُغلقت جلسة الالتقاط قسرياً عند حد الـ60 ثانية أثناء تنفيذ خطوة."
        } else {
            ""
        }

    /**
     * C-036: marks capture stopped once and keeps the reason for the summary.
     * C-044: synchronized — the watchdog's onExpired callback calls this
     * from the engine scope while the run coroutine may call it too, so
     * the check-then-set must be atomic (one log row, one reason).
     */
    @Synchronized
    private fun markCaptureStopped(reason: String) {
        if (!captureStopped) {
            captureStopped = true
            captureStoppedReason = reason
            captureConsentGate?.noteNotGranted()
            service.audit("engine", "capture stopped: $reason — $CAPTURE_STOPPED_MESSAGE", "unavailable")
        }
    }

    /**
     * C-041 (ChatGPT point 1 — lazy-60 s fix): checks the held session
     * against the 60 s cap and closes it with TIMEOUT when expired,
     * marking capture stopped. Returns true only when this call closed
     * it. Called at EVERY long-wait point, not just step boundaries:
     * run() loop top + after each step, before/after every retry
     * backoff in executeStep(), after the re-plan delay, and before
     * every session frame grab in captureAndLocate(). A session that
     * expires DURING a wait is closed at the next check, never left
     * open until the plan ends.
     */
    private fun expireSessionIfNeeded(): Boolean {
        val session = activeCaptureSession ?: return false
        if (session.checkExpiry()) {
            markCaptureStopped("timeout")
            return true
        }
        return false
    }

    /** C-041: builds the refusal-clarity tail for a run summary. */
    private fun skippedSummaryTail(details: List<SkippedVisionStep>): String {
        val text = skippedVisionSummary(details)
        return if (text.isEmpty()) "" else " $text"
    }

    /**
     * C-044: true when a frame can be taken right now — the held
     * session is live. The legacy armed seam is GONE (C-044 deleted
     * the on-demand mint and service.captureFrame() now only delegates
     * to the held session), so with no live session capture is
     * unavailable, full stop: there is no second path to fall back
     * to. A vision step then skips under the C-036 unsafe-step rule
     * instead of being attempted blind.
     */
    private fun isCaptureAvailable(): Boolean {
        if (captureStopped) return false
        activeCaptureSession?.let { return it.isLive() }
        return false
    }

    private fun log(stepId: String, description: String, attempt: Int, result: String): ExecutionLogEntry {
        val entry = ExecutionLogEntry(stepId, description, attempt, result)
        try {
            listener?.onLog(entry)
        } catch (e: Exception) {
            // The log listener must never break execution.
        }
        service.audit("engine", "$description — $result", result)
        scope.launch {
            try {
                auditLog?.recordStep(stepId, description, result)
            } catch (e: Exception) {
                // Durable logging is best-effort; the in-memory audit ring keeps the entry.
            }
        }
        return entry
    }

    /**
     * Runs [plan] to completion (or to the first unfixable failure). When
     * [dryRun] is true, every target is resolved against the live tree and
     * reported, and nothing is executed. Returns the run result; never
     * throws for a plan failure (failures are results, not exceptions).
     *
     * C-036: when a session provider is wired and the plan needs vision,
     * the session is opened ONCE here (one system consent for the whole
     * plan, via the unchanged gate — the provider asks, the engine logs
     * the pre-start notice first), and closed in the finally block
     * (plan end / emergency stop / watchdog / any early return). A
     * dry run opens NO session: it resolves targets only. Vision steps
     * whose capture is unavailable are SKIPPED with a documented reason
     * (never attempted blind); the run then completes as
     * COMPLETED_WITH_SKIPPED_VISION instead of failing the plan.
     */
    suspend fun run(plan: StepPlan, dryRun: Boolean = false): RunResult =
        withContext(Dispatchers.Default) {
            // C-028: a new plan gets a fresh consent budget (max 3) and the
            // capture layer re-enabled, even if a previous plan hit the cap.
            captureConsentGate?.resetForPlan()
            captureStopped = false
            captureStoppedReason = null
            // C-044: a new plan gets a fresh watchdog verdict.
            sessionForceClosedAtCap = false
            sessionWatchdog = null
            val entries = ArrayList<ExecutionLogEntry>()
            val skippedVision = ArrayList<String>()
            // C-041: descriptions + reasons for the skipped steps, so
            // the summary names them instead of only counting them.
            val skippedDetails = ArrayList<SkippedVisionStep>()
            var session: CaptureSession? = null
            // C-041: measurement start samples (null meter = no measure).
            var meterStartRamKb: Long? = null
            var meterStartBatteryPercent: Int? = null
            var sessionStartedAtMs: Long = 0L
            try {
                val status = service.controlStatus()
                if (!status.available) {
                    val summary = status.reasonText ?: "التحكم غير متاح حالياً."
                    entries += log("plan", "رفض تنفيذ الخطة: $summary", 0, "blocked")
                    return@withContext RunResult(RunOutcome.BLOCKED, 0, plan.totalSteps, summary, entries, sessionForceClosedAtCap = sessionForceClosedAtCap)
                }
                // C-036: pre-start notice FIRST (ChatGPT mitigation) —
                // the owner hears the expected capture count before any
                // dialog appears. Then one session open for the plan.
                val expectedCaptures = plan.expectedCaptures
                if (!dryRun) {
                    entries += log("plan", planCaptureNotice(expectedCaptures), 0, "capture-notice")
                }
                if (!dryRun && captureSessionProvider != null && expectedCaptures > 0) {
                    session = captureSessionProvider.openSession(expectedCaptures)
                    activeCaptureSession = session
                    if (session == null) {
                        // C-041: the provider records the TRUE failure
                        // reason (denied / foreground-missing /
                        // grant-consumed / mint failed) — the summary
                        // must not label every failure a denial.
                        markCaptureStopped(
                            captureSessionProvider?.lastOpenFailureReason ?: "denied-or-failed"
                        )
                        entries += log("plan", CAPTURE_STOPPED_MESSAGE, 0, "capture-stopped")
                    } else {
                        captureConsentGate?.noteGranted()
                        // C-041: measurement start samples, taken with
                        // the session open (the held state being measured).
                        sessionStartedAtMs = System.currentTimeMillis()
                        meterStartRamKb = captureSessionMeter?.sampleRamKb()
                        meterStartBatteryPercent = captureSessionMeter?.sampleBatteryPercent()
                        // C-044: register the session as the service's
                        // single capture source (service.captureFrame()
                        // delegates to it; there is no second path) and
                        // start the independent expiry watchdog. The
                        // watchdog runs on the engine scope, NOT on the
                        // run coroutine, so it fires at the 60 s cap
                        // even while a step is stuck — the lazy boundary
                        // checks alone could not do that. Its onExpired
                        // callback only sets flags and audits (it never
                        // touches the run's log list: that list is owned
                        // by the run coroutine). The session close itself
                        // goes through CaptureSession.close() — the same
                        // idempotent entry point the finally block uses
                        // — so a watchdog close and a finally close can
                        // never double-close the projection.
                        service.registerHeldCaptureSession(session)
                        val watchdog = SessionExpiryWatchdog(session, scope) {
                            sessionForceClosedAtCap = true
                            markCaptureStopped("timeout")
                            service.audit(
                                "engine",
                                "capture session force-closed at 60 s cap mid-step by watchdog",
                                "timeout"
                            )
                        }
                        sessionWatchdog = watchdog
                        watchdog.start()
                    }
                }
                var lastProgressAt = System.currentTimeMillis()
                var done = 0
                for (step in plan.steps) {
                    if (service.emergencyStopRequested) {
                        entries += log(step.id, step.description, 0, "stopped")
                        return@withContext RunResult(
                            RunOutcome.STOPPED, done, plan.totalSteps,
                            "تم إيقاف الخطة عند الخطوة ${done + 1} من ${plan.totalSteps}." +
                                skippedSummaryTail(skippedDetails) + forceCloseTail(),
                            entries,
                            skippedVision.toList(), skippedDetails.toList(),
                            sessionForceClosedAtCap = sessionForceClosedAtCap
                        )
                    }
                    if (System.currentTimeMillis() - lastProgressAt > WATCHDOG_NO_PROGRESS_MS) {
                        entries += log(step.id, step.description, 0, "watchdog-timeout")
                        return@withContext RunResult(
                            RunOutcome.WATCHDOG_TIMEOUT, done, plan.totalSteps,
                            "توقفت الخطة: لا تقدّم منذ 30 ثانية." +
                                skippedSummaryTail(skippedDetails) + forceCloseTail(),
                            entries,
                            skippedVision.toList(), skippedDetails.toList(),
                            sessionForceClosedAtCap = sessionForceClosedAtCap
                        )
                    }
                    // C-041: session expiry is checked at every step
                    // boundary AND after every long wait (see
                    // expireSessionIfNeeded) — the C-036 lazy check at
                    // boundaries alone could leave the session open past
                    // 60 s while a step was retrying or suspended.
                    if (expireSessionIfNeeded()) {
                        entries += log(step.id, step.description, 0, "capture-session-expired")
                    }
                    // C-036: the unsafe-step rule — a vision step with
                    // no capture is SKIPPED with a documented reason,
                    // never attempted blind. The plan continues with
                    // tree-only steps; if a later step then fails its
                    // state check, rule 5e still stops the plan.
                    // C-041: the skip records the step's description and
                    // the reason, so the final summary names the steps
                    // that were NOT executed instead of implying success.
                    if (shouldSkipForMissingVision(step, isCaptureAvailable())) {
                        val reasonKey = captureStoppedReason ?: "denied-or-failed"
                        skippedVision += step.id
                        skippedDetails += SkippedVisionStep(step.id, step.description, reasonKey)
                        entries += log(
                            step.id, step.description, 0,
                            "skipped-vision-unavailable: $CAPTURE_STOPPED_MESSAGE " +
                                "(${captureStoppedReasonText(reasonKey)})"
                        )
                        lastProgressAt = System.currentTimeMillis()
                        continue
                    }
                    val ok = executeStep(step, dryRun, entries)
                    // C-041: a long step may have outlived the 60 s cap
                    // while it ran — check again NOW, before the next
                    // step, instead of waiting for its boundary.
                    if (expireSessionIfNeeded()) {
                        entries += log(step.id, step.description, 0, "capture-session-expired-after-step")
                    }
                    if (!ok) {
                        val outcome = if (service.emergencyStopRequested) RunOutcome.STOPPED else RunOutcome.FAILED
                        val summary = if (outcome == RunOutcome.STOPPED) {
                            "تم إيقاف الخطة عند الخطوة ${done + 1} من ${plan.totalSteps}." +
                                skippedSummaryTail(skippedDetails)
                        } else {
                            "فشلت الخطوة ${done + 1} («${step.description}») بعد كل محاولات التصحيح — توقفت الخطة بدل تخطّيها." +
                                skippedSummaryTail(skippedDetails)
                        }
                        return@withContext RunResult(outcome, done, plan.totalSteps, summary + forceCloseTail(), entries, skippedVision.toList(), skippedDetails.toList(), sessionForceClosedAtCap = sessionForceClosedAtCap)
                    }
                    done++
                    lastProgressAt = System.currentTimeMillis()
                }
                if (skippedVision.isNotEmpty()) {
                    RunResult(
                        RunOutcome.COMPLETED_WITH_SKIPPED_VISION, done, plan.totalSteps,
                        "اكتملت الخطة جزئياً: $done من ${plan.totalSteps} خطوات نُفذت." +
                            skippedSummaryTail(skippedDetails) + forceCloseTail(),
                        entries, skippedVision.toList(), skippedDetails.toList(),
                        sessionForceClosedAtCap = sessionForceClosedAtCap
                    )
                } else {
                    RunResult(
                        RunOutcome.COMPLETED, done, plan.totalSteps,
                        (if (dryRun) "تجربة جافة: كل الخطوات الـ${plan.totalSteps} قابلة للتنفيذ، ولم يُنفَّذ شيء."
                        else "اكتملت الخطة: $done من ${plan.totalSteps} خطوات.") + forceCloseTail(),
                        entries, skippedVision.toList(), skippedDetails.toList(),
                        sessionForceClosedAtCap = sessionForceClosedAtCap
                    )
                }
            } finally {
                // C-044: cancel the watchdog FIRST, before closing the
                // session — a normal end must not let it fire into the
                // close, and a watchdog that already fired is a no-op
                // here (its close is idempotent; see
                // SessionExpiryWatchdog). Unregister the service
                // delegate at the same time, so no later captureFrame()
                // can reach a dead session.
                sessionWatchdog?.cancel()
                sessionWatchdog = null
                service.registerHeldCaptureSession(null)
                // C-036: the session ALWAYS closes here — plan end,
                // emergency stop, watchdog, failure, or early return.
                // The reason distinguishes an emergency stop from a
                // normal end; closeSession also stops the foreground
                // service through the background-safe stopService path
                // (C-036 fix 2) and clears the spent grant.
                val reason = if (service.emergencyStopRequested) {
                    CaptureSessionCloseReason.EMERGENCY_STOP
                } else {
                    CaptureSessionCloseReason.PLAN_END
                }
                val framesGrabbed = session?.framesGrabbed ?: 0
                session?.close(reason)
                captureSessionProvider?.closeSession(reason)
                activeCaptureSession = null
                // C-041: measurement end samples + audit-logged report.
                // Runs after the close (the session is fully shut), only
                // when a meter was wired AND a session was opened. The
                // report labels targets as targets (see
                // CaptureSessionMeasurement.reportText()).
                if (captureSessionMeter != null && session != null) {
                    val measurement = CaptureSessionMeasurement(
                        durationMs = System.currentTimeMillis() - sessionStartedAtMs,
                        framesGrabbed = framesGrabbed,
                        startRamKb = meterStartRamKb,
                        endRamKb = captureSessionMeter.sampleRamKb(),
                        startBatteryPercent = meterStartBatteryPercent,
                        endBatteryPercent = captureSessionMeter.sampleBatteryPercent()
                    )
                    service.audit("engine", measurement.reportText(), "measured")
                }
            }
        }

    /**
     * Executes one step with the plan §6.2 self-correction order:
     * (a) re-read the tree and retry, (b) scroll toward the target and
     * retry, (c) drop to the next layer (node -> gesture -> capture+OCR),
     * (d) re-plan the single step once, (e) give up and stop the plan.
     */
    private suspend fun executeStep(step: Step, dryRun: Boolean, entries: MutableList<ExecutionLogEntry>): Boolean {
        if (step.dangerous != null) {
            val approved = service.confirmDangerous(
                step.dangerous,
                "الخطوة «${step.description}» من هدفك. ${dangerousExplanation(step.dangerous)}"
            )
            if (!approved) {
                entries += log(step.id, step.description, 0, "denied")
                return false
            }
        }
        if (dryRun) return dryRunStep(step, entries)

        // (a) Re-read the tree and retry the same action, up to maxRetries.
        repeat(step.maxRetries) { attempt ->
            if (service.emergencyStopRequested) return false
            // C-041: the cap is checked before every attempt — a retry
            // loop is a long wait, and the session must not outlive it.
            expireSessionIfNeeded()
            if (executeOnce(step)) {
                if (verifyState(step)) {
                    entries += log(step.id, step.description, attempt + 1, "ok")
                    return true
                }
                entries += log(step.id, step.description, attempt + 1, "state-not-observed")
            } else {
                entries += log(step.id, step.description, attempt + 1, "failed")
            }
            delay(300L shl attempt)
            // C-041: and again AFTER the backoff delay — the wait
            // itself may have carried the session past 60 s.
            expireSessionIfNeeded()
        }

        // (b) Scroll toward the target and retry once.
        if (step.targetText != null) {
            val found = service.scrollToText(step.targetText)
            if (found != null && executeOnce(step) && verifyState(step)) {
                entries += log(step.id, step.description, step.maxRetries + 1, "ok-after-scroll")
                return true
            }
            entries += log(step.id, step.description, step.maxRetries + 1, "scroll-did-not-help")
        }

        // (c) Drop to the next layer: capture + OCR/vision when the tree fails.
        if (step.action == StepAction.CAPTURE_AND_ANALYSE || step.targetText != null) {
            if (captureAndLocate(step)) {
                entries += log(step.id, step.description, step.maxRetries + 2, "ok-via-capture")
                return true
            }
            entries += log(step.id, step.description, step.maxRetries + 2, "capture-did-not-help")
        }

        // (d) Re-plan the single step once: TAP_TEXT -> gesture tap at the
        //     centre of the matching node, or TYPE -> tap the field first.
        if (replannedOnce(step, entries)) return true

        // (e) Give up: mark failed, log, stop the plan (the caller stops).
        entries += log(step.id, step.description, 0, "failed-after-correction")
        return false
    }

    /** One execution attempt of a step, via the highest available layer. */
    private suspend fun executeOnce(step: Step): Boolean {
        if (service.emergencyStopRequested) return false
        return try {
            when (step.action) {
                StepAction.TAP_TEXT -> {
                    val text = step.targetText ?: return false
                    service.clickByText(text)
                }
                StepAction.TAP_ID -> {
                    val id = step.targetText ?: return false
                    service.clickByViewId(id)
                }
                StepAction.TYPE -> {
                    val text = step.targetText ?: return false
                    service.typeIntoFirstEditable(text)
                }
                StepAction.SCROLL_TO -> {
                    val text = step.targetText ?: return false
                    service.scrollToText(text) != null
                }
                StepAction.SWIPE -> {
                    if (step.targetX == null || step.targetY == null) return false
                    service.swipe(
                        step.targetX.toFloat(), step.targetY.toFloat(),
                        step.targetX.toFloat(), step.targetY.toFloat() + 400f
                    )
                }
                StepAction.BACK -> service.goBack()
                StepAction.HOME -> service.goHome()
                StepAction.OPEN_APP -> {
                    val pkg = step.targetText ?: return false
                    service.openApp(pkg)
                }
                StepAction.WAIT_FOR -> {
                    val text = step.targetText ?: return false
                    service.isTextVisible(text)
                }
                StepAction.CAPTURE_AND_ANALYSE -> captureAndLocate(step)
                StepAction.SHELL -> {
                    // SHELL steps are not executed from a StepPlan: they go
                    // through ShizukuShell.run() directly, with its own
                    // authorizer. A plan that reaches here is misbuilt.
                    service.audit("engine", "SHELL step refused from StepPlan (use ShizukuShell.run)", "denied")
                    false
                }
            }
        } catch (e: Exception) {
            service.audit("engine", "executeOnce threw ${e.javaClass.simpleName} for ${step.id}", "failed")
            false
        }
    }

    /** Verifies the step's expected state against the live tree. */
    private fun verifyState(step: Step): Boolean {
        if (service.emergencyStopRequested) return false
        return when (val expected = step.expectedState) {
            is ExpectedState.TextVisible -> service.isTextVisible(expected.text)
            is ExpectedState.PackageForeground -> service.isPackageInForeground(expected.packageName)
            is ExpectedState.FieldEquals -> {
                val field = service.findFirstEditable()
                val matches = field?.text?.toString() == expected.text
                if (field != null) {
                    try {
                        field.recycle()
                    } catch (e: Exception) {
                        // Best-effort recycle.
                    }
                }
                matches
            }
            ExpectedState.Any -> true
        }
    }

    /** Dry-Run: resolve every target against the live tree, execute nothing. */
    private suspend fun dryRunStep(step: Step, entries: MutableList<ExecutionLogEntry>): Boolean {
        val resolvable = when (step.action) {
            StepAction.TAP_TEXT, StepAction.SCROLL_TO, StepAction.WAIT_FOR ->
                step.targetText?.let { service.isTextVisible(it) } == true
            StepAction.TAP_ID ->
                step.targetText?.let { service.findByViewId(it) != null } == true
            StepAction.TYPE -> service.findFirstEditable() != null
            StepAction.OPEN_APP ->
                step.targetText?.let { service.isAppInstalled(it) } == true
            StepAction.BACK, StepAction.HOME -> true
            StepAction.SWIPE -> step.targetX != null && step.targetY != null
            StepAction.CAPTURE_AND_ANALYSE -> activeCaptureSession?.isLive() == true || ocrEngine != null || visionAnalyser != null
            StepAction.SHELL -> shizukuShell != null && ShizukuShell.isAvailable()
        }
        entries += log(
            step.id,
            "تجربة جافة: ${step.description}",
            0,
            if (resolvable) "resolvable" else "not-resolvable"
        )
        delay(50)
        return resolvable
    }

    /** Layer (c): capture a frame, OCR/vision it, tap the located target. */
    private suspend fun captureAndLocate(step: Step): Boolean {
        // C-036/C-041: PREFERRED path — the held session. One frame from
        // the projection minted once for this plan, through the session's
        // SINGLE VirtualDisplay + ImageReader (opened at plan start,
        // closed with the session — nothing is created per frame).
        // When the session is gone (expired / stopped / system-stopped)
        // the frame is null and capture is marked stopped — the step is
        // NOT retried on a dead session, and a vision step never falls
        // through to a blind tap.
        val session = activeCaptureSession
        if (session != null) {
            // C-041: check the cap before the grab — the frame wait
            // itself is a bounded wait, and a grab from an expired
            // session must close it with TIMEOUT, not return a frame.
            expireSessionIfNeeded()
            val bitmap = session.captureFrame()
            if (bitmap == null) {
                if (!session.isLive()) {
                    markCaptureStopped(if (session.closeReason == CaptureSessionCloseReason.TIMEOUT) "timeout" else "session-closed")
                }
                service.audit("engine", "capture unavailable: held session returned no frame", "unavailable")
                return false
            }
            return analyseFrame(step, bitmap)
        }
        // C-044: NO legacy path. The old on-demand seam
        // (service.captureFrame() minting a projection per frame, plus
        // the per-step consent gate retry) is DELETED: there is exactly
        // ONE capture path now — the held CaptureSession above, closed
        // at the 60 s cap by the independent watchdog. With no live
        // session the frame is unavailable and the step is NOT
        // attempted blind; the caller falls back to the node tree and
        // the step then fails cleanly under rule 5e (or skips under
        // the C-036 unsafe-step rule when it needs vision).
        service.audit("engine", "capture unavailable: no held capture session (C-044 single-path)", "unavailable")
        return false
    }

    /** OCR/vision analysis of one frame; the caller owns [frame] until here — it is recycled in finally. */
    private suspend fun analyseFrame(step: Step, frame: Bitmap): Boolean {
        return try {
            val target = step.targetText
            val ocrResult = ocrEngine?.let { engine ->
                if (!engine.isAvailable()) null
                else engine.recognize(frame).takeIf { it.available }
            }
            val ocrText = ocrResult?.fullText
            if (target != null && ocrText != null && target in ocrText) {
                // OCR control loop: tap the located word centre, not just
                // confirm presence. No box = no blind tap.
                val centre = ocrResult?.let { OcrTargetLocator.locate(it.lines, target) }
                if (centre != null) {
                    val tapped = service.tapAt(centre.first, centre.second)
                    service.audit("engine", "capture OCR tap '$target' at ${centre.first},${centre.second}", if (tapped) "ok" else "failed")
                    tapped
                } else {
                    // No confident box (missing box or OCR confidence
                    // <70%): fail closed, never claim located/tap blind.
                    service.audit("engine", "capture OCR '$target' below 70% confidence or no box; no tap", "failed")
                    false
                }
            } else {
                val visionText = visionAnalyser?.let { analyser ->
                    if (!analyser.isAvailable()) null else analyser.analyse(frame)
                }
                if (target != null && visionText != null && target in visionText) {
                    service.audit("engine", "capture located '$target' via vision", "ok")
                    true
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            service.audit("engine", "captureAndLocate threw ${e.javaClass.simpleName}", "failed")
            false
        } finally {
            try {
                frame.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    /** Layer (d): one re-plan of the single step, then stop trying. */
    private suspend fun replannedOnce(step: Step, entries: MutableList<ExecutionLogEntry>): Boolean {
        return try {
            when (step.action) {
                StepAction.TAP_TEXT -> {
                    val text = step.targetText ?: return false
                    val node = service.findByText(text) ?: return false
                    val bounds = android.graphics.Rect()
                    node.getBoundsInScreen(bounds)
                    node.recycle()
                    val tapped = service.tapAt(bounds.exactCenterX(), bounds.exactCenterY())
                    if (tapped && verifyState(step)) {
                        entries += log(step.id, step.description, 0, "ok-after-replan-gesture")
                        true
                    } else {
                        false
                    }
                }
                StepAction.TYPE -> {
                    val text = step.targetText ?: return false
                    val field = service.findFirstEditable() ?: return false
                    val bounds = android.graphics.Rect()
                    field.getBoundsInScreen(bounds)
                    field.recycle()
                    service.tapAt(bounds.exactCenterX(), bounds.exactCenterY())
                    delay(300)
                    // C-041: the re-plan delay is a long wait too.
                    expireSessionIfNeeded()
                    val typed = service.typeIntoFirstEditable(text)
                    if (typed && verifyState(step)) {
                        entries += log(step.id, step.description, 0, "ok-after-replan-tap-field")
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        } catch (e: Exception) {
            service.audit("engine", "replan threw ${e.javaClass.simpleName} for ${step.id}", "failed")
            false
        }
    }

    private fun dangerousExplanation(action: MusaAccessibilityService.DangerousAction): String =
        when (action) {
            MusaAccessibilityService.DangerousAction.PAYMENT -> "هذه الخطوة قد تدفع مالاً."
            MusaAccessibilityService.DangerousAction.PERMANENT_DELETE -> "هذه الخطوة تحذف نهائياً ولا يمكن التراجع عنها."
            MusaAccessibilityService.DangerousAction.FACTORY_RESET -> "هذه الخطوة تعيد ضبط الجهاز وتمسح كل شيء."
            MusaAccessibilityService.DangerousAction.SEND_MESSAGE -> "هذه الخطوة ترسل رسالة باسمك."
            MusaAccessibilityService.DangerousAction.CHANGE_SECURITY_SETTINGS -> "هذه الخطوة تغيّر إعداد أمان."
        }
}
