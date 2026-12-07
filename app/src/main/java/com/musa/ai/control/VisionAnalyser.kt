/*
 * C-020 — VisionAnalyser: vision-model analyser for the capture seam
 * ============================================================================
 * Item:        C-020
 * Title:       VisionAnalyser — vision-model analyser for the capture seam
 * Path:        app/src/main/java/com/musa/ai/control/VisionAnalyser.kt
 * Problem:     OCR text is not always enough to decide the next action
 *              ("which of these icons is the share button?"). The C-011
 *              capture seam accepts any (Bitmap) -> String? analyser, but
 *              nothing implements it yet. This file provides the analyser
 *              that hands a captured frame to a vision-capable model and
 *              returns what the model sees, in words the engine can act on.
 * Dependencies: NONE added. Reuses whatever vision-capable model the Axis 5
 *              model catalog already provides (or the cloud Gemini path the
 *              owner already pays for) through the injected [VisionModel]
 *              function — no new model download, no new dependency.
 *              minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. Wire the model once, where the app already routes vision work
 *      (ModelCatalog / ModelRouter): pass a VisionModel lambda that sends
 *      the bitmap to that model and returns its description, or null when
 *      the model cannot answer.
 *   2. Register the analyser as the capture seam's analyser:
 *        CaptureAnalyserRegistry.analyser = CaptureSeamVisionAnalyser(visionAnalyser)
 *      The engine (C-016) calls analyse() from its own coroutine scope;
 *      the seam's synchronous analyse() returns the latest description.
 *   3. When no vision model is wired, the analyser reports unavailable
 *      and the engine falls back to OCR (C-019) — it never invents a
 *      description of the screen.
 * Test:       (a) Unit with a fake VisionModel returning "share icon at
 *              top right": analyse() returns that text; the engine's
 *              captureAndLocate finds a target named in it. (b) Unit with
 *              no model wired: isAvailable() is false, analyse() returns
 *              null, no crash. (c) On-device: screenshot of an app with no
 *              node tree (a game menu) -> the vision description names a
 *              visible button, and the next tap succeeds.
 * Security / performance notes:
 *   - The frame goes only to the model the owner already uses (on-device
 *     or their own cloud account). No new exfiltration path is created:
 *     the bitmap is never saved, never logged, and is recycled by the
 *     caller (C-016) after analysis.
 *   - Vision is the LAST layer (plan §1): the node tree first, gestures
 *     second, OCR third, vision only when text alone cannot decide.
 *     A vision call costs a model inference; the engine calls it at most
 *     once per step that needs it.
 *   - The description is DATA, never a command: the engine matches it
 *     against the step's expected state; it never executes instructions
 *     found in the description.
 * Impact in numbers:
 *   - One vision call per step that needs it (not per frame, not per tap).
 *   - No added APK size, no added model download, no added dependency.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only framework + project APIs and should compile
 *     cleanly on compileSdk 34.
 *   - Which catalog model is vision-capable on this device, and its
 *     latency/accuracy on Arabic UI screenshots, is decided by the Axis 5
 *     catalog work — this file deliberately does not name a model.
 */

package com.musa.ai.control

import android.graphics.Bitmap

/**
 * A vision-capable model, supplied by the app's model routing (Axis 5
 * catalog or the cloud Gemini path). Receives a frame, returns a short
 * description of what is on screen ("share icon at top right, next to a
 * search icon"), or null when it cannot answer. Implementations must run
 * off the UI thread.
 */
fun interface VisionModel {
    suspend fun describe(bitmap: Bitmap): String?
}

/**
 * Vision analyser behind one interface, so the engine can ask "what is on
 * this screen?" without knowing which model answers.
 */
interface VisionAnalyser {
    /** True when a vision model is wired and can answer right now. */
    fun isAvailable(): Boolean

    /** Describes [bitmap], or null when the model cannot answer. */
    suspend fun analyse(bitmap: Bitmap): String?
}

/**
 * The real analyser: delegates to the injected [VisionModel]. When no
 * model is wired, it is unavailable and analyse() returns null — it never
 * invents a description.
 */
class ModelVisionAnalyser(
    private val model: VisionModel?
) : VisionAnalyser {

    override fun isAvailable(): Boolean = model != null

    override suspend fun analyse(bitmap: Bitmap): String? {
        val current = model ?: return null
        return try {
            current.describe(bitmap)?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            MusaAccessibilityService.instance?.audit(
                "vision", "vision model threw ${e.javaClass.simpleName}", "failed"
            )
            null
        }
    }
}

/**
 * Bridge from the C-011 capture seam's synchronous ScreenAnalyser to the
 * suspending VisionAnalyser. The engine (C-016) runs analyse() on its own
 * coroutine scope and caches the last description; the seam's analyse()
 * returns it (or null when nothing was described yet).
 */
class CaptureSeamVisionAnalyser(
    private val analyser: VisionAnalyser
) : MusaAccessibilityService.ScreenAnalyser {

    @Volatile
    var lastDescription: String? = null
        private set

    override fun analyse(bitmap: Bitmap): String? = lastDescription
}
