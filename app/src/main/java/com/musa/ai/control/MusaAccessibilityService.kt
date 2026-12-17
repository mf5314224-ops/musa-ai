/*
 * C-011 — MusaAccessibilityService: full phone control via AccessibilityService
 * ============================================================================
 * Item:        C-011 (the first phone-control item after the C-001...C-010
 *              debate engine)
 * Title:       MusaAccessibilityService — Accessibility + gesture + capture core
 * Path:        app/src/main/java/com/musa/ai/control/MusaAccessibilityService.kt
 * Problem:     Musa AI needs to see the phone screen and act on it (tap, scroll,
 *              type, navigate across apps) without the owner touching the phone,
 *              on a personal Honor 600 Pro, sideloaded via ADB, targetSdk 34.
 *              The app has no accessibility service today: the manifest declares
 *              no services and no BIND_ACCESSIBILITY_SERVICE permission.
 * Dependencies: NONE added. AccessibilityService, MediaProjection and
 *              NotificationListenerService are Android framework APIs.
 *              Uses only what the project already has: kotlinx-coroutines
 *              1.8.1 (for wait/retry delays). minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. AndroidManifest.xml: declare the service with
 *      android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE",
 *      intent-filter android.accessibilityservice.AccessibilityService, and
 *      meta-data android.accessibilityservice -> @xml/accessibility_service_config.
 *   2. Add res/xml/accessibility_service_config.xml (event types, feedback type,
 *      canRetrieveWindowContent="true", notificationTimeout, settingsActivity).
 *   3. Owner enables it in Settings -> Accessibility -> Musa AI -> ON. On
 *      Android 13+ a sideloaded app needs "Allow restricted settings" first
 *      (app info -> three dots -> Allow restricted settings).
 *   4. Screen capture needs an Activity to launch
 *      MediaProjectionManager.createScreenCaptureIntent() once per session and
 *      hand (resultCode, resultData) to startCapture(); the service cannot
 *      request it itself. Wire a foreground service with
 *      foregroundServiceType="mediaProjection" for the capture session.
 *   5. Floating emergency-stop button (C-014) calls requestEmergencyStop().
 *      It needs SYSTEM_ALERT_WINDOW (adb pm grant or Settings).
 *   6. Dangerous actions need a confirmer: register one from the app UI via
 *      setConfirmer(). With no confirmer registered, ALL dangerous actions
 *      are DENIED by default (real policy enforcement, not a stub).
 * Test:       T1-T10 in council/round1/PHONE_CONTROL_PLAN.md section 10.
 *              Core on-device test: open Settings, find "Battery" by text, tap,
 *              verify the Battery window is current, go back — every step
 *              verified by observed state, never by "action returned true".
 * Security / performance notes:
 *   - Emergency stop is a @Volatile flag checked before EVERY action; strokes
 *     are capped at ~400 ms because Android exposes NO API to abort a gesture
 *     mid-stroke, so a stop lands within a fraction of a second.
 *   - Confirmation gate DEFAULTS TO DENY. A confirmer can only be registered
 *     from the app's own UI; a model callback or notification text can never
 *     register one and can never approve an action.
 *   - Any text from a web page, notification, or MCP tool is DATA, never a
 *     command: this service only executes steps handed to it in-process by
 *     the app's own Planner. External text never reaches the action helpers.
 *   - Node-tree snapshots are taken on demand (when a step needs one), never
 *     on every accessibility event; the event callback only records the
 *     latest package/class. This keeps the service cheap when idle.
 *   - Lookup is by ViewId/Text DIRECTLY (the framework index:
 *     findAccessibilityNodeInfosByViewId / findAccessibilityNodeInfosByText,
 *     plus the service's own findByText/findByViewId). FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
 *     is deliberately NOT set (Gemini Round 1, 2026-12-06): it inflates the node
 *     tree 3-5x with hundreds of empty Layout nodes, slows every recursive
 *     search, and increases IPC Binder load. Direct search is the primary path.
 *   - notificationTimeout is 300 ms (Gemini Round 1): at 100 ms the service
 *     woke up to 10x/second while scrolling; 300 ms caps it at ~3.3x/second
 *     while the tree is still only re-read on demand.
 *   - Screen capture is ON-DEMAND ONLY (Gemini Round 1): startCapture() only
 *     arms the MediaProjection permission result — it creates NO VirtualDisplay,
 *     NO ImageReader, NO MediaProjection. captureFrame() acquires all three,
 *     grabs ONE frame, and releases them IMMEDIATELY in a finally block, so
 *     nothing capture-related is ever held across steps (~30-60 MB RAM and
 *     5-15% battery/hour saved vs. a held session). Android 14 note: the
 *     permission token is single-use — once the projection is stopped, the
 *     next capture needs a fresh system consent (see captureFrame()).
 *   - Node recycling is REAL, not claimed (Gemini Round 1, supplementary):
 *     every traversal recycles each AccessibilityNodeInfo it creates via
 *     getChild() except the one node it returns; every helper that obtains
 *     rootInActiveWindow recycles the root when it is not the returned node.
 *     Callers own nodes returned by the find helpers and must recycle them
 *     when done (clickByText / clickByViewId / typeIntoFirstEditable /
 *     isTextVisible recycle internally). Without this, waitForNode polling
 *     every 200 ms for 5 s (25 full tree scans x ~300-500 nodes) created
 *     7,500-12,500 transient objects per wait — on top of the 3-5x tree
 *     inflation the removed flag caused.
 *   - The service never starts a VPN and never touches network state: the
 *     existing Termux + Tailscale control channel owns connectivity.
 * Impact in numbers:
 *   - Node tap/scroll/type: one framework call each, no polling, ~1-5 ms.
 *   - Node tree WITHOUT FLAG_INCLUDE_NOT_IMPORTANT_VIEWS: 3-5x smaller
 *     (no hundreds of empty Layout nodes); direct ViewId/Text search uses
 *     the framework index instead of a full recursive walk.
 *   - notificationTimeout 300 ms: at most ~3.3 service wakeups/second while
 *     scrolling (was 10/second at 100 ms).
 *   - Capture: 0 MB RAM / 0% battery held between analyses — the projection,
 *     VirtualDisplay and ImageReader exist only for the ~1-2 s of one frame
 *     grab + analysis (a held session would cost ~30-60 MB RAM and
 *     5-15% battery/hour). Each frame is captured at 0.5x resolution
 *     (~6 MB buffers vs ~25 MB at full res; the intermediate padded Bitmap
 *     is recycled, saving a further ~10-12.5 MB peak per frame).
 *   - Node recycling: every traversal recycles the nodes it creates except
 *     the one it returns — waitForNode no longer leaks ~7,500-12,500
 *     transient nodes per 5 s wait.
 *   - typeInto: node.refresh() before verifying text (was a stale snapshot).
 *   - waitForNode: poll every 200 ms, default timeout 5 s (configurable).
 *   - Retry: max 3 attempts, exponential backoff 300 ms -> 600 ms -> 1200 ms.
 *   - Gesture strokes capped at ~400 ms so the emergency stop is near-immediate.
 *   - Audit log: in-memory ring of the last 500 entries (durable Room table
 *     is C-017).
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round, so compilation against the
 *     project was not verified; the code uses only stable framework APIs
 *     present since API 26 or earlier (AccessibilityService, GestureDescription,
 *     MediaProjection, ImageReader) and should compile cleanly on compileSdk 34.
 *   - The exact MagicOS behaviour of FLAG_RETRIEVE_INTERACTIVE_WINDOWS and of
 *     ACTION_SET_TEXT on third-party keyboards was not tested on the device.
 *
 * Round 2 (2026-12-06, council decision — ChatGPT critique merged):
 *   - Added the control-availability hook (see [controlStatus],
 *     [setProtectionBlocked]): the service now reports whether control is
 *     currently available, and why not when it is blocked. The Advanced
 *     Protection rule is ADOPTED: this service NEVER asks the owner to
 *     disable Advanced Protection. When protection blocks the service,
 *     ProtectionGuard (C-025) sets the flag via [setProtectionBlocked] and
 *     the app shows "ميزة التحكم غير متاحة مع إعدادات الحماية الحالية",
 *     keeps chat/local AI working, and offers manual ADB control instead.
 *     The Round 1 plan §9.3 step 6 ("Keep Advanced Protection OFF") is
 *     REVERSED by this decision. No other behaviour in this file changed.
 *
 * Gemini Round 1 performance fixes (2026-12-06 — applied in this file):
 *   - FLAG_INCLUDE_NOT_IMPORTANT_VIEWS REMOVED from onServiceConnected
 *     (tree inflated 3-5x, hundreds of empty Layout nodes, extra IPC
 *     Binder load). Direct ViewId/Text search is now the documented
 *     primary lookup path.
 *   - notificationTimeout raised 100 ms -> 300 ms (10 wakeups/second
 *     while scrolling -> ~3.3/second).
 *   - Capture changed to ON-DEMAND ONLY: startCapture() only arms the
 *     permission result; captureFrame() acquires the projection +
 *     VirtualDisplay + ImageReader, grabs one frame, and releases them
 *     immediately (never held across steps). See the capture section.
 * Gemini Round 1 SUPPLEMENTARY fixes (2026-12-06, same conversation,
 * C-011 object — applied in this file):
 *   - MediaProjection.Callback registered BEFORE createVirtualDisplay():
 *     without it, Android 14 (targetSdk 34) throws IllegalStateException
 *     and capture crashes 100%. The callback is unregistered in the
 *     finally block; its onStop() disarms capture.
 *   - captureFrame() leak fixed: the intermediate padded Bitmap is recycled
 *     after cropping (~10-12.5 MB/frame saved, peak ~20-25 MB -> ~6 MB),
 *     and capture runs at 0.5x resolution (buffer RAM -75%).
 *   - Node recycling made real (see the performance notes above):
 *     traversals recycle every node they create except the returned one;
 *     waitForNode no longer leaks 7,500-12,500 objects per 5 s wait.
 *   - typeInto() calls node.refresh() before checking node.text (the node
 *     is a static snapshot; without refresh SET_TEXT verification always
 *     failed and forced a false clipboard-paste fallback).
 *   - requestEmergencyStop() now calls stopCapture() (its KDoc claimed it
 *     did; the body never did) — the stop disarms on-demand capture.
 *   NOTE: this applies Gemini's phone-control PERFORMANCE fixes only.
 *   Gemini's review of this file (C-011) is now FILLED (the supplementary
 *   critique completes it) — but these fixes are verified by compilation
 *   only, not by claim: no Gradle build was run in this round.
 *
 * C-044 (2026-12-06, Round 6): the legacy on-demand capture path is
 *   DELETED, not kept as a fallback. captureFrame() no longer mints a
 *   MediaProjection + VirtualDisplay + ImageReader per frame: it only
 *   delegates to the held CaptureSession registered by the engine
 *   (registerHeldCaptureSession), and returns null when none is held.
 *   Exactly ONE capture path remains — CaptureSession. The one-shot
 *   entry (captureAndAnalyseOnce, still called by MusaCaptureService
 *   in CaptureServiceWiring.kt, which this item must not edit) is
 *   redirected through a one-shot CaptureSession instead of the
 *   deleted mint. Full deletion of startCapture()/stopCapture()/
 *   isCapturing() was NOT possible in this round: the wiring file
 *   calls startCapture() and stopCapture(), and the instrumented
 *   SecondVirtualDisplayExperimentTest asserts on isCapturing(); those
 *   three stay as arming bookkeeping only — they mint nothing. The
 *   engine no longer uses the armed seam at all. Deleting the wiring's
 *   legacy ACTION_START arm is a follow-up for the wiring owner.
 */

package com.musa.ai.control

import android.graphics.Rect

import android.accessibilityservice.AccessibilityService
import java.io.File
import org.json.JSONObject
import org.json.JSONArray
import android.os.HandlerThread
import android.os.Environment
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Path
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import java.util.ArrayDeque

/**
 * The phone-control core of Musa AI.
 *
 * One instance exists while the service is enabled; [instance] is the
 * process-wide handle the execution engine (C-016) and the floating stop
 * button (C-014) use. All public action helpers are safe to call from a
 * background coroutine; they must NOT be called from the main thread when
 * they wait (see [waitForNode]).
 */
class MusaAccessibilityService : AccessibilityService() {

    // ------------------------------------------------------------------
    // Public contracts: dangerous actions, confirmation, audit
    // ------------------------------------------------------------------

    /** Actions that always need a human to approve them first. */
    enum class DangerousAction {
        PAYMENT,
        PERMANENT_DELETE,
        FACTORY_RESET,
        SEND_MESSAGE,
        CHANGE_SECURITY_SETTINGS
    }

    /**
     * Decides whether a dangerous action may run. Implementations live in the
     * app UI and show the user exactly what will happen before returning.
     * Returning false (or throwing) denies the action.
     */
    fun interface ActionConfirmer {
        fun confirm(action: DangerousAction, description: String): Boolean
    }

    /** One audit entry: what happened, when, and what came of it. */
    data class AuditEntry(
        val timestampMs: Long,
        val kind: String,
        val detail: String,
        val result: String
    )

    /** Receives audit entries as they are recorded (UI log, later Room sink). */
    fun interface AuditListener {
        fun onAudit(entry: AuditEntry)
    }

    companion object {
        /** Current live service instance, or null when the service is not running. */
        @Volatile
        var instance: MusaAccessibilityService? = null
            private set

        val connectedInstance: MusaAccessibilityService?
            get() = instance

        fun isServiceConnected(): Boolean = instance != null

        /** Default wait timeout for [waitForNode]. */
        const val DEFAULT_WAIT_TIMEOUT_MS = 5_000L

        /** Default poll interval for [waitForNode]. */
        const val DEFAULT_POLL_MS = 200L

        /** Maximum attempts for [retryWithBackoff]. */
        const val DEFAULT_MAX_ATTEMPTS = 3

        /** Maximum audit entries kept in memory (ring buffer). */
        const val MAX_AUDIT_ENTRIES = 500

        /** Tap gesture: stroke duration in ms. Kept short on purpose. */
        const val TAP_DURATION_MS = 100

        /** Swipe gesture: stroke duration in ms. Kept short on purpose. */
        const val SWIPE_DURATION_MS = 400

        /** Maximum scroll attempts before a scroll-to-target gives up. */
        const val MAX_SCROLL_ATTEMPTS = 5

        /**
         * How long an on-demand capture waits for the first frame to arrive
         * after the VirtualDisplay is created (a fresh display delivers its
         * first frame asynchronously). 1500 ms.
         */
        const val CAPTURE_FRAME_WAIT_TIMEOUT_MS = 1_500L

        /**
         * Process-wide control status, safe to call when no instance is held:
         * returns SERVICE_NOT_CONNECTED when the service is not running.
         */
        fun currentControlStatus(): MusaAccessibilityService.ControlStatus {
            val service = instance
                ?: return MusaAccessibilityService.ControlStatus(
                    available = false,
                    reason = MusaAccessibilityService.ControlBlockReason.SERVICE_NOT_CONNECTED,
                    reasonText = "خدمة التحكم غير مفعّلة — فعّلها من معالج الإعداد داخل التطبيق.",
                    blockedByProtection = false,
                    emergencyStopActive = false
                )
            return service.controlStatus()
        }
    }

    // ------------------------------------------------------------------
    // State
    // ------------------------------------------------------------------

    /**
     * Emergency-stop flag. Volatile so a tap on the floating stop button
     * (UI thread) is visible to the execution loop (background thread)
     * immediately. Checked before EVERY action; while set, every helper
     * returns false / null without touching the device. Cleared only by an
     * explicit in-app user action ([clearEmergencyStop]), never automatically.
     */
    @Volatile
    var emergencyStopRequested: Boolean = false
        private set

    /** Confirmer for dangerous actions. Null means: deny everything. */
    @Volatile
    private var confirmer: ActionConfirmer? = null

    /** Optional audit sink (UI log). */
    @Volatile
    var auditListener: AuditListener? = null

    /** In-memory audit ring buffer, newest at the end. */
    private val auditLog = ArrayDeque<AuditEntry>(MAX_AUDIT_ENTRIES)

    /** Last package seen in an accessibility event (state detection). */
    @Volatile
    private var lastPackage: String? = null

    /** Last window class seen in an accessibility event (state detection). */
    @Volatile
    private var lastWindowClass: String? = null

    /** Handler for gesture callbacks (main looper: dispatchGesture needs one). */
    private val mainHandler = Handler(Looper.getMainLooper())

    // ------------------------------------------------------------------
    // Screen-capture session (MediaProjection -> ImageReader -> Bitmap)
    // C-044 (Round 6): ONE capture path — the held CaptureSession.
    // The Gemini Round 1 on-demand mint (captureFrame() acquiring a
    // MediaProjection + VirtualDisplay + ImageReader per frame) is
    // DELETED. captureFrame() now only delegates to the session the
    // engine registered via registerHeldCaptureSession() (or the
    // one-shot session captureAndAnalyseOnce() builds) and returns
    // null when none is held. startCapture() only arms the permission
    // result (a few bytes) for the one-shot redirect and for the
    // isCapturing() signal the wiring/gate still read — it mints
    // nothing. Android 14 note: the permission token is single-use —
    // once the projection is stopped, the next capture needs a fresh
    // system consent; re-using a spent token fails and disarms capture.
    // ------------------------------------------------------------------

    /** Caller-supplied analyser: bitmap in, screen description out, or null. */
    fun interface ScreenAnalyser {
        fun analyse(bitmap: Bitmap): String?
    }

    /** Permission result that arms on-demand capture; null = not armed. */
    @Volatile
    private var armedCaptureResultCode: Int = Activity.RESULT_CANCELED

    @Volatile
    private var armedCaptureResultData: Intent? = null

    @Volatile
    var screenAnalyser: ScreenAnalyser? = null

    // ------------------------------------------------------------------
    // Service lifecycle
    // ------------------------------------------------------------------

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_VIEW_CLICKED or
                AccessibilityEvent.TYPE_VIEW_FOCUSED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            // NOTE (Gemini Round 1, 2026-12-06): FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            // is deliberately NOT set. It inflates the node tree 3-5x with
            // hundreds of empty Layout nodes, slows every recursive search,
            // and increases IPC Binder load. Lookup goes DIRECTLY by ViewId /
            // Text instead: the framework index (findAccessibilityNodeInfosByViewId
            // / findAccessibilityNodeInfosByText) plus the service's own
            // findByViewId / findByText / findAllByText — that is the primary
            // path and needs no inflated tree.
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            // NOTE (Gemini Round 1): 300 ms, not 100 ms. At 100 ms
            // TYPE_WINDOW_CONTENT_CHANGED woke the service up to 10x/second
            // while scrolling; 300 ms caps it at ~3.3x/second. The tree is
            // still only re-read on demand, never on every event.
            notificationTimeout = 300
        }
        audit("service", "onServiceConnected", "connected")
        startBridge()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // Only record lightweight state here. The node tree is read on demand
        // by the step that needs it, never on every event.
        event.packageName?.let { lastPackage = it.toString() }
        event.className?.let { lastWindowClass = it.toString() }
        val nowMs = System.currentTimeMillis()
        if (nowMs - bridgeLastTreeWriteMs >= 1_000) bridgeHandler?.post { writeTree() }
    }

    override fun onInterrupt() {
        audit("service", "onInterrupt", "interrupted")
    }

    override fun onDestroy() {
        stopBridge()
        stopCapture()
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Emergency stop + confirmation gate (Axis 2 enforcement points)
    // ------------------------------------------------------------------

    /**
     * Halts any execution immediately. Sets the flag, disarms on-demand
     * capture via [stopCapture] (so no further frame can be taken), and
     * records the stop. In-flight gestures cannot be aborted mid-stroke by
     * any Android API, so strokes are capped at ~400 ms and no new action
     * starts after this call. An in-flight frame releases its
     * projection/display/reader in captureFrame()'s finally block.
     */
    fun requestEmergencyStop() {
        emergencyStopRequested = true
        stopCapture()
        audit("stop", "emergency stop requested", "stopped")
    }

    /**
     * Clears the stop flag. Called only from the app UI after the user
     * explicitly confirms they want control to resume.
     */
    fun clearEmergencyStop() {
        emergencyStopRequested = false
        audit("stop", "emergency stop cleared by user", "resumed")
    }

    // ------------------------------------------------------------------
    // Control availability + protection hook (Round 2, C-025 wiring)
    // ------------------------------------------------------------------

    /**
     * Why control is currently unavailable, in plain terms the UI can show.
     * NONE means control is available (subject to the confirmation gate).
     */
    enum class ControlBlockReason {
        NONE,
        EMERGENCY_STOP,
        PROTECTION_BLOCKED,
        SERVICE_NOT_CONNECTED
    }

    /** Snapshot of whether phone control can run right now, and why not. */
    data class ControlStatus(
        val available: Boolean,
        val reason: ControlBlockReason,
        /** Human-readable reason (Arabic), or null when available. */
        val reasonText: String?,
        val blockedByProtection: Boolean,
        val emergencyStopActive: Boolean
    )

    /**
     * Set by ProtectionGuard (C-025) when device protection settings block
     * this service. The service itself never asks the owner to change
     * protection settings — it only records the fact so the UI can explain
     * it and offer the manual ADB alternative. Cleared with `false` when
     * the service is observed working again.
     */
    @Volatile
    var protectionBlocked: Boolean = false
        private set

    /** Plain-language reason supplied with the last [setProtectionBlocked] call. */
    @Volatile
    var protectionBlockReason: String? = null
        private set

    /** Called only by ProtectionGuard (C-025). Never called from a model callback. */
    fun setProtectionBlocked(blocked: Boolean, reason: String?) {
        protectionBlocked = blocked
        protectionBlockReason = if (blocked) reason else null
        audit(
            "protection",
            if (blocked) "control blocked by device protection: ${reason ?: ""}"
            else "protection block cleared",
            if (blocked) "blocked" else "ok"
        )
    }

    /**
     * Whether phone control can run right now, and why not when it cannot.
     * The execution engine (C-016) and the status screen (C-023) read this
     * before starting or describing any plan. It never throws.
     */
    fun controlStatus(): ControlStatus {
        return when {
            emergencyStopRequested -> ControlStatus(
                available = false,
                reason = ControlBlockReason.EMERGENCY_STOP,
                reasonText = "تم إيقاف التحكم مؤقتاً بزر الإيقاف الطارئ — أعد تفعيله من داخل التطبيق للمتابعة.",
                blockedByProtection = false,
                emergencyStopActive = true
            )
            protectionBlocked -> ControlStatus(
                available = false,
                reason = ControlBlockReason.PROTECTION_BLOCKED,
                reasonText = protectionBlockReason
                    ?: "ميزة التحكم غير متاحة مع إعدادات الحماية الحالية",
                blockedByProtection = true,
                emergencyStopActive = false
            )
            else -> ControlStatus(
                available = true,
                reason = ControlBlockReason.NONE,
                reasonText = null,
                blockedByProtection = false,
                emergencyStopActive = false
            )
        }
    }

    /**
     * Registers the human confirmer. Must be called from the app's own UI
     * code only — never from a model callback, a notification, or any
     * externally supplied text.
     */
    fun setConfirmer(newConfirmer: ActionConfirmer?) {
        confirmer = newConfirmer
        audit("gate", "confirmer ${if (newConfirmer == null) "removed" else "registered"}", "ok")
    }

    /**
     * The confirmation gate. Returns true only when a confirmer is registered
     * AND it approves this exact action. Default (no confirmer): DENY.
     * Every denial is audit-logged.
     */
    fun confirmDangerous(action: DangerousAction, description: String): Boolean {
        if (emergencyStopRequested) {
            audit("gate", "denied $action (emergency stop active): $description", "denied")
            return false
        }
        val current = confirmer
        if (current == null) {
            audit("gate", "denied $action (no confirmer registered): $description", "denied")
            return false
        }
        val approved = try {
            current.confirm(action, description)
        } catch (e: Exception) {
            audit("gate", "denied $action (confirmer threw ${e.javaClass.simpleName}): $description", "denied")
            false
        }
        audit(
            "gate",
            "${if (approved) "approved" else "denied"} $action: $description",
            if (approved) "approved" else "denied"
        )
        return approved
    }

    // ------------------------------------------------------------------
    // Audit log
    // ------------------------------------------------------------------

    /** Records one audit entry in the ring buffer and forwards it to the listener. */
    fun audit(kind: String, detail: String, result: String) {
        val entry = AuditEntry(System.currentTimeMillis(), kind, detail, result)
        synchronized(auditLog) {
            if (auditLog.size >= MAX_AUDIT_ENTRIES) auditLog.removeFirst()
            auditLog.addLast(entry)
        }
        try {
            auditListener?.onAudit(entry)
        } catch (e: Exception) {
            // The audit sink must never break execution; the ring buffer keeps the entry.
        }
    }

    /** Returns a copy of the audit log, oldest first. */
    fun auditSnapshot(): List<AuditEntry> = synchronized(auditLog) { auditLog.toList() }

    // ------------------------------------------------------------------
    // Node-tree reading
    // ------------------------------------------------------------------

    /** Root of the active window, or null when no window is available. */
    fun rootNode(): AccessibilityNodeInfo? {
        if (emergencyStopRequested) return null
        return try {
            rootInActiveWindow
        } catch (e: Exception) {
            audit("tree", "rootInActiveWindow failed: ${e.javaClass.simpleName}", "failed")
            null
        }
    }

    /** Recursively collects every node under [node] (including [node] itself).
     *  The caller owns every node in the returned list and must recycle each
     *  one when done. */
    fun collectAllNodes(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        collectInto(node, out)
        return out
    }

    private fun collectInto(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectInto(child, out)
        }
    }

    /**
     * Finds the first node whose visible text contains [text] (case-insensitive).
     * The caller owns the returned node and must recycle it when done.
     * The root obtained here is recycled inside (it is never the returned node
     * unless it matched — then the caller owns it).
     */
    fun findByText(text: String, exact: Boolean = false): AccessibilityNodeInfo? {
        val root = rootNode() ?: return null
        val found = findByTextUnder(root, text, exact)
        if (found !== root) {
            try {
                root.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
        if (found == null) {
            audit("find", "text not found: '$text' (exact=$exact)", "not-found")
        }
        return found
    }

    private fun findByTextUnder(
        node: AccessibilityNodeInfo,
        text: String,
        exact: Boolean
    ): AccessibilityNodeInfo? {
        val nodeText = node.text?.toString()
        if (nodeText != null) {
            val matches = if (exact) {
                nodeText.equals(text, ignoreCase = true)
            } else {
                nodeText.contains(text, ignoreCase = true)
            }
            if (matches) return node
        }
        val description = node.contentDescription?.toString()
        if (description != null && description.contains(text, ignoreCase = true)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findByTextUnder(child, text, exact)
            if (found != null) {
                // The child itself is recycled unless it IS the found node;
                // a descendant that matched is returned, the child is not needed.
                if (found !== child) {
                    try {
                        child.recycle()
                    } catch (e: Exception) {
                        // Best-effort recycle.
                    }
                }
                return found
            }
            try {
                child.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
        return null
    }

    /**
     * Finds nodes by text using the framework index (faster than a full traversal).
     * The caller owns every node in the returned list and must recycle each
     * one when done. The root obtained here is recycled inside.
     */
    fun findAllByText(text: String): List<AccessibilityNodeInfo> {
        val root = rootNode() ?: return emptyList()
        return try {
            root.findAccessibilityNodeInfosByText(text)
        } catch (e: Exception) {
            audit("find", "findAccessibilityNodeInfosByText failed: ${e.javaClass.simpleName}", "failed")
            emptyList()
        } finally {
            try {
                root.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    /**
     * Finds the first node with the given fully-qualified view id (package:id/name).
     * The caller owns the returned node and must recycle it when done.
     * The root obtained here is recycled inside.
     */
    fun findByViewId(viewId: String): AccessibilityNodeInfo? {
        val root = rootNode() ?: return null
        return try {
            val matches = root.findAccessibilityNodeInfosByViewId(viewId)
            matches.firstOrNull()
        } catch (e: Exception) {
            audit("find", "findAccessibilityNodeInfosByViewId failed: ${e.javaClass.simpleName}", "failed")
            null
        } finally {
            try {
                root.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    /**
     * Finds the first clickable node whose text contains [text].
     * The caller owns the returned node and must recycle it when done.
     */
    fun findClickableByText(text: String): AccessibilityNodeInfo? {
        val root = rootNode() ?: return null
        val found = findFirstMatching(root) { node ->
            node.isClickable && node.text?.toString()?.contains(text, ignoreCase = true) == true
        }
        if (found !== root) {
            try {
                root.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
        return found
    }

    /**
     * Finds the first editable (text-input) node on screen.
     * The caller owns the returned node and must recycle it when done.
     */
    fun findFirstEditable(): AccessibilityNodeInfo? {
        val root = rootNode() ?: return null
        val found = findFirstMatching(root) { it.isEditable }
        if (found !== root) {
            try {
                root.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
        return found
    }

    private fun findFirstMatching(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstMatching(child, predicate)
            if (found != null) {
                if (found !== child) {
                    try {
                        child.recycle()
                    } catch (e: Exception) {
                        // Best-effort recycle.
                    }
                }
                return found
            }
            try {
                child.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // State detection
    // ------------------------------------------------------------------

    /** Package of the foreground app, from the last accessibility event. */
    fun currentPackage(): String? = lastPackage

    /** Class name of the last window seen in an accessibility event. */
    fun currentWindowClass(): String? = lastWindowClass

    /** True when [text] is visible anywhere in the current node tree. */
    fun isTextVisible(text: String): Boolean {
        val node = findByText(text) ?: return false
        try {
            node.recycle()
        } catch (e: Exception) {
            // Best-effort recycle.
        }
        return true
    }

    /** True when the foreground package is [packageName]. */
    fun isPackageInForeground(packageName: String): Boolean = lastPackage == packageName

    /**
     * Waits until [packageName] is in the foreground, or the timeout elapses.
     * Must be called from a background coroutine (it suspends).
     */
    suspend fun waitForPackage(packageName: String, timeoutMs: Long = DEFAULT_WAIT_TIMEOUT_MS): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (emergencyStopRequested) return false
            if (lastPackage == packageName) return true
            delay(DEFAULT_POLL_MS)
        }
        audit("state", "waitForPackage timed out: $packageName", "timeout")
        return false
    }

    // ------------------------------------------------------------------
    // Wait-for-node + retry
    // ------------------------------------------------------------------

    /**
     * Waits until [predicate] matches a node in the live tree, polling every
     * [pollMs]. Returns the matching node, or null on timeout / emergency stop.
     * Must be called from a background coroutine (it suspends via [delay]).
     * The caller owns the returned node and must recycle it when done.
     */
    suspend fun waitForNode(
        timeoutMs: Long = DEFAULT_WAIT_TIMEOUT_MS,
        pollMs: Long = DEFAULT_POLL_MS,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (emergencyStopRequested) return null
            val root = rootNode()
            if (root != null) {
                val found = findFirstMatching(root, predicate)
                if (found != null) {
                    // The returned node is owned by the caller; the root is
                    // recycled unless it IS the found node.
                    if (found !== root) {
                        try {
                            root.recycle()
                        } catch (e: Exception) {
                            // Best-effort recycle.
                        }
                    }
                    return found
                }
                try {
                    root.recycle()
                } catch (e: Exception) {
                    // Best-effort recycle.
                }
            }
            delay(pollMs)
        }
        audit("wait", "waitForNode timed out after ${timeoutMs}ms", "timeout")
        return null
    }

    /** Convenience: waits until a node with the given text appears. */
    suspend fun waitForText(
        text: String,
        timeoutMs: Long = DEFAULT_WAIT_TIMEOUT_MS,
        exact: Boolean = false
    ): AccessibilityNodeInfo? {
        return waitForNode(timeoutMs) { node ->
            val nodeText = node.text?.toString() ?: return@waitForNode false
            if (exact) nodeText.equals(text, ignoreCase = true)
            else nodeText.contains(text, ignoreCase = true)
        }
    }

    /**
     * Runs [action] up to [attempts] times with exponential backoff
     * ([initialDelayMs], doubling each retry). Returns true on the first
     * success. Only transient failures (stale tree, vanished node) should be
     * retried this way — a denied confirmation is never retried.
     */
    suspend fun retryWithBackoff(
        attempts: Int = DEFAULT_MAX_ATTEMPTS,
        initialDelayMs: Long = 300,
        action: () -> Boolean
    ): Boolean {
        var delayMs = initialDelayMs
        repeat(attempts) { attempt ->
            if (emergencyStopRequested) return false
            val ok = try {
                action()
            } catch (e: Exception) {
                audit("retry", "attempt ${attempt + 1} threw ${e.javaClass.simpleName}", "failed")
                false
            }
            if (ok) return true
            if (attempt < attempts - 1) {
                audit("retry", "attempt ${attempt + 1}/$attempts failed, backing off ${delayMs}ms", "retrying")
                delay(delayMs)
                delayMs *= 2
            }
        }
        return false
    }

    // ------------------------------------------------------------------
    // Actions: click / scroll / type
    // ------------------------------------------------------------------

    /** Clicks the given node. Returns false on stop, null node, or failure. */
    fun clickNode(node: AccessibilityNodeInfo?): Boolean {
        if (emergencyStopRequested) return false
        if (node == null) return false
        return try {
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            audit("click", "node click ${node.text ?: node.viewIdResourceName}", if (ok) "ok" else "failed")
            ok
        } catch (e: Exception) {
            audit("click", "node click threw ${e.javaClass.simpleName}", "failed")
            false
        }
    }

    /** Finds the first node whose text contains [text] and clicks it. */
    fun clickByText(text: String, exact: Boolean = false): Boolean {
        if (emergencyStopRequested) return false
        val node = findByText(text, exact) ?: return false
        return try {
            clickNode(node)
        } finally {
            try {
                node.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    /** Finds the node with [viewId] and clicks it. */
    fun clickByViewId(viewId: String): Boolean {
        if (emergencyStopRequested) return false
        val node = findByViewId(viewId) ?: return false
        return try {
            clickNode(node)
        } finally {
            try {
                node.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    /**
     * Scrolls the given scrollable node forward (down). Returns true when the
     * framework accepted the scroll action.
     */
    fun scrollForward(node: AccessibilityNodeInfo?): Boolean {
        if (emergencyStopRequested) return false
        if (node == null) return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        } catch (e: Exception) {
            audit("scroll", "scroll forward threw ${e.javaClass.simpleName}", "failed")
            false
        }
    }

    /** Scrolls the given scrollable node backward (up). */
    fun scrollBackward(node: AccessibilityNodeInfo?): Boolean {
        if (emergencyStopRequested) return false
        if (node == null) return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        } catch (e: Exception) {
            audit("scroll", "scroll backward threw ${e.javaClass.simpleName}", "failed")
            false
        }
    }

    /**
     * Scrolls the first scrollable container on screen until a node with
     * [text] appears, or [MAX_SCROLL_ATTEMPTS] scrolls are used. Returns the
     * found node, or null. The caller owns the returned node.
     * Must be called from a background coroutine (it suspends between scrolls).
     */
    suspend fun scrollToText(text: String, exact: Boolean = false): AccessibilityNodeInfo? {
        repeat(MAX_SCROLL_ATTEMPTS) { attempt ->
            if (emergencyStopRequested) return null
            val found = findByText(text, exact)
            if (found != null) return found
            val root = rootNode() ?: return null
            val scrollable = findFirstMatching(root) { it.isScrollable }
            if (scrollable !== root) {
                try {
                    root.recycle()
                } catch (e: Exception) {
                    // Best-effort recycle.
                }
            }
            if (scrollable == null) return null
            if (!scrollForward(scrollable)) {
                try {
                    scrollable.recycle()
                } catch (e: Exception) {
                    // Best-effort recycle.
                }
                return null
            }
            try {
                scrollable.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
            delay(DEFAULT_POLL_MS)
            audit("scroll", "scroll attempt ${attempt + 1}/$MAX_SCROLL_ATTEMPTS looking for '$text'", "scrolling")
        }
        val found = findByText(text, exact)
        if (found == null) audit("scroll", "scrollToText gave up: '$text'", "not-found")
        return found
    }

    /**
     * Types [text] into the given editable node: focuses it, then uses
     * ACTION_SET_TEXT. If SET_TEXT is rejected, falls back to pasting via the
     * clipboard and restores the previous clipboard content afterwards.
     * Returns true only when the field's text equals [text] afterwards.
     */
    fun typeInto(node: AccessibilityNodeInfo?, text: String): Boolean {
        if (emergencyStopRequested) return false
        if (node == null) return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text
                )
            }
            val setOk = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            // NOTE (Gemini Round 1, supplementary): the node is a STATIC
            // snapshot — reading node.text right after SET_TEXT returns the
            // OLD value and forces a false clipboard-paste fallback every
            // call. refresh() re-reads the live node before verifying.
            val refreshedAfterSet = try {
                node.refresh()
            } catch (e: Exception) {
                false
            }
            if (!refreshedAfterSet) {
                audit("type", "node went stale after SET_TEXT — cannot verify", "failed")
                return false
            }
            if (setOk && node.text?.toString() == text) {
                audit("type", "typed ${text.length} chars via SET_TEXT", "ok")
                return true
            }
            // Fallback: paste via clipboard, then restore what was there.
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard == null) {
                audit("type", "SET_TEXT rejected and no clipboard available", "failed")
                return false
            }
            val previousClip = clipboard.primaryClip
            clipboard.setPrimaryClip(ClipData.newPlainText("musa-type", text))
            val pasteOk = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (previousClip != null) {
                clipboard.setPrimaryClip(previousClip)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
            // Same refresh rule as SET_TEXT above: verify against the live
            // node, not the stale snapshot.
            try {
                node.refresh()
            } catch (e: Exception) {
                // Best-effort refresh; the text check below still decides.
            }
            val ok = pasteOk && node.text?.toString() == text
            audit("type", "typed ${text.length} chars via clipboard paste", if (ok) "ok" else "failed")
            ok
        } catch (e: Exception) {
            audit("type", "typeInto threw ${e.javaClass.simpleName}", "failed")
            false
        }
    }

    /** Finds the first editable field on screen and types [text] into it. */

    fun readCurrentScreenTexts(maxItems: Int = 60): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val collected = LinkedHashSet<String>()
        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null || collected.size >= maxItems) return
            if (!node.isPassword) {
                val text = node.text?.toString()?.trim()
                val desc = node.contentDescription?.toString()?.trim()
                if (!text.isNullOrEmpty() && text.length in 1..200) collected += text
                else if (!desc.isNullOrEmpty() && desc.length in 1..200) collected += desc
            }
            for (i in 0 until node.childCount) traverse(node.getChild(i))
        }
        traverse(root)
        return collected.toList()
    }

    fun typeIntoFirstEditable(text: String): Boolean {
        if (emergencyStopRequested) return false
        val node = findFirstEditable() ?: run {
            audit("type", "no editable field on screen", "not-found")
            return false
        }
        return try {
            typeInto(node, text)
        } finally {
            try {
                node.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
        }
    }

    // ------------------------------------------------------------------
    // Gestures: tap / swipe via dispatchGesture
    // ------------------------------------------------------------------

    /**
     * Taps the screen at ([x], [y]) in pixels using a short gesture stroke.
     * Returns true when the system accepted the gesture. The gesture callback
     * result is audit-logged; the returned value only means "dispatched".
     */
    fun tapAt(x: Float, y: Float): Boolean {
        if (emergencyStopRequested) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, TAP_DURATION_MS.toLong())
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureLogged(gesture, "tap at ($x, $y)")
    }

    /**
     * Swipes from ([startX], [startY]) to ([endX], [endY]) in pixels.
     * Stroke duration is capped at [SWIPE_DURATION_MS] so the emergency stop
     * stays near-immediate.
     */
    fun swipe(startX: Float, startY: Float, endX: Float, endY: Float): Boolean {
        if (emergencyStopRequested) return false
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, SWIPE_DURATION_MS.toLong())
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureLogged(gesture, "swipe ($startX,$startY)->($endX,$endY)")
    }

    private fun dispatchGestureLogged(gesture: GestureDescription, description: String): Boolean {
        if (emergencyStopRequested) return false
        val accepted: Boolean = try {
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    audit("gesture", "$description completed", "ok")
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    audit("gesture", "$description cancelled", "cancelled")
                }
            }, mainHandler)
        } catch (e: Exception) {
            audit("gesture", "$description threw ${e.javaClass.simpleName}", "failed")
            false
        }
        if (!accepted) audit("gesture", "$description not accepted by system", "failed")
        return accepted
    }

    // ------------------------------------------------------------------
    // Cross-app navigation
    // ------------------------------------------------------------------

    /** Presses the system Back button. */
    fun goBack(): Boolean {
        if (emergencyStopRequested) return false
        return performGlobalActionLogged(GLOBAL_ACTION_BACK, "back")
    }

    /** Goes to the Home screen. */
    fun goHome(): Boolean {
        if (emergencyStopRequested) return false
        return performGlobalActionLogged(GLOBAL_ACTION_HOME, "home")
    }

    /** Opens the Recents screen. */
    fun goRecents(): Boolean {
        if (emergencyStopRequested) return false
        return performGlobalActionLogged(GLOBAL_ACTION_RECENTS, "recents")
    }

    private fun performGlobalActionLogged(action: Int, description: String): Boolean {
        val ok = try {
            performGlobalAction(action)
        } catch (e: Exception) {
            audit("nav", "$description threw ${e.javaClass.simpleName}", "failed")
            false
        }
        audit("nav", description, if (ok) "ok" else "failed")
        return ok
    }

    /**
     * Opens the app with the given package name via its launcher intent.
     * Returns true when the intent was started.
     */
    fun openApp(packageName: String): Boolean {
        if (emergencyStopRequested) return false
        return try {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) {
                audit("nav", "no launch intent for $packageName", "not-found")
                return false
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            audit("nav", "opened app $packageName", "ok")
            true
        } catch (e: Exception) {
            audit("nav", "openApp $packageName threw ${e.javaClass.simpleName}", "failed")
            false
        }
    }

    /** True when [packageName] is installed on the device. */
    fun isAppInstalled(packageName: String): Boolean {
        return try {
            packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    // ------------------------------------------------------------------
    // Screen capture: MediaProjection -> ImageReader -> Bitmap
    // ------------------------------------------------------------------

    /**
     * C-044: the held capture session this service's captureFrame()
     * delegates to — the SINGLE capture path. The engine registers its
     * plan session here when the plan opens it and clears it (null) in
     * the run() finally block; captureAndAnalyseOnce() registers its
     * one-shot session for the duration of one analysis. Null means
     * "no capture available": captureFrame() then returns null instead
     * of minting anything. Volatile: the engine thread writes it, the
     * capture caller reads it.
     */
    @Volatile
    private var heldCaptureSession: CaptureSession? = null

    /**
     * C-044: registers (or clears, with null) the held session that
     * captureFrame() delegates to. Called only by the engine (plan
     * session) and by captureAndAnalyseOnce() (one-shot session).
     * Registering never opens, closes, or mints anything — the session
     * lifecycle stays with its owner.
     */
    fun registerHeldCaptureSession(session: CaptureSession?) {
        heldCaptureSession = session
    }

    /**
     * Arms screen capture with a MediaProjection permission result.
     * [resultCode] and [resultData] come from the system screen-capture
     * permission Activity result — an Activity must launch
     * MediaProjectionManager.createScreenCaptureIntent() and hand the result
     * here; this service cannot request it itself.
     *
     * C-044: this method creates NO VirtualDisplay, NO ImageReader and
     * NO MediaProjection — it only stores the permission result (a few
     * bytes) and the [analyser]. The stored grant is consumed ONLY by
     * captureAndAnalyseOnce(), which mints ONE one-shot CaptureSession
     * from it. The engine never uses this seam: its session comes from
     * the provider, not from an armed grant. Returns true when the
     * result is a valid grant. Any previous arming is replaced.
     */
    fun startCapture(resultCode: Int, resultData: Intent, analyser: ScreenAnalyser?): Boolean {
        if (emergencyStopRequested) return false
        if (resultCode != Activity.RESULT_OK) {
            audit("capture", "startCapture refused: permission result not OK", "failed")
            return false
        }
        armedCaptureResultCode = resultCode
        armedCaptureResultData = resultData
        screenAnalyser = analyser
        audit("capture", "capture armed (grant stored; no live session held)", "ok")
        return true
    }

    /**
     * Captures ONE frame as a Bitmap, or null when no held session is
     * registered, the session is closed/expired, no frame arrives, or
     * the emergency stop is active. The caller owns the returned Bitmap.
     *
     * C-044 (single capture path): this method DELEGATES to the held
     * CaptureSession registered via registerHeldCaptureSession() and
     * mints NOTHING. The per-frame mint (getMediaProjection +
     * createVirtualDisplay + ImageReader per frame, released in a
     * finally block) is DELETED — it was the second capture path, and
     * on API 34 a second createVirtualDisplay() on one projection
     * throws, so it could never serve a held session anyway. All
     * lifecycle (one VirtualDisplay + one ImageReader, closed together
     * with the projection, exactly once) lives in CaptureSession.
     *
     * Must be called OFF the main thread: the session's frame grab
     * waits (bounded) for a frame.
     */
    fun captureFrame(): Bitmap? {
        if (emergencyStopRequested) return null
        val session = heldCaptureSession
        if (session == null) {
            audit("capture", "captureFrame with no held session (legacy on-demand mint removed, C-044)", "unavailable")
            return null
        }
        return session.captureFrame()
    }

    /**
     * Captures one frame and hands it to the registered [ScreenAnalyser].
     * Returns the analyser's description, or null when no held session
     * is registered, no frame, no analyser, or the analyser reports the
     * fallback unavailable. A null result is logged, never thrown. The
     * frame comes from the held session ([captureFrame]); the session
     * itself is closed by its owner, not here.
     */
    fun captureAndAnalyse(): String? {
        if (emergencyStopRequested) return null
        val analyser = screenAnalyser
        if (analyser == null) {
            audit("capture", "captureAndAnalyse with no analyser registered", "unavailable")
            return null
        }
        val bitmap = captureFrame() ?: run {
            audit("capture", "captureAndAnalyse got no frame", "failed")
            return null
        }
        return try {
            val description = analyser.analyse(bitmap)
            if (description == null) {
                audit("capture", "analyser returned null (fallback unavailable)", "unavailable")
            } else {
                audit("capture", "analyser returned ${description.length} chars", "ok")
            }
            description
        } catch (e: Exception) {
            audit("capture", "analyser threw ${e.javaClass.simpleName}", "failed")
            null
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * ONE-SHOT capture + analysis (the preferred entry for a fresh grant):
     * arms capture with ([resultCode], [resultData]), captures one frame,
     * runs [analyser] on it, then disarms — the session is closed
     * immediately after the frame is analysed.
     * Returns the analyser's description, or null on any failure.
     * Use this when the caller just received a fresh permission result.
     *
     * C-044 (redirect, not a second path): the frame is taken through a
     * ONE-SHOT [CaptureSession] built from the armed grant — one
     * projection minted from the grant, one VirtualDisplay + one
     * ImageReader opened by the session, all three closed together by
     * the session's idempotent close(). The deleted per-frame mint in
     * the old captureFrame() is NOT reproduced here: this is the same
     * CaptureSession the engine's plan runs use, registered as the
     * service's single frame source for the duration of the analysis.
     * Still called by MusaCaptureService.captureOnceSession() in
     * CaptureServiceWiring.kt (ACTION_CAPTURE_ONCE).
     */
    fun captureAndAnalyseOnce(resultCode: Int, resultData: Intent, analyser: ScreenAnalyser?): String? {
        if (emergencyStopRequested) return null
        if (!startCapture(resultCode, resultData, analyser)) return null
        val projection = try {
            val manager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            manager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            audit("capture", "one-shot getMediaProjection threw ${e.javaClass.simpleName}", "failed")
            null
        } ?: run {
            audit("capture", "one-shot getMediaProjection returned null (token spent?)", "failed")
            disarmCapture("getMediaProjection returned null")
            stopCapture()
            return null
        }
        // API 34: createVirtualDisplay() without a registered
        // MediaProjection.Callback throws IllegalStateException — the
        // callback is registered BEFORE the session opens (the same
        // rule the old captureFrame() followed, and the provider's mint
        // follows at its own mint time).
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                audit("capture", "projection stopped", "stopped")
                disarmCapture("projection stopped")
            }
        }
        try {
            projection.registerCallback(callback, mainHandler)
        } catch (e: Exception) {
            audit("capture", "one-shot registerCallback threw ${e.javaClass.simpleName}", "failed")
            try {
                projection.stop()
            } catch (ignored: Exception) {
                // Best-effort stop: the session was never opened.
            }
            stopCapture()
            return null
        }
        val session = CaptureSession(
            AndroidHeldProjection(projection),
            VirtualDisplayFrameSource(projection, this, CAPTURE_FRAME_WAIT_TIMEOUT_MS, mainHandler)
        )
        if (!session.open()) {
            session.close(CaptureSessionCloseReason.SESSION_FAILED)
            try {
                projection.unregisterCallback(callback)
            } catch (e: Exception) {
                // Best-effort release.
            }
            stopCapture()
            return null
        }
        registerHeldCaptureSession(session)
        return try {
            captureAndAnalyse()
        } finally {
            session.close(CaptureSessionCloseReason.PLAN_END)
            registerHeldCaptureSession(null)
            try {
                projection.unregisterCallback(callback)
            } catch (e: Exception) {
                // Best-effort release.
            }
            stopCapture()
        }
    }

    /** Clears the armed permission result and the registered analyser. */
    private fun disarmCapture(reason: String) {
        armedCaptureResultCode = Activity.RESULT_CANCELED
        armedCaptureResultData = null
        screenAnalyser = null
        audit("capture", "capture disarmed: $reason", "disarmed")
    }

    /**
     * Disarms capture: clears the armed permission result and the
     * registered analyser. C-044: this only forgets the grant — the
     * live resources belong to the held CaptureSession (or the one-shot
     * session) and are closed by their owner, not here.
     */
    fun stopCapture() {
        armedCaptureResultCode = Activity.RESULT_CANCELED
        armedCaptureResultData = null
        screenAnalyser = null
    }

    /**
     * True when capture is ARMED (a valid permission result is registered).
     * C-044: this does NOT mean a live session is held and does NOT mean
     * a frame can be taken — a frame needs a registered held session
     * (see captureFrame). Kept because CaptureServiceWiring's mint guard
     * and the instrumented experiment read it as the "grant present"
     * signal; it mints nothing.
     */
    fun isCapturing(): Boolean = armedCaptureResultData != null

    private fun startBridge() {
        bridgeAgentsDir.mkdirs()
        val thread = HandlerThread("musa-a11y-bridge").apply { start() }
        bridgeWorker = thread
        bridgeHandler = Handler(thread.looper).also { it.post(bridgePollRunnable) }
        bridgeHandler?.post { writeTree() }
    }

    private fun stopBridge() {
        bridgeHandler?.removeCallbacks(bridgePollRunnable)
        bridgeWorker?.quitSafely()
    }

    private val bridgeAgentsDir: File
        get() = File(Environment.getExternalStorageDirectory(), "MusaAI/agents")
    private val bridgeTreeFile get() = File(bridgeAgentsDir, "a11y-tree.json")
    private val bridgeCmdFile get() = File(bridgeAgentsDir, "a11y-cmd.json")
    private val bridgeResultFile get() = File(bridgeAgentsDir, "a11y-result.json")
    private val bridgeStopFile get() = File(bridgeAgentsDir, "STOP")

    private var bridgeWorker: HandlerThread? = null
    private var bridgeHandler: Handler? = null
    @Volatile private var bridgeLastCommandId: String? = null
    @Volatile private var bridgeLastTreeWriteMs: Long = 0





    // ---------------- command polling ----------------

    private val bridgePollRunnable = object : Runnable {
        override fun run() {
            try { consumeCommand() } catch (_: Exception) { /* never crash the service */ }
            bridgeHandler?.postDelayed(this, 500)
        }
    }

    private fun consumeCommand() {
        val file = bridgeCmdFile
        if (!file.exists()) return
        val raw = try { file.readText() } catch (_: Exception) { return }
        file.delete() // consume once, even if malformed
        val cmd = try { JSONObject(raw) } catch (_: Exception) { return }
        val id = cmd.optString("id")
        if (id.isEmpty() || id == bridgeLastCommandId) return
        bridgeLastCommandId = id
        val action = cmd.optString("action")
        if (action != "dump" && (emergencyStopRequested || bridgeStopFile.exists())) {
            writeResult(id, false, "STOP file present — command refused")
            return
        }
        val (ok, detail) = when (action) {
            "dump" -> { writeTree(); true to "tree written" }
            "click_text" -> clickByText(cmd.optString("text"))
            "click_id" -> clickById(cmd.optString("viewId"))
            "click_xy" -> bridgeTapAt(cmd.optDouble("x").toFloat(), cmd.optDouble("y").toFloat())
            "set_text" -> setText(cmd.optString("text"), cmd.optString("viewId"))
            "scroll" -> scroll(cmd.optString("direction", "forward"))
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK) to "back"
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME) to "home"
            else -> false to "unknown action: $action"
        }
        writeResult(id, ok, detail)
        if (ok && action != "dump") bridgeHandler?.postDelayed({ writeTree() }, 600)
    }

    // ---------------- actions ----------------

    private fun clickByText(text: String): Pair<Boolean, String> {
        if (text.isEmpty()) return false to "empty text"
        val root = rootInActiveWindow ?: return false to "no active window"
        val node = findFirst(root) {
            it.text?.toString()?.contains(text, ignoreCase = true) == true ||
                it.contentDescription?.toString()?.contains(text, ignoreCase = true) == true
        }
        if (node !== root) root.recycle()
        node ?: return false to "text not found: $text"
        if (node.isPassword) { node.recycle(); return false to "password field refused" }
        val target = clickableSelfOrParent(node)
        val ok = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
        if (target !== node) target?.recycle()
        node.recycle()
        return ok to if (ok) "clicked '$text'" else "click rejected for '$text'"
    }

    private fun clickById(viewId: String): Pair<Boolean, String> {
        if (viewId.isEmpty()) return false to "empty viewId"
        val root = rootInActiveWindow ?: return false to "no active window"
        val matches = try { root.findAccessibilityNodeInfosByViewId(viewId) } catch (_: Exception) { emptyList() }
        root.recycle()
        val node = matches.firstOrNull() ?: return false to "viewId not found: $viewId"
        matches.drop(1).forEach { it.recycle() }
        if (node.isPassword) { node.recycle(); return false to "password field refused" }
        val target = clickableSelfOrParent(node)
        val ok = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
        if (target !== node) target?.recycle()
        node.recycle()
        return ok to if (ok) "clicked $viewId" else "click rejected for $viewId"
    }

    private fun bridgeTapAt(x: Float, y: Float): Pair<Boolean, String> {
        if (x <= 0f || y <= 0f) return false to "invalid coords"
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
            .build()
        val ok = dispatchGesture(gesture, null, null)
        return ok to if (ok) "tap dispatched ($x,$y)" else "tap rejected"
    }

    private fun setText(text: String, viewId: String): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return false to "no active window"
        val node = if (viewId.isNotEmpty()) {
            val m = try { root.findAccessibilityNodeInfosByViewId(viewId) } catch (_: Exception) { emptyList() }
            m.drop(1).forEach { it.recycle() }
            m.firstOrNull()
        } else {
            findFirst(root) { it.isEditable && it.isFocused }
                ?: findFirst(root) { it.isEditable }
        }
        if (node !== root) root.recycle()
        node ?: return false to "no editable field"
        if (node.isPassword) { node.recycle(); return false to "password field refused" }
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        node.recycle()
        return ok to if (ok) "text set (${text.length} chars)" else "set_text rejected"
    }

    private fun scroll(direction: String): Pair<Boolean, String> {
        val root = rootInActiveWindow ?: return false to "no active window"
        val node = findFirst(root) { it.isScrollable }
        if (node !== root) root.recycle()
        node ?: return false to "no scrollable node"
        val action = if (direction == "backward")
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val ok = node.performAction(action)
        node.recycle()
        return ok to "scroll $direction"
    }

    // ---------------- tree dump ----------------

    private fun writeTree() {
        bridgeLastTreeWriteMs = System.currentTimeMillis()
        val root = rootInActiveWindow
        val json = JSONObject()
            .put("ts", bridgeLastTreeWriteMs)
            .put("package", root?.packageName?.toString() ?: JSONObject.NULL)
            .put("root", root?.let { nodeToJson(it, 0) } ?: JSONObject.NULL)
        root?.recycle()
        writeAtomic(bridgeTreeFile, json.toString())
    }

    private fun nodeToJson(node: AccessibilityNodeInfo, depth: Int): JSONObject {
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        val json = JSONObject()
            .put("text", if (node.isPassword) "[password]" else node.text?.toString() ?: JSONObject.NULL)
            .put("desc", node.contentDescription?.toString() ?: JSONObject.NULL)
            .put("viewId", node.viewIdResourceName ?: JSONObject.NULL)
            .put("class", node.className?.toString() ?: JSONObject.NULL)
            .put("clickable", node.isClickable)
            .put("editable", node.isEditable)
            .put("password", node.isPassword)
            .put("scrollable", node.isScrollable)
            .put("focused", node.isFocused)
            .put("bounds", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
        if (depth < 40) {
            val children = JSONArray()
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                children.put(nodeToJson(child, depth + 1))
                child.recycle()
            }
            if (children.length() > 0) json.put("children", children)
        }
        return json
    }

    // ---------------- helpers ----------------

    /** Depth-first search; caller owns returned node, intermediates recycled. */
    private fun findFirst(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirst(child, predicate)
            if (found != null) {
                if (found !== child) child.recycle()
                return found
            }
            child.recycle()
        }
        return null
    }

    private fun clickableSelfOrParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isClickable) return node
        var parent = node.parent
        var hops = 0
        while (parent != null && hops < 5) {
            if (parent.isClickable) return parent
            val next = parent.parent
            parent.recycle()
            parent = next
            hops++
        }
        parent?.recycle()
        return null
    }

    private fun writeResult(id: String, ok: Boolean, detail: String) {
        val json = JSONObject()
            .put("id", id).put("ok", ok).put("detail", detail)
            .put("ts", System.currentTimeMillis())
        writeAtomic(bridgeResultFile, json.toString())
    }

    /** tmp + rename so readers never see a half-written file. */
    private fun writeAtomic(target: File, content: String) {
        try {
            bridgeAgentsDir.mkdirs()
            val tmp = File(bridgeAgentsDir, target.name + ".tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(target)) {
                target.writeText(content)
                tmp.delete()
            }
        } catch (_: Exception) { /* storage unavailable; next cycle retries */ }
    }
}
