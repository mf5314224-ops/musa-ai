/*
 * C-014 — FloatingStopButton: floating emergency-stop button + status pill
 * ============================================================================
 * Item:        C-014
 * Title:       FloatingStopButton — floating emergency-stop button + status pill
 * Path:        app/src/main/java/com/musa/ai/control/FloatingStopButton.kt
 * Problem:     While a plan executes on another app's screen, the owner has
 *              no way to stop it: the Musa AI app is in the background and
 *              Android exposes no API to abort a gesture mid-stroke. The
 *              Round 1 plan §8.1 requires a STOP button reachable in one tap
 *              from any screen, plus a visible status pill, drawn by an
 *              overlay window — not by the foreground app.
 * Dependencies: NONE added. WindowManager overlay (TYPE_APPLICATION_OVERLAY),
 *              Settings.canDrawOverlays and the C-011 emergency-stop flag
 *              are Android framework APIs. Needs the SYSTEM_ALERT_WINDOW
 *              permission (granted in Settings -> Draw over other apps, or
 *              via adb pm grant). minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. AndroidManifest.xml: <uses-permission
 *      android:name="android.permission.SYSTEM_ALERT_WINDOW" /> (plan §9.1).
 *   2. Grant it: Settings -> Apps -> Musa AI -> Draw over other apps ->
 *      Allow (the setup wizard, C-021, opens that screen for the owner).
 *   3. ExecutionEngine (C-016) calls show() when a plan starts and hide()
 *      when it ends. The button is only visible while a plan runs, so it
 *      never floats on the owner's screen at rest.
 *   4. Tap STOP -> MusaAccessibilityService.requestEmergencyStop() -> the
 *      volatile flag is set, no new action starts, the plan aborts, the
 *      audit log records the stop. Reset happens only through
 *      [requestResetFromApp], called from the Musa AI app UI after the
 *      owner explicitly confirms resuming — the flag is never auto-cleared.
 * Test:       (a) On-device: start a 10-step plan, tap STOP at step 3 ->
 *              no step 4+ executes; audit log shows the stop; the pill
 *              shows "متوقف". (b) Tap STOP while idle (no plan) -> nothing
 *              happens, no crash. (c) Without overlay permission, show()
 *              returns false and the engine logs "overlay unavailable"
 *              instead of crashing. (d) After a stop, starting a new plan
 *              without the in-app reset is refused by the engine.
 * Security / performance notes:
 *   - The button draws nothing but STOP + a short status line; it never
 *     reads the screen, never records input, and its tap handler does
 *     exactly one thing: set the C-011 stop flag.
 *   - The overlay is FLAG_NOT_FOCUSABLE and FLAG_NOT_TOUCH_MODAL, so it
 *     never steals key input from the app underneath; only the button
 *     itself consumes its own taps.
 *   - The pill text is set from the engine (step x/y) at most once per
 *     step — no per-frame updates, no layout churn.
 * Impact in numbers:
 *   - One tap from any screen to stop; stop lands within one gesture
 *     stroke (<= ~400 ms, C-011 cap) because strokes are short and no new
 *     action starts after the flag is set.
 *   - Overlay cost when shown: one small WindowManager window, two views,
 *     zero background work.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only stable framework APIs present since API 26 and
 *     should compile cleanly on compileSdk 34.
 *   - The exact MagicOS behaviour of TYPE_APPLICATION_OVERLAY on this
 *     device (e.g. whether MagicOS hides overlays over some system
 *     screens) was not tested on the device.
 */

package com.musa.ai.control

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Floating emergency-stop button + status pill, drawn as a system overlay
 * window while a plan executes. One tap on STOP halts everything via the
 * C-011 flag. The pill shows the live plan state ("الخطوة 3 من 10").
 */
class FloatingStopButton(private val context: Context) {

    companion object {
        /** True when the app may draw overlays (Settings -> Draw over other apps). */
        fun canDrawOverlays(context: Context): Boolean =
            Settings.canDrawOverlays(context)
    }

    private val windowManager: WindowManager =
        context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var overlayView: View? = null
    private var statusText: TextView? = null

    /** True while the overlay is currently attached to the window manager. */
    val isShowing: Boolean get() = overlayView != null

    /**
     * Shows the overlay. Returns false when overlay permission is missing
     * (the caller logs it and continues without the button — control still
     * works, the owner just stops plans from inside the app instead).
     * Safe to call when already showing (no-op).
     */
    fun show(initialStatus: String = "جارٍ تنفيذ الخطة…"): Boolean {
        if (overlayView != null) {
            setStatus(initialStatus)
            return true
        }
        if (!canDrawOverlays(context)) return false
        return try {
            val layout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 12, 16, 12)
                setBackgroundColor(0xCC1B1B1B.toInt())
            }
            val pill = TextView(context).apply {
                text = initialStatus
                textSize = 13f
                setTextColor(0xFFFFFFFF.toInt())
            }
            val stopButton = Button(context).apply {
                text = "إيقاف ⏹"
                textSize = 16f
                setOnClickListener { onStopTapped() }
            }
            layout.addView(pill)
            layout.addView(stopButton)
            statusText = pill
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = 16
                y = 120
            }
            windowManager.addView(layout, params)
            overlayView = layout
            true
        } catch (e: Exception) {
            MusaAccessibilityService.instance?.audit(
                "stop-button", "show overlay threw ${e.javaClass.simpleName}", "failed"
            )
            overlayView = null
            statusText = null
            false
        }
    }

    /** Updates the pill text (e.g. "الخطوة 3 من 10 — فتح واتساب"). No-op when hidden. */
    fun setStatus(status: String) {
        try {
            statusText?.text = status
        } catch (e: Exception) {
            // The overlay may have been removed; status updates never throw.
        }
    }

    /** Hides the overlay. Safe to call when already hidden. */
    fun hide() {
        val view = overlayView ?: return
        overlayView = null
        statusText = null
        try {
            windowManager.removeView(view)
        } catch (e: Exception) {
            // The window may already be gone; hiding never throws.
        }
    }

    /**
     * STOP tapped: sets the C-011 emergency-stop flag, updates the pill, and
     * audit-logs the stop. The flag stays set until the owner explicitly
     * resets it from inside the Musa AI app ([requestResetFromApp]).
     */
    fun onStopTapped() {
        MusaAccessibilityService.instance?.requestEmergencyStop()
        setStatus("متوقف — أعد التفعيل من داخل التطبيق")
    }

    /**
     * Resets the emergency stop. Call ONLY from the Musa AI app UI after the
     * owner explicitly confirms they want control to resume. Never call
     * this automatically when a new plan starts.
     */
    fun requestResetFromApp() {
        MusaAccessibilityService.instance?.clearEmergencyStop()
        setStatus("جاهز")
    }
}
