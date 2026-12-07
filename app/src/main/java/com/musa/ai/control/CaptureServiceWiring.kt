/*
 * C-018 — CaptureServiceWiring: MediaProjection Activity launcher + capture service
 * ============================================================================
 * Item:        C-018
 * Title:       CaptureServiceWiring — MediaProjection launcher + capture service
 * Path:        app/src/main/java/com/musa/ai/control/CaptureServiceWiring.kt
 * Problem:     The C-011 capture seam (startCapture/captureFrame) is real
 *              code, but it cannot start itself: the system screen-capture
 *              permission intent must be launched from an Activity, and the
 *              capture session must live in a foreground service with
 *              foregroundServiceType="mediaProjection" or the system kills
 *              it. This file wires both halves: the Activity launcher that
 *              collects the permission result, and the foreground service
 *              that holds the session.
 * Dependencies: NONE added. MediaProjectionManager, ActivityResultContracts
 *              and foreground services are Android framework APIs.
 *              minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. AndroidManifest.xml: declare .control.MusaCaptureService with
 *      android:foregroundServiceType="mediaProjection" (snippet in
 *      council/round1/PHONE_CONTROL_PLAN.md §9.1) + the
 *      FOREGROUND_SERVICE and FOREGROUND_SERVICE_MEDIA_PROJECTION
 *      permissions.
 *   2. In MainActivity (or the control screen's Activity), create one
 *      CapturePermissionLauncher in onCreate and keep it for the session:
 *        private val captureLauncher = CapturePermissionLauncher(this) { granted ->
 *            if (granted) MusaCaptureService.start(this)
 *        }
 *      Call captureLauncher.requestCapturePermission() when the owner (or
 *      the wizard, C-021) enables the Extended tier. The system shows its
 *      capture dialog once per session; the service cannot request it.
 *   3. MusaCaptureService.start(context) starts the foreground service;
 *      it hands (resultCode, resultData) to
 *      MusaAccessibilityService.startCapture() with the analyser the
 *      engine registered (OCR C-019 / vision C-020). The service only
 *      ARMS capture — it holds the permission result, NOT a live session:
 *      the C-011 seam acquires the MediaProjection + VirtualDisplay +
 *      ImageReader per frame and releases them IMMEDIATELY after the
 *      frame is grabbed (on-demand only, Gemini Round 1). stop() disarms
 *      capture and ends the service.
 *   4. The capture permission result is consumed ON DEMAND per analysis,
 *      never held as a live session across steps: the engine arms it when
 *      a step needs the capture layer (or uses the one-shot
 *      captureAndAnalyseOnce), and disarms it when the analysis is done.
 *      A live VirtualDisplay costs battery and memory, so it exists only
 *      for the ~1-2 s of one frame grab + analysis.
 * Test:       (a) On-device: request permission once, verify
 *              isCapturing() is true and captureFrame() returns a bitmap
 *              whose dimensions match HALF the display (0.5x capture).
 *              (b) Deny the system dialog -> launcher reports granted=false,
 *              no service starts, no crash. (c) Stop the service mid-plan ->
 *              the engine's CAPTURE_AND_ANALYSE step reports "capture
 *              unavailable" and falls back to the node tree instead of
 *              crashing. (d) Second capture after the first frame -> the
 *              Android 14 token is spent; the service disarms and the next
 *              analysis needs a fresh permission request (not a crash).
 * Security / performance notes:
 *   - Screen capture is the most sensitive permission in this plan: it
 *     sees everything on screen, including other apps. It is therefore
 *     Extended-tier only (C-022), armed per analysis, and disarmed when
 *     the analysis is done. Frames are analysed in memory and recycled
 *     immediately (see C-016 captureAndLocate); no frame is ever written
 *     to disk by this wiring — screenshots to disk go only through the
 *     allow-listed Shizuku screencap op (C-013) with human approval.
 *   - The foreground service shows a persistent notification while
 *     capture is armed, so the owner always sees that the screen may be
 *     read.
 *   - ON-DEMAND ONLY (Gemini Round 1, 2026-12-06): Android 14 cannot
 *     reuse the MediaProjection token after stopping / context switch
 *     without re-showing the user consent window every time; keeping a
 *     VirtualDisplay + ImageReader (RGBA_8888) active costs ~30-60 MB RAM
 *     + 5-15% battery/hour. Capture is therefore acquired per analysis
 *     and the VirtualDisplay + ImageReader + projection are closed /
 *     released IMMEDIATELY after the frame is analysed (never held
 *     across steps). The token is single-use: after the first frame the
 *     next capture needs a fresh consent via CapturePermissionLauncher.
 * Impact in numbers:
 *   - One system dialog per session (not per frame, not per step).
 *   - 0 MB RAM / 0% battery held between analyses: the VirtualDisplay +
 *     ImageReader exist only for the ~1-2 s of one frame grab + analysis
 *     (a held session would cost ~30-60 MB RAM and 5-15% battery/hour).
 *     Frame capture: one on-demand acquire + one acquireLatestImage() per
 *     step that needs it (~5-20 ms on-device for the grab itself, plus up
 *     to 1500 ms bounded wait for the first frame of a fresh display).
 *
 * Gemini Round 1 fix (2026-12-06): this wiring was changed from
 * "start a capture session per plan and hold it" to "arm the permission
 * result; the C-011 seam acquires/releases the live resources per frame".
 * No other behaviour changed.
 *
 * C-028 (2026-12-06) — per-step re-consent (answer to PASS_CARD_R2 Q3):
 *   the Android 14 token is single-use, so a plan's second capture step
 *   needs a FRESH system dialog. The launcher below gained a suspend
 *   re-consent path (awaitFreshConsent) and the factory
 *   createCaptureConsentGate() builds a CaptureConsentGate whose
 *   requester shows that dialog from the Activity and re-arms the
 *   service on grant (the launcher's onResult must keep calling
 *   MusaCaptureService.start — see step 2). The gate caps requests at
 *   3 per plan, then disables the capture layer for the rest of the
 *   plan; a denial returns "capture unavailable" and the engine falls
 *   back to the node tree (rule 5e). The "one dialog per session" line
 *   in Impact below therefore holds only for a single capture; a plan
 *   with N capture steps needs up to N dialogs, one per step.
 *
 * C-036 (2026-12-06) — single held session per plan + Gemini final
 *   Round 3 code-verdict fixes (see council/round4/C-036_CAPTURE_SESSION.md
 *   § "إصلاحات حكم Gemini على كود الجولة 3"):
 *   (1) RACE in awaitFreshConsent: the launcher completed
 *   pendingReconsent right after onResult(), before onStartCommand had
 *   armed the service, so the plan's retry captureFrame() failed at
 *   once. Fixed: the launcher now waits for the service's ARMING
 *   SIGNAL (a CompletableDeferred completed in onStartCommand after
 *   startCapture() returns, bounded by a 5 s timeout — no fixed
 *   delay) before completing the pending consent, and launcher.launch()
 *   runs inside withContext(Dispatchers.Main).
 *   (2) STOP FROM BACKGROUND crash: MusaCaptureService.stop() used
 *   context.startService(ACTION_STOP), which throws
 *   IllegalStateException on Android 8+ when the app is in the
 *   background. Fixed: stop() now uses context.stopService(...);
 *   onDestroy() already closes the session. Every stop path
 *   (engine finally via CaptureSessionProvider.closeSession, emergency
 *   stop via the engine finally) funnels through this safe call; the
 *   ACTION_STOP branch in onStartCommand stays only as a defensive
 *   receiver — nothing sends it any more.
 *   (3) captureOnceSession ran synchronously on the Main thread from
 *   onStartCommand (capture + analysis on Main = ANR risk). Fixed:
 *   it now runs in the service's background scope
 *   (Dispatchers.Default); startForeground still happens synchronously
 *   on Main, and stopSelf() runs only AFTER the capture completes.
 *   (4) NEW: ActivityCaptureSessionProvider — the Activity-side
 *   CaptureSessionProvider: one consent per plan through the UNCHANGED
 *   CaptureConsentGate, mint once via getMediaProjection, hold the
 *   MediaProjection in a CaptureSessionHolder. See CaptureSession.kt
 *   for the corrected token semantics (the Intent mints once; the
 *   minted object stays valid until stop()).
 *   The C-028 "one dialog per session / token single-use per frame"
 *   statements below are SUPERSEDED by C-036 for the session path;
 *   they still describe the legacy on-demand seam
 *   (MusaAccessibilityService.captureFrame) when no session provider
 *   is wired.
 *
 * C-041 (2026-12-06) — P0 grant-theft fix + foreground-only mode
 *   + awaitFreshConsent timeout (Gemini final Round 4 code verdict,
 *   parent-verified against the code):
 *   (P0) The permission result was consumed TWICE: on grant, the
 *   launcher's onResult called MusaCaptureService.start(), whose
 *   startCaptureSession() called service.startCapture() — storing the
 *   same resultData in the legacy seam, whose first captureFrame()
 *   mints a MediaProjection from it — and then openSession() ->
 *   mintSession() called getMediaProjection() a second time on the
 *   same Intent, which throws SecurityException on Android 14, so
 *   openSession() failed 100%. The same file documented "the
 *   permission result is used for exactly ONE getMediaProjection()
 *   call per grant" while the wiring violated it.
 *   Fix, explicit in code: a session-owner flag
 *   (MusaCaptureService.sessionProviderOwnsCapture, set by
 *   createCaptureSessionProvider) + a start-mode decision
 *   (resolveCaptureServiceStartMode). When the provider owns the
 *   session, start() runs beginCaptureForeground() ONLY — the Android
 *   14 prerequisite for getMediaProjection() (an active
 *   mediaProjection foreground service) — and NEVER calls
 *   service.startCapture(), so the grant reaches mintSession()
 *   unconsumed. Deleting start() with no replacement would ALSO
 *   break minting (no foreground service -> SecurityException), so
 *   the foreground-only path is mandatory, not optional. A second
 *   guard: openSession() refuses to mint when the legacy seam is
 *   already armed (isCapturing() == true) — fails closed instead of
 *   throwing. Unit tests: CaptureServiceStartPolicyTest proves the
 *   mode decision (provider-owned -> FOREGROUND_ONLY, always).
 *   (TIMEOUT) awaitFreshConsent() awaited its deferred with NO
 *   timeout (the withTimeoutOrNull in the file belonged to awaitArmed,
 *   a different function): if the Activity is destroyed while the
 *   system dialog is up, launcherScope dies without completing the
 *   deferred and the plan hangs forever. It now awaits inside
 *   withTimeoutOrNull(AWAIT_FRESH_CONSENT_TIMEOUT_MS = 6_000L) and
 *   returns false on timeout (fails closed). Trade-off, recorded:
 *   an owner who answers the dialog after 6 s is treated as a denial
 *   FOR THIS PLAN (the grant itself still lands via onResult and
 *   stays available for a later plan); the timeout only guards the
 *   destroyed-Activity hang, it does not cancel the dialog.
 *   (C-043 supersedes the 6 s value: 30_000L, and the destroy hang
 *   is now also closed at the source by the lifecycle observer —
 *   see the C-043 block below.)
 *   (VD) mintSession() now opens the session's single VirtualDisplay
 *   + ImageReader (CaptureSession.open()) right after minting and
 *   fails closed when open() fails — see CaptureSession.kt (C-041).
 *
 * Round 3 closure confirmation (C-041, verified by reading this
 * file in this round — Gemini final Round 4 verdict §1): the three
 * CaptureServiceWiring fixes ARE present — awaitFreshConsent runs
 * its launch inside withContext(Dispatchers.Main) and waits for the
 * arming signal (awaitArmed); stop() uses context.stopService();
 * captureOnceSession() runs on Dispatchers.Default. The new
 * CaptureSessionProvider integration is what exposed the P0 above.
 *
 * C-043 (2026-12-06) — lost-wakeup race + consent timeout + destroy
 *   hang (parent-verified against the code):
 *   (1) ARMING RACE: completeArming() zeroed armingDeferred = null
 *   the instant it completed, while awaitArmed() read the field and
 *   returned false when null — so an onStartCommand that ran fast,
 *   before the launcher's async block read the field, reported
 *   failure even though the service armed fine. Fixed two ways:
 *   completeArming() now KEEPS the completed deferred in the field
 *   (only prepareArmingSignal() replaces it at the next start), so
 *   a late reader awaits an already-completed signal and gets its
 *   true value; AND startForegroundOnly() / start() now RETURN the
 *   CompletableDeferred they prepared, and
 *   startForegroundOnlyAndAwaitArmed() awaits THAT reference
 *   directly instead of re-reading the field. awaitArmed() stays
 *   for the launcher path (its contract is now explicit: call it
 *   only after a start() in the same grant flow — the two call
 *   sites always start first, so a completed signal it reads is
 *   the current start's, never a stale one).
 *   (2) CONSENT TIMEOUT 6 s -> 30 s: a human answering the Android
 *   14 "Entire screen" picker needs more than 6 s, and the 500 ms
 *   arming wait rides inside the same bound. The trade-off is
 *   unchanged, only the number moves: an owner answering after
 *   30 s counts as a denial FOR THIS PLAN (the grant itself still
 *   lands via onResult for a later plan). PLUS the destroy hang is
 *   now closed at the source: the launcher registers a
 *   DefaultLifecycleObserver on the Activity and its onDestroy
 *   completes any pending re-consent with false AND cancels
 *   launcherScope, so no hang is possible when the Activity is
 *   destroyed (0 ms) — the 30 s timeout is only the backstop for
 *   a dialog the owner simply never answers.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only stable framework APIs present since API 26 (the
 *     3-argument startForeground overload is API 29+ and is guarded) and
 *     should compile cleanly on compileSdk 34.
 *   - Whether MagicOS 11 shows any extra warning on the MediaProjection
 *     dialog, or throttles repeated capture requests, was not tested on
 *     the device.
 *   - Whether a second getMediaProjection() with the same permission result
 *     succeeds on this device (token reuse) was not tested on-device: the
 *     code treats a failure as "token spent" and disarms capture, per
 *     Gemini's stated Android 14 single-use-token rule.
 */

package com.musa.ai.control

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Holds the MediaProjection permission result for the current session.
 * The Activity owns the launcher; the service reads the result from here.
 * Cleared when capture is disarmed (stop() called, or the Android 14 token
 * spent after the first frame — see MusaAccessibilityService.captureFrame).
 */
object CaptureSessionResult {
    @Volatile
    var resultCode: Int = Activity.RESULT_CANCELED

    @Volatile
    var resultData: Intent? = null

    fun isGranted(): Boolean =
        resultCode == Activity.RESULT_OK && resultData != null

    fun clear() {
        resultCode = Activity.RESULT_CANCELED
        resultData = null
    }
}

/**
 * Activity-side launcher for the system screen-capture permission. Create
 * once (e.g. in MainActivity.onCreate) and keep for the session.
 * [onResult] receives true when the owner allowed capture.
 */
class CapturePermissionLauncher(
    activity: ComponentActivity,
    private val onResult: (Boolean) -> Unit
) {
    // C-036 fix 1: the arming wait runs in this scope (Main) so the
    // ActivityResult callback never blocks; the pending consent is
    // completed only after the service signals it is armed.
    private val launcherScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // C-028: single-flight pending re-consent (one plan step at a time;
    // the engine asks for at most one fresh consent per capture step).
    @Volatile
    private var pendingReconsent: CompletableDeferred<Boolean>? = null

    private val launcher: ActivityResultLauncher<Intent> =
        activity.registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val granted = result.resultCode == Activity.RESULT_OK && result.data != null
            if (granted) {
                CaptureSessionResult.resultCode = result.resultCode
                CaptureSessionResult.resultData = result.data
            }
            // onResult FIRST: the caller's handler re-arms the service
            // (MusaCaptureService.start) on grant.
            onResult(granted)
            // C-036 fix 1 (Gemini final Round 3 verdict — RACE): do NOT
            // complete pendingReconsent here. start() above only ENQUEUES
            // the service start (startForegroundService is async); if the
            // plan wakes now and retries captureFrame() immediately, it
            // runs before onStartCommand arms capture and fails at once
            // with null. Instead, capture the deferred and complete it
            // only after the service signals ARMED (bounded wait, no
            // fixed delay — see MusaCaptureService.awaitArmed). A denial
            // completes immediately with false: nothing to arm.
            val deferred = pendingReconsent
            pendingReconsent = null
            if (deferred == null) return@registerForActivityResult
            if (!granted) {
                deferred.complete(false)
                return@registerForActivityResult
            }
            launcherScope.launch {
                // C-043: race-free by retention — completeArming()
                // keeps the completed deferred in the field, so this
                // read cannot miss a fast onStartCommand any more.
                val armed = MusaCaptureService.awaitArmed()
                deferred.complete(armed)
            }
        }

    init {
        // C-043 — destroy hang, closed at the source: if the Activity
        // is destroyed while the system dialog is up (rotation, memory
        // pressure on MagicOS), the ActivityResult callback never fires
        // and launcherScope dies without completing pendingReconsent.
        // onDestroy therefore completes any pending re-consent with
        // false (a denial FOR THIS PLAN — the grant itself still lands
        // via onResult for a later plan) and cancels launcherScope, so
        // awaitFreshConsent() returns in 0 ms instead of hanging until
        // the 30 s timeout. The observer is removed here because the
        // Activity is gone; the launcher itself is never reused after
        // its Activity is destroyed.
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                val deferred = pendingReconsent
                pendingReconsent = null
                if (deferred != null && !deferred.isCompleted) deferred.complete(false)
                launcherScope.cancel()
                activity.lifecycle.removeObserver(this)
            }
        })
    }

    /** Shows the system screen-capture dialog. Must be called from the Activity (Main thread). */
    fun requestCapturePermission(context: Context) {
        val manager =
            context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        launcher.launch(manager.createScreenCaptureIntent())
    }

    /**
     * C-028: suspending re-consent for one capture step. Shows the system
     * dialog (Activity only — never from a service or the engine) and
     * suspends until the owner answers. Returns true only on grant; the
     * caller's onResult must have re-armed the service by then.
     * Awaiting while another re-consent is pending replaces it — the
     * engine never issues two in parallel, so this is a guard, not a queue.
     *
     * C-036 fix 1: the launch runs inside withContext(Dispatchers.Main)
     * (ActivityResultLauncher.launch must be called on the Main thread),
     * and the returned value is true only after the service's ARMING
     * SIGNAL fires — i.e. after onStartCommand actually armed capture —
     * so the caller's retry can no longer outrun the service start.
     * The wait is bounded (ARMING_TIMEOUT_MS); on timeout this returns
     * false (fails closed) instead of hanging the plan.
     */
    suspend fun awaitFreshConsent(context: Context): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingReconsent = deferred
        withContext(Dispatchers.Main) {
            val manager =
                context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            launcher.launch(manager.createScreenCaptureIntent())
        }
        // C-041 (Gemini final Round 4 verdict, parent-verified): the
        // bare deferred.await() below used to hang forever when the
        // Activity was destroyed while the system dialog was up
        // (launcherScope dies without completing the deferred). The
        // wait is now bounded and fails closed (false) on timeout.
        // C-043: the bound moves from 6 s to 30 s — a human answering
        // the Android 14 "Entire screen" picker needs more than 6 s,
        // and the up-to-500 ms service arming rides inside the same
        // bound. Trade-off (unchanged, only the number moves): an
        // owner answering after 30 s counts as a denial FOR THIS PLAN
        // — the grant itself still lands via onResult and stays
        // available for a later plan. The destroy hang itself is now
        // closed at the source as well: the launcher's lifecycle
        // observer completes the pending consent with false in
        // onDestroy (0 ms), so the 30 s timeout is only the backstop
        // for a dialog the owner simply never answers.
        return try {
            withTimeoutOrNull(AWAIT_FRESH_CONSENT_TIMEOUT_MS) { deferred.await() } ?: false
        } catch (e: Exception) {
            false
        } finally {
            if (pendingReconsent === deferred) pendingReconsent = null
        }
    }

    companion object {
        /**
         * C-041: bound on waiting for the owner's answer to the system
         * capture dialog in awaitFreshConsent(). Gemini's verdict value
         * was 6_000 ms; C-043 raises it to 30_000 ms — a human needs
         * more than 6 s to read and answer the Android 14 "Entire
         * screen" picker, and the service arming (up to 500 ms) rides
         * inside the same bound. See the trade-off note on
         * awaitFreshConsent (late answer = denial for THIS plan only).
         */
        const val AWAIT_FRESH_CONSENT_TIMEOUT_MS = 30_000L
    }
}

/**
 * C-028: builds the per-step consent gate for a plan run. The gate's
 * requester shows the system dialog through [launcher] (Activity only)
 * and returns true only after a grant; the launcher's onResult handler
 * (set up by the caller, see the C-018 step 2 example) must call
 * MusaCaptureService.start(context) on grant so the token is re-armed
 * before the engine retries the frame. Pass the gate to
 * ExecutionEngine(..., captureConsentGate = gate). The caller must call
 * gate.resetForPlan() — ExecutionEngine.run() already does this — at the
 * start of each plan so the 3-request budget is fresh.
 */
fun createCaptureConsentGate(
    launcher: CapturePermissionLauncher,
    context: Context,
    maxConsentRequestsPerPlan: Int = CaptureConsentGate.DEFAULT_MAX_CONSENT_REQUESTS_PER_PLAN
): CaptureConsentGate =
    CaptureConsentGate(
        requester = CaptureConsentRequester { launcher.awaitFreshConsent(context) },
        maxConsentRequestsPerPlan = maxConsentRequestsPerPlan
    )

/**
 * C-036: builds the Activity-side held-session provider for a plan run.
 * The provider asks the owner for the plan's ONE consent through the
 * UNCHANGED gate (Gemini's final Round 3 verdict approved
 * CaptureConsentGate.kt as-is — ensureFreshGrant returns READY when a
 * session is already live), mints the MediaProjection ONCE from the
 * granted result, and holds it in [holder] until the engine closes it
 * in finally. The caller keeps the launcher's onResult re-arming the
 * service (MusaCaptureService.start) on grant — the arming signal the
 * launcher waits for (C-036 fix 1) is produced by that start.
 * Pass the provider to ExecutionEngine(..., captureSessionProvider =
 * provider). Without a provider the engine keeps the legacy on-demand
 * behaviour (service.captureFrame() + per-step gate). The launcher is
 * NOT passed here: it already lives inside the gate (built by
 * createCaptureConsentGate), and the gate is what asks for the plan's
 * one consent.
 */
fun createCaptureSessionProvider(
    context: Context,
    gate: CaptureConsentGate,
    holder: CaptureSessionHolder = CaptureSessionHolder()
): CaptureSessionProvider {
    // C-041 (P0 fix): creating a provider makes it the session owner.
    // From here on MusaCaptureService.start() runs beginCaptureForeground()
    // ONLY and never arms the legacy seam, so the plan's one grant
    // reaches mintSession() unconsumed. Without this flag the onResult
    // handler's start() would consume the grant first and every
    // openSession() would fail with SecurityException.
    MusaCaptureService.markSessionProviderOwned()
    return ActivityCaptureSessionProvider(context, gate, holder)
}

/**
 * C-036 — Activity-side held-session provider. Owns the mint-once /
 * hold-for-the-plan side of CaptureSession: it never mints twice from
 * one grant (the holder returns the live session on a second acquire),
 * and it never hands the engine a dead session (a failed mint returns
 * null — fails closed — and the engine reports CAPTURE_STOPPED).
 *
 * Minting happens on the calling thread (the engine's Default
 * dispatcher): getMediaProjection() is a fast binder call, no I/O
 * wait. The MediaProjection.Callback is registered at mint time so a
 * system stop closes the session through the holder immediately.
 */
class ActivityCaptureSessionProvider(
    private val context: Context,
    private val gate: CaptureConsentGate,
    private val holder: CaptureSessionHolder = CaptureSessionHolder()
) : CaptureSessionProvider {

    /**
     * C-041: reason key for the last openSession() failure (see the
     * interface). Reset at the start of every openSession() attempt.
     */
    @Volatile
    override var lastOpenFailureReason: String? = null
        private set

    override suspend fun openSession(expectedCaptures: Int): CaptureSession? {
        lastOpenFailureReason = null
        holder.current()?.let { return it }
        // The plan's ONE consent, through the unchanged gate. When a
        // session is already live the gate returns READY with no dialog;
        // otherwise it asks once (and, on denial, the engine below
        // reports CAPTURE_STOPPED — no retry, no second dialog).
        val decision = gate.ensureFreshGrant { holder.isLive() }
        if (decision != ConsentDecision.CONSENT_GRANTED && decision != ConsentDecision.READY) {
            lastOpenFailureReason = "denied"
            gate.noteNotGranted()
            return null
        }
        if (!CaptureSessionResult.isGranted()) {
            lastOpenFailureReason = "denied"
            gate.noteNotGranted()
            return null
        }
        // C-041 guard 1 (P0): if the legacy seam already holds this
        // grant (isCapturing() == true), minting would throw
        // SecurityException on a consumed result — refuse to mint and
        // fail closed instead of throwing. In provider-owned mode this
        // never happens (start() never arms the seam); the guard exists
        // so a mis-wired caller cannot silently reintroduce the P0.
        if (MusaAccessibilityService.instance?.isCapturing() == true) {
            lastOpenFailureReason = "grant-consumed"
            gate.noteNotGranted()
            return null
        }
        // C-041 guard 2 (P0, Android 14 prerequisite): getMediaProjection()
        // requires an ACTIVE mediaProjection foreground service before
        // it is called. Raise it foreground-only (the grant is NOT
        // consumed by this) and wait for the arming signal; if the
        // service cannot be raised, fail closed without minting.
        if (!MusaCaptureService.startForegroundOnlyAndAwaitArmed(context)) {
            lastOpenFailureReason = "foreground-missing"
            gate.noteNotGranted()
            return null
        }
        val session = holder.acquire { mintSession() }
        if (session == null) {
            lastOpenFailureReason = "denied-or-failed"
            gate.noteNotGranted()
        } else {
            gate.noteGranted()
        }
        return session
    }

    override fun currentSession(): CaptureSession? = holder.current()

    /**
     * C-036 fix 2 chain: closing drops the session and stops the
     * foreground service through MusaCaptureService.stop(), which uses
     * context.stopService() — safe from the background (no
     * startService call, no IllegalStateException). The service's
     * onDestroy() disarms the legacy seam and clears the spent grant.
     * No-op when no session is held.
     */
    override fun closeSession(reason: CaptureSessionCloseReason) {
        val hadSession = holder.release(reason)
        if (hadSession) {
            CaptureSessionResult.clear()
            MusaCaptureService.stop(context)
        }
    }

    /**
     * Mints ONE MediaProjection from the granted result and wraps it in
     * a CaptureSession. Returns null on any failure (no grant, manager
     * unavailable, mint threw SecurityException on a stale result) —
     * the holder treats null as "fails closed". The permission result
     * is used for exactly ONE getMediaProjection() call per grant.
     * C-041: the session's single VirtualDisplay + ImageReader are
     * opened here (CaptureSession.open()) right after minting; when
     * open() fails the half-open session is closed (projection stopped,
     * nothing half-held) and null is returned — the holder never stores
     * a session whose frame source is dead.
     */
    private fun mintSession(): CaptureSession? {
        val resultData = CaptureSessionResult.resultData ?: return null
        val manager =
            context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection: MediaProjection = try {
            manager.getMediaProjection(CaptureSessionResult.resultCode, resultData)
        } catch (e: Exception) {
            null
        } ?: return null
        val mainHandler = Handler(Looper.getMainLooper())
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                // The system stopped the projection (revoke / our own
                // stop): drop the session so no frame is attempted on it.
                holder.release(CaptureSessionCloseReason.SYSTEM_STOPPED)
                gate.noteNotGranted()
            }
        }
        projection.registerCallback(callback, mainHandler)
        val frameSource = VirtualDisplayFrameSource(projection, context, handler = mainHandler)
        val session = CaptureSession(
            projection = AndroidHeldProjection(projection),
            frameSource = frameSource,
            onClosed = { _ ->
                try {
                    projection.unregisterCallback(callback)
                } catch (e: Exception) {
                    // Best-effort unregister.
                }
            }
        )
        if (!session.open()) {
            session.close(CaptureSessionCloseReason.SESSION_FAILED)
            return null
        }
        return session
    }
}

/**
 * C-041 — which half of MusaCaptureService a start() call may run.
 * The permission result is single-use: exactly one of these may
 * consume it per grant. FOREGROUND_ONLY raises the foreground service
 * (the Android 14 prerequisite for getMediaProjection()) and touches
 * NOTHING else, so the grant stays whole for mintSession(); LEGACY_ARM
 * hands the result to the on-demand seam (service.startCapture), whose
 * first captureFrame() mints from it. Pure decision, unit-tested in
 * CaptureServiceStartPolicyTest.
 */
enum class CaptureServiceStartMode {
    /** Foreground service only; the grant is NOT consumed. */
    FOREGROUND_ONLY,

    /** Arm the legacy on-demand seam; its first frame mints the grant. */
    LEGACY_ARM
}

/**
 * C-041 — the P0 decision (Gemini final Round 4 verdict, parent-
 * verified): when a CaptureSessionProvider owns the session, the
 * service must run foreground-only; otherwise (no provider wired)
 * the legacy arm is the behaviour. Pure function, unit-tested.
 */
fun resolveCaptureServiceStartMode(sessionProviderOwnsCapture: Boolean): CaptureServiceStartMode =
    if (sessionProviderOwnsCapture) CaptureServiceStartMode.FOREGROUND_ONLY
    else CaptureServiceStartMode.LEGACY_ARM

/**
 * Foreground service that ARMS on-demand MediaProjection capture. The
 * service itself holds no live capture resources — it hands the permission
 * result to the C-011 capture seam (MusaAccessibilityService.startCapture),
 * which acquires the MediaProjection + VirtualDisplay + ImageReader per
 * frame and releases them IMMEDIATELY after the frame is grabbed (never
 * held across steps, Gemini Round 1). The service stays alive while armed
 * so the owner sees the persistent notification; stop() disarms capture.
 * C-041: that paragraph describes LEGACY mode only (no session provider).
 * In provider-owned mode the service runs FOREGROUND-ONLY
 * (ACTION_START_FOREGROUND_ONLY): it raises the mediaProjection
 * foreground service — the Android 14 prerequisite for
 * getMediaProjection() — and never calls startCapture(), so the plan's
 * one grant reaches the provider's mintSession() unconsumed. See
 * resolveCaptureServiceStartMode() and the session-owner flag.
 */
class MusaCaptureService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 4201
        private const val CHANNEL_ID = "musa_capture"
        const val ACTION_START = "com.musa.ai.control.CAPTURE_START"
        const val ACTION_STOP = "com.musa.ai.control.CAPTURE_STOP"
        const val ACTION_CAPTURE_ONCE = "com.musa.ai.control.CAPTURE_ONCE"

        /**
         * C-041 — foreground-only start: raises the mediaProjection
         * foreground service and NOTHING else (no startCapture, no
         * consumption of the permission result). This is the action
         * start() sends when a CaptureSessionProvider owns the session.
         */
        const val ACTION_START_FOREGROUND_ONLY = "com.musa.ai.control.CAPTURE_START_FOREGROUND_ONLY"

        /**
         * C-041 — THE SESSION-OWNER FLAG (P0 fix). True once a
         * CaptureSessionProvider has been created (see
         * createCaptureSessionProvider): the provider owns the plan's
         * one grant, so the service must never arm the legacy seam for
         * it. False = no provider wired, legacy on-demand behaviour.
         * Set only by markSessionProviderOwned() / clearSessionProvider
         * -Ownership(); read only through resolveCaptureServiceStartMode().
         */
        @Volatile
        var sessionProviderOwnsCapture: Boolean = false
            private set

        /**
         * C-041: marks the session provider as the owner of the plan's
         * grant (called by createCaptureSessionProvider). From here on,
         * start() runs foreground-only.
         */
        fun markSessionProviderOwned() {
            sessionProviderOwnsCapture = true
        }

        /**
         * C-041: clears provider ownership (teardown / tests / a return
         * to legacy-only capture). After this, start() arms the legacy
         * seam again. Only call when no session is live.
         */
        fun clearSessionProviderOwnership() {
            sessionProviderOwnsCapture = false
        }

        /**
         * C-036 fix 1 — ARMING SIGNAL. Bounded wait for the service to
         * actually arm capture after start() (no fixed delay anywhere):
         * start() prepares a fresh deferred BEFORE enqueueing the
         * service start; startCaptureSession() completes it with the
         * arming result once startCapture() has returned; awaitArmed()
         * suspends on it with a timeout and fails closed (false) when
         * the signal never arrives (service never started, start() was
         * never called by the onResult handler, or the timeout hit).
         * Guarded by armingLock: completeArming() completes at most
         * once, and a second onStartCommand for a coalesced start is
         * a no-op on the already-completed signal.
         *
         * C-043 — LOST-WAKEUP FIX: completeArming() used to zero the
         * field (armingDeferred = null) the instant it completed, so
         * a waiter that read the field a moment later saw null and
         * returned false even though the service had armed fine —
         * a fast onStartCommand outrunning the launcher's async
         * block. The completed deferred is now KEPT in the field:
         * a late reader awaits an already-completed signal and gets
         * its true value at once. Only prepareArmingSignal()
         * replaces it, at the next start — so a stale completed
         * signal can never be read by a waiter of the current start,
         * and a waiter that never started at all must not call
         * awaitArmed() (see its contract below). The primary path
         * no longer reads the field at all: startForegroundOnly()
         * returns the deferred it prepared, and
         * startForegroundOnlyAndAwaitArmed() awaits THAT reference.
         *
         * F-2 (2026-12-06) — DOUBLE-START RACE (Gemini Round 6 Q2,
         * parent-verified): prepareArmingSignal() used to create a
         * fresh deferred and overwrite the field unconditionally, so
         * a second start() while the first was still pending orphaned
         * D1 (its waiter died after 5 s with a false negative) and
         * Intent 1's onStartCommand could complete D2 early, before
         * Intent 2 ran. Fixed by coalescing (option 1 — the simpler
         * fix: no Intent extra, no sequence map, no new lifecycle):
         * prepareArmingSignal(mode) returns the pending deferred
         * itself when one is still incomplete FOR THE SAME MODE, so
         * both starts share one arming event and a single
         * completeArming() satisfies both waiters; a fresh signal is
         * created only after the previous one completed (the
         * next-start replacement the existing test proves) or when
         * the mode changes — in which case the superseded pending
         * signal is completed with false at once (fails closed,
         * never orphaned for 5 s). A mode change mid-flight only
         * happens if provider ownership flips between two starts,
         * which no grant flow does; the fail-closed replacement
         * keeps that corner from hanging either waiter.
         */
        const val ARMING_TIMEOUT_MS = 5_000L

        private val armingLock = Any()
        private var armingDeferred: CompletableDeferred<Boolean>? = null

        /**
         * F-2: the start mode the pending [armingDeferred] belongs to.
         * Coalescing is per-mode: a second start in the same mode
         * shares the pending signal, a start in the other mode
         * supersedes it (see prepareArmingSignal).
         */
        private var armingMode: CaptureServiceStartMode? = null

        /**
         * Prepares the arming signal for a start in [mode]; call BEFORE
         * starting the service.
         *
         * F-2 (coalescing): when a signal for the same mode is still
         * pending (not completed), the SAME deferred is returned — the
         * second start shares the first start's arming event instead
         * of orphaning its waiter. A fresh deferred is created only
         * when there is no pending signal, when the pending one already
         * completed, or when [mode] differs from the pending signal's
         * mode; in the mode-change case the superseded pending signal
         * is completed with false immediately so its waiter fails
         * closed at once instead of timing out after ARMING_TIMEOUT_MS.
         */
        fun prepareArmingSignal(
            mode: CaptureServiceStartMode = CaptureServiceStartMode.LEGACY_ARM
        ): CompletableDeferred<Boolean> = synchronized(armingLock) {
            val current = armingDeferred
            if (current != null && !current.isCompleted && armingMode == mode) {
                return@synchronized current
            }
            if (current != null && !current.isCompleted) {
                current.complete(false)
            }
            CompletableDeferred<Boolean>().also {
                armingDeferred = it
                armingMode = mode
            }
        }

        /**
         * Completes the pending arming signal (no-op when none is pending).
         * C-043: the completed deferred is deliberately KEPT in the field
         * (not zeroed) so a waiter that reads it after a fast
         * onStartCommand still gets the arming result instead of a lost
         * wakeup; the next prepareArmingSignal() replaces it.
         * F-2: there is only ONE pending signal at a time (same-mode
         * starts coalesce onto it), so one completion satisfies every
         * waiter of the current start, and a second onStartCommand for
         * the coalesced start is a no-op on the completed signal.
         */
        fun completeArming(armed: Boolean) {
            val deferred = synchronized(armingLock) { armingDeferred } ?: return
            if (!deferred.isCompleted) deferred.complete(armed)
        }

        /**
         * Suspends until the service signals capture armed (or the
         * timeout expires). Returns false when no signal is pending at
         * all — the caller then fails closed instead of waiting forever.
         *
         * C-043 contract: call this ONLY after a start() in the same
         * grant flow (both call sites do — the launcher's onResult
         * handler starts the service before this is awaited, and the
         * provider uses startForegroundOnlyAndAwaitArmed, which awaits
         * the returned deferred directly). Because completeArming()
         * keeps the completed signal, a fast onStartCommand can no
         * longer lose the wakeup; because prepareArmingSignal()
         * replaces a completed signal at the next start (and coalesces
         * onto a still-pending one for the same mode), the completed
         * signal this reads is always the current start's.
         */
        suspend fun awaitArmed(timeoutMs: Long = ARMING_TIMEOUT_MS): Boolean {
            val deferred = synchronized(armingLock) { armingDeferred } ?: return false
            return try {
                withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
            } catch (e: Exception) {
                false
            }
        }

        /**
         * Starts the foreground capture service (no-op when not granted).
         * Prepares the arming signal FIRST so a waiter (the launcher's
         * awaitFreshConsent, C-036 fix 1) never misses the completion
         * that onStartCommand produces.
         *
         * C-041 (P0 fix): this is the ONE entry point the launcher's
         * onResult handler calls, and it branches on the session-owner
         * flag — provider-owned -> startForegroundOnly() (the grant is
         * NOT consumed, mintSession() mints it once); no provider ->
         * the legacy arm (startCaptureSession). Callers never choose
         * the branch themselves, so a mis-wired caller cannot
         * reintroduce the double consumption.
         *
         * C-043: returns the arming signal the chosen branch prepared
         * (an already-completed false deferred when no grant is held,
         * so the return is never null and always awaitable). Callers
         * that need to wait for arming should await the returned
         * deferred instead of re-reading the field via awaitArmed().
         * Existing callers that ignore the return keep compiling.
         */
        fun start(context: Context): CompletableDeferred<Boolean> {
            if (!CaptureSessionResult.isGranted()) return CompletableDeferred(false)
            return when (resolveCaptureServiceStartMode(sessionProviderOwnsCapture)) {
                CaptureServiceStartMode.FOREGROUND_ONLY -> startForegroundOnly(context)
                CaptureServiceStartMode.LEGACY_ARM -> startLegacy(context)
            }
        }

        /**
         * C-041: raises the mediaProjection foreground service WITHOUT
         * arming the legacy seam and WITHOUT consuming the permission
         * result. The service shows the persistent notification and
         * completes the arming signal with true once the foreground
         * state is up — the Android 14 prerequisite for
         * getMediaProjection(), which mintSession() then calls exactly
         * once. No-op when no grant is held.
         *
         * C-043: returns the arming signal prepared for this start
         * (an already-completed false deferred when no grant is held).
         * Await the returned reference directly — never re-read the
         * static field — so a fast onStartCommand cannot lose the
         * wakeup between the start and the wait.
         */
        fun startForegroundOnly(context: Context): CompletableDeferred<Boolean> {
            if (!CaptureSessionResult.isGranted()) return CompletableDeferred(false)
            val signal = prepareArmingSignal(CaptureServiceStartMode.FOREGROUND_ONLY)
            val intent = Intent(context, MusaCaptureService::class.java).apply {
                action = ACTION_START_FOREGROUND_ONLY
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            return signal
        }

        /**
         * C-041: raises the foreground service (foreground-only mode)
         * and suspends until its arming signal fires (or the timeout
         * expires). The provider calls this before minting so
         * getMediaProjection() is never attempted without an active
         * mediaProjection foreground service. Returns false when the
         * service could not be raised — the caller then fails closed
         * without minting.
         *
         * C-043: awaits the deferred returned by startForegroundOnly()
         * directly, not the static field — the lost-wakeup race is
         * closed on this path by construction.
         */
        suspend fun startForegroundOnlyAndAwaitArmed(
            context: Context,
            timeoutMs: Long = ARMING_TIMEOUT_MS
        ): Boolean {
            val signal = startForegroundOnly(context)
            return try {
                withTimeoutOrNull(timeoutMs) { signal.await() } ?: false
            } catch (e: Exception) {
                false
            }
        }

        /**
         * Legacy arm (pre-C-041 start() body, unchanged): starts the
         * service with ACTION_START, whose onStartCommand hands the
         * permission result to the on-demand seam (startCapture). Only
         * reachable when no session provider owns the grant.
         * C-043: returns the arming signal it prepared (an
         * already-completed false deferred when no grant is held),
         * like startForegroundOnly().
         */
        private fun startLegacy(context: Context): CompletableDeferred<Boolean> {
            if (!CaptureSessionResult.isGranted()) return CompletableDeferred(false)
            val signal = prepareArmingSignal(CaptureServiceStartMode.LEGACY_ARM)
            val intent = Intent(context, MusaCaptureService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            return signal
        }

        /**
         * One-shot capture + analysis with a fresh grant: starts the service,
         * which captures ONE frame, runs the registered analyser on it, then
         * disarms and stops itself. This is the preferred entry when a single
         * analysis is all that is needed — the "on-demand per analysis" path
         * (Gemini Round 1). The analyser's description is audit-logged by
         * length only (never the text).
         */
        fun captureOnce(context: Context) {
            if (!CaptureSessionResult.isGranted()) return
            val intent = Intent(context, MusaCaptureService::class.java).apply {
                action = ACTION_CAPTURE_ONCE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * Disarms on-demand capture and stops the service.
         *
         * C-036 fix 2 (Gemini final Round 3 verdict — BACKGROUND CRASH):
         * this used to send an ACTION_STOP intent via
         * context.startService(), which throws IllegalStateException on
         * Android 8+ when the app is in the background. It now uses
         * context.stopService(), which is safe from any thread and any
         * app state; onDestroy() closes the session (stopCaptureSession)
         * and completes any pending arming signal with false. Best
         * effort: stopping a service that is not running is a no-op.
         * Every stop path funnels here — engine finally via
         * CaptureSessionProvider.closeSession, and any direct caller.
         */
        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, MusaCaptureService::class.java))
            } catch (e: Exception) {
                // Best-effort stop: nothing to do if it cannot be stopped.
            }
        }
    }

    /**
     * C-036 fix 3: background scope for the one-shot capture. The
     * capture + analysis must never run on the Main thread (ANR risk);
     * this scope (Dispatchers.Default) runs it, and stopSelf() is
     * called only after it completes. Cancelled in onDestroy().
     */
    private val captureOnceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            // C-041 (P0 fix): foreground ONLY — the Android 14
            // prerequisite for getMediaProjection(). No startCapture(),
            // no consumption of the permission result: the grant stays
            // whole for the provider's mintSession(). The arming signal
            // completes with true once the foreground state is up, so
            // the provider's startForegroundOnlyAndAwaitArmed() resumes
            // only after the service is actually in the foreground.
            ACTION_START_FOREGROUND_ONLY -> {
                beginCaptureForeground()
                completeArming(true)
            }
            ACTION_START -> startCaptureSession()
            ACTION_CAPTURE_ONCE -> {
                // C-036 fix 3: startForeground FIRST, synchronously on
                // Main (prompt, inside the foreground-service timeout),
                // then the blocking capture + analysis on the background
                // scope. stopSelf() runs only AFTER the capture
                // completes — the service lifecycle order is preserved
                // (the service is NOT ended before the capture finishes).
                beginCaptureForeground()
                captureOnceScope.launch {
                    try {
                        captureOnceSession()
                    } finally {
                        stopSelf()
                    }
                }
            }
            // Defensive receiver only (C-036 fix 2): nothing sends
            // ACTION_STOP any more — stop() uses stopService() and
            // onDestroy() closes the session. Kept so a stray intent
            // still disarms instead of being ignored.
            ACTION_STOP -> {
                stopCaptureSession()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Puts the service in the foreground with the capture notification.
     * Called synchronously on the Main thread from onStartCommand, so
     * the foreground-service start timeout is met even when the work
     * itself moves to a background thread (C-036 fix 3).
     */
    private fun beginCaptureForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * Arms on-demand capture: hands the permission result to the C-011 seam
     * (startCapture), which stores it and creates NO live resources. The
     * service stays alive while armed so the persistent notification shows
     * the owner capture is available; each captureFrame() call acquires the
     * projection + VirtualDisplay + ImageReader and releases them
     * immediately after the frame is grabbed.
     *
     * C-036 fix 1: EVERY exit path completes the arming signal with the
     * actual arming result, so a waiter (awaitFreshConsent) resumes
     * only after arming really happened — or fails closed (false) when
     * arming could not happen at all.
     */
    private fun startCaptureSession() {
        beginCaptureForeground()
        val resultData = CaptureSessionResult.resultData ?: run {
            completeArming(false)
            stopSelf()
            return
        }
        val service = MusaAccessibilityService.instance ?: run {
            completeArming(false)
            stopSelf()
            return
        }
        val analyser = CaptureAnalyserRegistry.analyser
        val armed = service.startCapture(CaptureSessionResult.resultCode, resultData, analyser)
        completeArming(armed)
        if (!armed) stopSelf()
    }

    /**
     * One-shot analysis: captures ONE frame with the fresh permission result,
     * runs the registered analyser on it, then disarms. The projection,
     * VirtualDisplay and ImageReader are released immediately after the
     * frame is analysed (on-demand only, Gemini Round 1). The description
     * is audit-logged by length only — screen text is never logged.
     *
     * C-036 fix 3: this is now a suspend function whose BLOCKING part
     * (captureAndAnalyseOnce: frame wait up to 1500 ms + analyser work)
     * runs on Dispatchers.Default — never on the Main thread. The
     * foreground notification is already up (beginCaptureForeground ran
     * on Main before this was launched); stopSelf() is called by the
     * launching block AFTER this returns, never before.
     */
    private suspend fun captureOnceSession() {
        withContext(Dispatchers.Default) {
            val resultData = CaptureSessionResult.resultData ?: return@withContext
            val service = MusaAccessibilityService.instance ?: return@withContext
            val analyser = CaptureAnalyserRegistry.analyser
            val description = service.captureAndAnalyseOnce(
                CaptureSessionResult.resultCode, resultData, analyser
            )
            service.audit(
                "capture",
                "one-shot analysis finished",
                if (description == null) "unavailable" else "ok (${description.length} chars)"
            )
            CaptureSessionResult.clear()
        }
    }

    /** Disarms on-demand capture and forgets the permission result. */
    private fun stopCaptureSession() {
        MusaAccessibilityService.instance?.stopCapture()
        CaptureSessionResult.clear()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "قراءة الشاشة",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "تظهر أثناء قراءة موسى AI للشاشة لتنفيذ خطوة تحكم."
            }
            manager.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("موسى AI يقرأ الشاشة")
            .setContentText("جارٍ تنفيذ خطوة تحكم — أوقفها بزر الإيقاف الطارئ في أي وقت.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
    }

    override fun onDestroy() {
        // C-036 fix 3: cancel the background one-shot work first; a
        // capture already in flight finishes its blocking grab (the
        // latch wait is not cancellable) and its stopSelf() afterwards
        // is a harmless no-op on a destroyed service.
        captureOnceScope.cancel()
        // C-036 fix 1: never leave an arming waiter suspended forever
        // when the service dies before arming.
        completeArming(false)
        stopCaptureSession()
        super.onDestroy()
    }
}

/**
 * Holds the analyser the capture seam feeds frames to. The engine (C-016)
 * registers the OCR/vision analyser here before starting a plan that needs
 * the capture layer, and clears it when the plan ends.
 */
object CaptureAnalyserRegistry {
    @Volatile
    var analyser: MusaAccessibilityService.ScreenAnalyser? = null
}
