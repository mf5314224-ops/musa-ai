/*
 * C-036 — CaptureSession: ONE held MediaProjection session per plan
 * C-041 — CaptureSession redesign (Round 5): ONE VirtualDisplay +
 *         ONE ImageReader per plan, owned by the session
 * ============================================================================
 * Item:        C-036 (Round 4 redesign of C-028) + C-041 (Round 5)
 * Title:       CaptureSession — single held capture session per plan
 * Path:        app/src/main/java/com/musa/ai/control/CaptureSession.kt
 * Decision:    MERGE_R3_CRITIQUES.md — the C-028 dispute (per-step consent)
 *              was settled FOR the Gemini alternative, with ChatGPT's
 *              mitigations on top: ONE system consent at the start of the
 *              plan, ONE MediaProjection session held live for the whole
 *              plan, closed in finally / on emergency stop / on timeout.
 *
 * C-041 redesign (this round) — the per-frame VirtualDisplay path is
 * DELETED, not kept as a fallback:
 *   - C-036 created a VirtualDisplay + ImageReader inside EVERY
 *     grabFrame() on the same held MediaProjection and released them
 *     in finally. That is exactly what Android 14 forbids: on API 34
 *     (targetSdk 34) a SECOND createVirtualDisplay() on the same
 *     MediaProjection throws SecurityException — swallowed by the old
 *     catch, so every frame after the first returned null. Confirmed
 *     twice in Round 5: the task brief (verified against the old code)
 *     and Gemini's final Round 4 code verdict (C-041 §1).
 *   - Now ONE VirtualDisplay + ONE ImageReader are created in
 *     FrameSource.open() when the session opens at the start of the
 *     StepPlan, every frame is grabbed from them for the whole plan,
 *     and all THREE (VirtualDisplay + ImageReader + MediaProjection)
 *     are closed together, exactly once, in CaptureSession.close() —
 *     which every exit path funnels through (plan end, timeout,
 *     emergency stop, system stop, session failure, coroutine
 *     cancellation via the engine's finally block).
 *   - The disputed behaviour (does the second createVirtualDisplay()
 *     really throw on MagicOS 11?) is settled EMPIRICALLY, not by
 *     argument: SecondVirtualDisplayResult + formatSecondVirtualDisplay
 *     -Result() below, and the instrumented experiment
 *     SecondVirtualDisplayExperimentTest, record the on-device outcome
 *     (SUCCESS vs SecurityException + its text). The design is correct
 *     under EITHER outcome — one display per session never calls
 *     createVirtualDisplay() twice — so the experiment is a
 *     disagreement-settler, not a load-bearing proof.
 *
 * Semantic correction (C-036, unchanged): the permission RESULT
 * (Intent) is single-use for MINTING a MediaProjection — it can mint
 * one projection — but the minted MediaProjection object itself stays
 * valid until stop() is called on it. So the design is: mint ONCE per
 * plan from the one granted result, hold the object, reuse it for
 * every frame of the plan, stop() it once at the end. No second
 * getMediaProjection() call is ever made from the same result, so the
 * single-use rule is never violated and no second dialog is needed.
 * The P0 that C-041 also closes (Gemini final Round 4 verdict, parent
 * -verified): the grant was consumed TWICE — MusaCaptureService.start()
 * armed the legacy seam (service.startCapture stores the same
 * resultData, and its first captureFrame() mints from it) and then
 * mintSession() called getMediaProjection() again on the same Intent.
 * The fix lives in CaptureServiceWiring.kt: when a CaptureSession
 * -Provider owns the session, the service only runs
 * beginCaptureForeground() (the Android 14 prerequisite for
 * getMediaProjection()) and NEVER calls service.startCapture() — see
 * resolveCaptureServiceStartMode() there. CaptureSession.kt itself
 * never touches the grant; it only ever stops the projection it was
 * given. A second guard lives in the provider: openSession() refuses
 * to mint (fails closed) when the legacy seam is already armed.
 *
 * What is held, and what is not (MEASUREMENT TARGETS, not facts):
 *   - HELD for the plan (max 60 s): the MediaProjection object + ONE
 *     VirtualDisplay + ONE ImageReader at 0.5x resolution.
 *   - TARGETS (ChatGPT point 3, C-041): ~20-28 MB RAM peak while the
 *     session is open, <0.2% battery for a 60 s hold. These numbers
 *     came from Gemini's Round 3 answer (Q3) and were NEVER measured
 *     on-device — they are recorded here as TARGETS to measure
 *     against (CAPTURE_SESSION_RAM_TARGET_MB,
 *     CAPTURE_SESSION_BATTERY_TARGET_PERCENT_PER_60S), and
 *     CaptureSessionMeasurement + CaptureSessionMeter below are the
 *     real measuring code (PSS via ActivityManager, battery % via
 *     BatteryManager — integer %, so a <0.2% delta is BELOW the
 *     resolution of the battery reading and is reported as
 *     "unresolvable by this meter", never faked to 0.0%).
 *   - The 60 s cap is enforced lazily, not by a background timer:
 *     every captureFrame() call, every step boundary, AND every long
 *     wait inside a step (retry backoff, re-plan delay — see
 *     ExecutionEngine.expireSessionIfNeeded()) checks the clock and
 *     closes the session with reason TIMEOUT (ChatGPT point 1, C-041:
 *     the C-036 lazy check missed long waits; a session could sit
 *     open past 60 s while a step was retrying or suspended).
 *     A plan's own 30 s no-progress watchdog aborts the plan (and its
 *     finally block closes the session) before the 60 s cap is normally
 *     reached; the cap binds long plans that keep making progress.
 *
 * Single-session guard: CaptureSessionHolder.acquire() returns the live
 * session when one already exists — a second acquire NEVER mints a
 * second projection and NEVER shows a second dialog. After the session
 * is closed the held Intent is spent, so a later acquire must mint from
 * a FRESH grant (fresh consent); acquire() with a minter that cannot
 * mint returns null ("fails closed") instead of returning a dead session.
 *
 * Refusal clarity (ChatGPT point 2, C-041): when capture is denied or
 * vision is lost, the run result NEVER implies all steps succeeded.
 * RunResult keeps skippedVisionSteps (ids) and now also
 * skippedVisionDetails (id + description + reason per step), and its
 * summary lists the steps that were NOT executed, with their count
 * and their reason (see skippedVisionSummary() below and
 * captureStoppedReasonText()). COMPLETED_WITH_SKIPPED_VISION is kept.
 *
 * Testability: the Android types are hidden behind two tiny interfaces
 * (HeldProjection, FrameSource) so the lifecycle — open / close /
 * timeout / emergency stop / single-session guard — is unit-testable on
 * the JVM with fakes (see CaptureSessionTest). The real implementations
 * (AndroidHeldProjection, VirtualDisplayFrameSource) are thin adapters
 * over the framework calls. The session's open() failure (e.g. a
 * SecurityException from createVirtualDisplay) fails the mint closed:
 * the provider closes the half-open session and returns null.
 *
 * Dependencies: NONE added. Framework MediaProjection / VirtualDisplay /
 * ImageReader only; no new dependency, no Gemma, no Java.
 * Integration: the Activity-side provider lives in
 * CaptureServiceWiring.kt (ActivityCaptureSessionProvider); the engine
 * opens the session at run() start and closes it in finally (see
 * ExecutionEngine.kt). MusaAccessibilityService.captureFrame() (the
 * legacy on-demand seam) is NOT touched by C-041 and is used only when
 * no session provider is wired — the engine never calls it while a
 * session is live, so one grant is never minted twice. NOTE (open
 * follow-up, not done here): the legacy seam still mints a
 * MediaProjection + VirtualDisplay + ImageReader per frame for the
 * no-provider configuration; deleting or re-routing it is a separate
 * decision for a later round, because it lives in
 * MusaAccessibilityService.kt, outside the C-041 file list.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was
 *     run; the code uses only stable framework APIs present since API 26.
 *   - Whether MagicOS 11 keeps a held MediaProjection alive for a full
 *     60 s (or kills / warns on it) is UNPROVEN on-device — the C-041
 *     device protocol (C-041_CAPTURE_SESSION_TEST.md §6) is the proof gate.
 *   - Whether a second createVirtualDisplay() on the same projection
 *     throws SecurityException on MagicOS 11 is UNPROVEN on-device —
 *     the instrumented experiment (SecondVirtualDisplayExperimentTest)
 *     is the proof gate; the design does not depend on the answer.
 *   - The RAM/battery numbers are TARGETS, not measurements (see above).
 *
 * C-043 (2026-12-06) — three fixes (parent-verified against the code):
 *   (a) VirtualDisplayFrameSource.close() now counts down frameSignal,
 *   so a grabFrame() waiting on the latch wakes immediately on
 *   emergency stop instead of sleeping the full frameWaitMs (1500 ms).
 *   (b) grabFrame() now calls acquireLatestImage() BEFORE waiting on
 *   the signal, so a frame already queued on a static screen is
 *   returned at once instead of after a wasted 1500 ms wait; the
 *   image-to-Bitmap conversion is extracted to bitmapFromImage().
 *   (c) CaptureSessionMeasurement.withinRamTarget() now measures the
 *   RAM DELTA (ramDeltaKb / 1024 <= 28 MB) instead of the whole-app
 *   end PSS — the old check returned false for every real session.
 *
 * F-3 (2026-12-06, Round 6 small-fix batch — MERGE_R6_CRITIQUES.md
 * §س3): the safe four-step close order for
 * VirtualDisplayFrameSource.close(), enforced literally —
 *   (1) VirtualDisplay.release() FIRST, to stop pumping new frames;
 *   (2) frameSignal.countDown() OUTSIDE the lock, to wake a waiting
 *   grabFrame() at once; (3) the SAME synchronized(lock) guards both
 *   grabFrame()'s critical sections (acquireLatestImage() …
 *   bitmapFromImage() … image.close()) and close()'s
 *   setOnImageAvailableListener(null, null) then ImageReader.close(),
 *   so the reader is never closed while a grab is reading
 *   plane.buffer (ImageReader is not thread-safe — closing it
 *   mid-read risks SIGSEGV / IllegalStateException on MagicOS);
 *   (4) MediaProjection.stop() LAST, in CaptureSession.close(),
 *   after frameSource.close() returns. The old code counted down
 *   before releasing the display, never detached the listener, and
 *   let grabFrame() acquire/read with no lock at all. The
 *   SessionExpiryWatchdog needs NO change for this: its only close
 *   path is fire() -> CaptureSession.close(TIMEOUT), which already
 *   funnels through the new order.
 */

package com.musa.ai.control

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.BatteryManager
import android.os.Handler
import android.os.Process
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** How long one held session may live, in ms (Gemini Q3: 30-60 s). */
const val CAPTURE_SESSION_MAX_MS: Long = 60_000L

/**
 * C-041 — RAM MEASUREMENT TARGET for one held capture session
 * (MediaProjection + ONE VirtualDisplay + ONE ImageReader at 0.5x).
 * TARGET, not a measured fact: ~20-28 MB peak, from Gemini's Round 3
 * answer (Q3), never measured on-device. Measure with
 * CaptureSessionMeasurement / AndroidCaptureSessionMeter and compare;
 * do not quote this range as a measured result.
 */
val CAPTURE_SESSION_RAM_TARGET_MB: IntRange = 20..28

/**
 * C-041 — battery MEASUREMENT TARGET for a 60 s held session: <0.2%.
 * TARGET, not a measured fact (same provenance as the RAM target).
 * Note the meter limit: BatteryManager reports whole %, so a <0.2%
 * delta is below the reading's resolution — the measurement reports
 * that honestly instead of inventing a decimal.
 */
const val CAPTURE_SESSION_BATTERY_TARGET_PERCENT_PER_60S: Double = 0.2

/** Live state of a held capture session. */
enum class CaptureSessionState {
    /** Minted and usable: captureFrame() may be called. */
    LIVE,

    /** Closed (plan end / timeout / emergency stop / system stop). */
    CLOSED
}

/** Why a held session was closed — logged, never silent. */
enum class CaptureSessionCloseReason {
    /** The plan ended normally (engine finally block). */
    PLAN_END,

    /** The 60 s cap was reached (lazy check at a frame/step boundary). */
    TIMEOUT,

    /** The owner hit the emergency stop. */
    EMERGENCY_STOP,

    /** The system stopped the projection (onStop callback / revoke). */
    SYSTEM_STOPPED,

    /** Minting or a frame grab failed and the session could not continue. */
    SESSION_FAILED
}

/**
 * A held MediaProjection, behind an interface so the session lifecycle
 * is unit-testable on the JVM. The real adapter wraps the framework
 * object; the ONLY operation the session ever performs on it is stop().
 */
interface HeldProjection {
    fun stop()
}

/** Real adapter: the framework MediaProjection minted once per plan. */
class AndroidHeldProjection(private val projection: MediaProjection) : HeldProjection {
    override fun stop() {
        projection.stop()
    }

    /** The wrapped projection, for the frame source and the callback. */
    fun unwrap(): MediaProjection = projection
}

/**
 * C-041 — grabs frames from ONE held VirtualDisplay + ImageReader.
 * Lifecycle (the whole point of C-041):
 *   - [open] creates the VirtualDisplay + ImageReader ONCE, on the
 *     held projection, at the start of the StepPlan. Returns false on
 *     any failure (e.g. SecurityException from createVirtualDisplay)
 *     and leaves nothing half-open behind. Idempotent: a second open
 *     on an already-open source returns true without creating anything.
 *   - [grabFrame] takes ONE frame from the ALREADY-OPEN display/reader.
 *     It creates NOTHING per frame — the per-frame createVirtualDisplay
 *     path is deleted entirely, there is no fallback that creates one.
 *     Returns null when the source is not open or no frame arrived.
 *   - [close] releases the VirtualDisplay and closes the ImageReader,
 *     exactly once, in the F-3 order: VirtualDisplay.release() first,
 *     frameSignal.countDown() outside the lock, then — under the same
 *     lock grabFrame()'s acquire/read sections use — detach the image
 *     listener and close the ImageReader. It NEVER stops the
 *     projection — the session owns the projection and stops it after
 *     closing the source.
 * Runs off the main thread (bounded wait inside grabFrame).
 */
interface FrameSource {
    /** Creates the single VirtualDisplay + ImageReader for this session. */
    fun open(): Boolean

    /** Grabs one frame from the open display/reader, or null. */
    fun grabFrame(): Bitmap?

    /**
     * Releases the VirtualDisplay + ImageReader (idempotent).
     * F-3 order: VirtualDisplay.release() first, frameSignal
     * countDown() outside the lock, then — under the same lock
     * grabFrame() uses for its acquire/read sections — detach the
     * image listener and close the ImageReader. It NEVER stops the
     * projection — the session owns the projection and stops it
     * after this returns (CaptureSession.close() step 4).
     */
    fun close()
}

/**
 * Real frame source: ONE VirtualDisplay + ONE ImageReader over the HELD
 * projection, created in open() at session start and held for the whole
 * plan (C-041 — the per-frame create/release in grabFrame() is DELETED).
 * Capture is at 0.5x resolution (same as C-011: ~6 MB per frame buffer
 * instead of ~25 MB at full resolution; OCR downscales to 1080 px anyway).
 * The frame-ready signal is re-armed per grab (a fresh latch each time)
 * because the ImageReader listener is registered once in open().
 */
class VirtualDisplayFrameSource(
    private val projection: MediaProjection,
    private val context: Context,
    private val frameWaitMs: Long = MusaAccessibilityService.CAPTURE_FRAME_WAIT_TIMEOUT_MS,
    private val handler: Handler? = null
) : FrameSource {

    private val lock = Any()

    @Volatile
    private var display: VirtualDisplay? = null

    @Volatile
    private var reader: ImageReader? = null

    /** The latch the reader listener counts down for the current grab. */
    @Volatile
    private var frameSignal = CountDownLatch(0)

    /** True once open() has created the display + reader. */
    @Volatile
    var isOpen: Boolean = false
        private set

    override fun open(): Boolean {
        synchronized(lock) {
            if (isOpen) return true
            val metrics = context.resources.displayMetrics
            val captureWidth = (metrics.widthPixels / 2).coerceAtLeast(1)
            val captureHeight = (metrics.heightPixels / 2).coerceAtLeast(1)
            var newReader: ImageReader? = null
            var newDisplay: VirtualDisplay? = null
            try {
                newReader = ImageReader.newInstance(
                    captureWidth, captureHeight, PixelFormat.RGBA_8888, 2
                )
                newReader.setOnImageAvailableListener({ frameSignal.countDown() }, handler)
                newDisplay = projection.createVirtualDisplay(
                    "musa-capture",
                    captureWidth,
                    captureHeight,
                    metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    newReader.surface,
                    null,
                    handler
                )
                reader = newReader
                display = newDisplay
                isOpen = true
                return true
            } catch (e: Exception) {
                // Open failed (e.g. SecurityException from a second
                // createVirtualDisplay, or a dead projection): release
                // whatever half-opened and report failure — the caller
                // (provider mint) fails the session closed, it never
                // retries the same projection.
                try {
                    newDisplay?.release()
                } catch (ignored: Exception) {
                }
                try {
                    newReader?.close()
                } catch (ignored: Exception) {
                }
                reader = null
                display = null
                isOpen = false
                return false
            }
        }
    }

    override fun grabFrame(): Bitmap? {
        val currentReader = reader
        if (!isOpen || currentReader == null) return null
        // F-3 — the two acquire/read sections below are the critical
        // sections: each runs under the SAME lock close() uses to
        // detach the listener and close the reader, so the reader is
        // never closed while a grab is reading plane.buffer
        // (ImageReader is not thread-safe). Liveness is re-checked
        // under the lock: close() may have run between the volatile
        // read above and this block — never acquire from a reader
        // close() already detached. The signal wait below stays
        // OUTSIDE the lock: a waiting grab must never hold the lock
        // close() needs, or close() could not wake it.
        // C-043 (b) — check for an already-queued frame FIRST, before
        // waiting on the signal: on a static screen no new frame
        // arrives, so the old order (wait up to 1500 ms, THEN acquire)
        // wasted the full frameWaitMs on EVERY frame even though a
        // frame was already sitting in the reader. A frame that
        // arrives between this check and the re-armed wait below is
        // still returned by the post-wait acquireLatestImage() — the
        // residual window only costs the wait, never the frame.
        try {
            synchronized(lock) {
                if (!isOpen || reader !== currentReader) return null
                val queued = currentReader.acquireLatestImage()
                if (queued != null) {
                    try {
                        return bitmapFromImage(queued)
                    } finally {
                        queued.close()
                    }
                }
            }
        } catch (e: Exception) {
            // The reader died mid-check (emergency stop closed it):
            // fall through to the wait below, which re-checks liveness
            // via acquireLatestImage() and returns null on failure.
        }
        return try {
            // Re-arm the ready signal for THIS grab (the listener was
            // registered once in open()). A frame that arrived between
            // grabs is still returned by acquireLatestImage() below even
            // if this latch times out — the latch is only a bounded wait,
            // never the frame itself.
            val signal = CountDownLatch(1)
            frameSignal = signal
            signal.await(frameWaitMs, TimeUnit.MILLISECONDS)
            synchronized(lock) {
                if (!isOpen || reader !== currentReader) return null
                val image = currentReader.acquireLatestImage() ?: return null
                try {
                    bitmapFromImage(image)
                } finally {
                    image.close()
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * C-043 (b) — converts one acquired [Image] to a Bitmap (0.5x
     * RGBA_8888, row-padding cropped). Does NOT close the image — the
     * caller closes it in finally. Returns null when the pixels
     * cannot be read; the caller then reports "no frame", never a
     * half-built bitmap.
     */
    private fun bitmapFromImage(image: Image): Bitmap? {
        return try {
            val width = image.width
            val height = image.height
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width
            val bitmap = Bitmap.createBitmap(
                width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            if (rowPadding == 0) {
                bitmap
            } else {
                val cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height)
                bitmap.recycle()
                cropped
            }
        } catch (e: Exception) {
            null
        }
    }

    override fun close() {
        // F-3 — the safe four-step close order, literally:
        // (1) VirtualDisplay.release() FIRST, to stop pumping new
        // frames before anything else is torn down. The display is
        // snapshotted and nulled under the lock (so a second close
        // can never release it twice), and isOpen is cleared here so
        // no new grab starts a critical section after this point;
        // the release itself runs outside the lock (a Binder call).
        // A grab already inside its critical section holds the lock,
        // so this step waits for that one read to finish — bounded
        // by a single frame copy, never by the frame wait.
        val toRelease: VirtualDisplay?
        synchronized(lock) {
            if (!isOpen && display == null && reader == null) return
            isOpen = false
            toRelease = display
            display = null
        }
        try {
            toRelease?.release()
        } catch (ignored: Exception) {
        }
        // (2) frameSignal.countDown() OUTSIDE the lock: wakes any
        // grabFrame() parked on signal.await() RIGHT NOW. countDown()
        // on an already-released (0-count) latch is a harmless
        // no-op. It runs after the display release (step 1) and
        // before the reader close (step 3), and never under the lock,
        // so the waiter wakes even while this close is still
        // detaching the listener / closing the reader.
        frameSignal.countDown()
        // (3) Under the SAME lock grabFrame()'s critical sections
        // use: detach the image listener FIRST (no new frame
        // callbacks after this), then close the ImageReader. Because
        // the grab's acquireLatestImage() … image.close() runs under
        // this lock too, the reader is never closed while a grab is
        // reading plane.buffer.
        synchronized(lock) {
            val toClose = reader
            reader = null
            if (toClose != null) {
                try {
                    toClose.setOnImageAvailableListener(null, null)
                } catch (ignored: Exception) {
                }
                try {
                    toClose.close()
                } catch (ignored: Exception) {
                }
            }
        }
        // (4) MediaProjection.stop() is NOT here: the session owns
        // the projection and stops it after frameSource.close()
        // returns (CaptureSession.close()).
    }
}

/**
 * One held capture session: a MediaProjection minted ONCE from one
 * granted permission result, kept live for at most [maxSessionMs], and
 * reused for every frame of one plan — together with the ONE
 * VirtualDisplay + ONE ImageReader opened by [open] at session start.
 *
 * Threading — what is guaranteed, and what is NOT (F-3 correction of
 * the old "Thread-safe" claim, which overstated the guarantee):
 *   GUARANTEED: (a) close() is idempotent — the synchronized state
 *   flag lets exactly one close run the teardown, so the projection
 *   is stopped exactly once, whatever the caller (plan end, timeout,
 *   emergency stop, system stop, watchdog fire); (b) teardown order
 *   is frame source first, projection second — MediaProjection.stop()
 *   never runs before VirtualDisplay.release() + ImageReader.close();
 *   (c) inside the frame source, ImageReader.close() is mutually
 *   exclusive with grabFrame()'s read of plane.buffer: both hold the
 *   same lock, and the listener is detached before the reader closes,
 *   so the reader is never closed mid-read; (d) close() never waits
 *   out a grab's frame wait — the wait runs outside the lock and
 *   countDown() runs outside the lock (close() may still wait for a
 *   grab's in-progress read, bounded by a single frame copy).
 *   NOT guaranteed: (e) a grab already in flight when close() lands
 *   may either finish its read first or return null — the outcome is
 *   a race, but never a frame handed out from a dead session:
 *   captureFrame() re-checks liveness after the grab and recycles a
 *   frame grabbed into a session that closed mid-grab; a grab that
 *   re-arms its signal after close() counted down may still wait out
 *   its bounded frameWaitMs before returning null; (f) the model is
 *   ONE grabber thread (the engine loop) plus ONE closer thread
 *   (emergency stop / watchdog / finally) — concurrent grabFrame()
 *   calls from several threads are not serialized beyond the reader
 *   lock and may lose frames by re-arming each other's signal;
 *   open() is a single call before use, and concurrent open() /
 *   close() ordering is unspecified; (g) the thread-safety of
 *   VirtualDisplay.release() / MediaProjection.stop() themselves is
 *   the framework's (Binder calls), not this code's; (h) NOTHING here
 *   is proven on MagicOS 11 — that the F-3 order prevents a SIGSEGV
 *   / IllegalStateException on that device is still an on-device
 *   proof gate, not a verified fact.
 * close() releases the frame source FIRST (VirtualDisplay + ImageReader)
 * and stops the projection SECOND, exactly once each, whatever the
 * reason — so a half-open session (open() failed) still closes cleanly.
 */
class CaptureSession(
    private val projection: HeldProjection,
    private val frameSource: FrameSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxSessionMs: Long = CAPTURE_SESSION_MAX_MS,
    private val onClosed: ((CaptureSessionCloseReason) -> Unit)? = null
) {
    private val lock = Any()

    @Volatile
    var state: CaptureSessionState = CaptureSessionState.LIVE
        private set

    @Volatile
    var closeReason: CaptureSessionCloseReason? = null
        private set

    /** Frames successfully grabbed from this session (audit only). */
    @Volatile
    var framesGrabbed: Int = 0
        private set

    /** True once open() has created the single display + reader. */
    @Volatile
    var frameSourceOpen: Boolean = false
        private set

    private val startedAtMs: Long = clock()

    /** True only while LIVE and inside the 60 s cap (checked lazily). */
    fun isLive(nowMs: Long = clock()): Boolean =
        state == CaptureSessionState.LIVE && !isExpired(nowMs)

    /** True once the 60 s cap has passed, whether or not close() ran yet. */
    fun isExpired(nowMs: Long = clock()): Boolean =
        nowMs - startedAtMs >= maxSessionMs

    /** Milliseconds left before the cap closes the session (0 when expired). */
    fun remainingMs(nowMs: Long = clock()): Long =
        (maxSessionMs - (nowMs - startedAtMs)).coerceAtLeast(0L)

    /** Milliseconds since the session started (for measurement reports). */
    fun sessionDurationMs(nowMs: Long = clock()): Long =
        (nowMs - startedAtMs).coerceAtLeast(0L)

    /**
     * Opens the session's single VirtualDisplay + ImageReader. Called
     * once by the provider right after minting, BEFORE the session is
     * handed to the engine. Returns false when the display could not
     * be created (dead projection / SecurityException) — the caller
     * then closes the session (SESSION_FAILED) and fails closed; the
     * session is never used with a dead frame source. A second open
     * on an already-open session returns true without doing anything.
     */
    fun open(): Boolean {
        if (state == CaptureSessionState.CLOSED) return false
        if (frameSourceOpen) return true
        val opened = try {
            frameSource.open()
        } catch (e: Exception) {
            false
        }
        if (opened) frameSourceOpen = true
        return opened
    }

    /**
     * Closes the session at a step boundary when the cap has passed.
     * Returns true only when this call actually closed it (first close).
     * The projection is stopped exactly once, whatever the reason.
     * This is the lazy 60 s enforcement point the engine calls at
     * every step boundary AND after every long wait inside a step
     * (see ExecutionEngine.expireSessionIfNeeded()).
     */
    fun checkExpiry(nowMs: Long = clock()): Boolean {
        if (!isExpired(nowMs)) return false
        // CI #131: the doc above promises "true only when this call
        // actually closed it (first close)" — close() already returns
        // exactly that, so return its result instead of a constant
        // true. A second call on an already-closed session reported
        // the same timeout again (and the engine audited it twice).
        return close(CaptureSessionCloseReason.TIMEOUT)
    }

    /**
     * Grabs one frame through the HELD projection and the HELD single
     * display/reader: nothing is created per frame. Returns null when
     * the session is closed, expired (closes it with TIMEOUT first),
     * not yet opened, or no frame arrived. A null from an expired
     * session is a timeout, not a transient failure — the caller must
     * not retry the same session.
     */
    fun captureFrame(): Bitmap? {
        if (!isLive()) {
            if (state == CaptureSessionState.LIVE) close(CaptureSessionCloseReason.TIMEOUT)
            return null
        }
        if (!frameSourceOpen) return null
        val bitmap = try {
            frameSource.grabFrame()
        } catch (e: Exception) {
            null
        }
        // The session may have closed (emergency stop / system stop)
        // while the frame was being grabbed: never hand out a frame
        // from a dead session — recycle it and report null.
        if (!isLive()) {
            try {
                bitmap?.recycle()
            } catch (e: Exception) {
                // Best-effort recycle.
            }
            return null
        }
        if (bitmap != null) framesGrabbed++
        return bitmap
    }

    /**
     * Closes the session: closes the frame source FIRST (the single
     * VirtualDisplay + ImageReader, in the F-3 order) and stops the
     * projection SECOND (F-3 step 4: MediaProjection.stop() last),
     * and fires [onClosed] exactly once. Idempotent — the second call
     * returns false and does nothing. Every exit path (plan end,
     * timeout, emergency stop, system stop, open failure, coroutine
     * cancellation via the engine finally) funnels through here —
     * including the SessionExpiryWatchdog's fire(), so a watchdog
     * close during a stuck step follows this same order and can
     * never bypass it.
     */
    fun close(reason: CaptureSessionCloseReason): Boolean {
        val firstClose = synchronized(lock) {
            if (state == CaptureSessionState.CLOSED) {
                false
            } else {
                state = CaptureSessionState.CLOSED
                closeReason = reason
                true
            }
        }
        if (!firstClose) return false
        try {
            frameSource.close()
        } catch (e: Exception) {
            // Best-effort close: the session is closed regardless.
        }
        try {
            projection.stop()
        } catch (e: Exception) {
            // Best-effort stop: the session is closed regardless.
        }
        try {
            onClosed?.invoke(reason)
        } catch (e: Exception) {
            // The close callback must never break the close itself.
        }
        return true
    }
}

/**
 * Single-session guard: at most ONE live CaptureSession exists at a
 * time. acquire() returns the live session when one already exists
 * (no second mint, no second dialog); otherwise it mints through
 * [minter] and keeps the result. A minter that returns null fails
 * closed — acquire() returns null and nothing is stored. After a
 * session is closed, release() drops it so the next plan can mint
 * from a FRESH grant. All operations are synchronized on one lock.
 * A minted session whose frame source never opened (open() failed in
 * the minter) is treated as dead: acquire() closes it with
 * SESSION_FAILED instead of storing it.
 */
class CaptureSessionHolder {
    private val lock = Any()
    private var current: CaptureSession? = null

    /** The live session, or null when none exists / it is closed. */
    fun current(): CaptureSession? = synchronized(lock) {
        val session = current
        if (session != null && session.isLive()) session else null
    }

    /** True when a live session is held right now. */
    fun isLive(): Boolean = current() != null

    /**
     * Returns the live session if one exists; otherwise mints a new one
     * via [minter] and holds it. The minter runs under the holder lock
     * (minting is a fast getMediaProjection call, no I/O wait) so two
     * concurrent acquires can never mint two projections from one grant.
     */
    fun acquire(minter: () -> CaptureSession?): CaptureSession? = synchronized(lock) {
        val live = current
        if (live != null && live.isLive()) return live
        if (live != null) current = null
        val minted = try {
            minter()
        } catch (e: Exception) {
            null
        }
        if (minted != null && minted.isLive() && minted.frameSourceOpen) {
            current = minted
            minted
        } else {
            minted?.close(CaptureSessionCloseReason.SESSION_FAILED)
            current = null
            null
        }
    }

    /**
     * Closes and drops the held session (no-op when none is held).
     * Returns true only when a session was actually held and closed.
     */
    fun release(reason: CaptureSessionCloseReason): Boolean = synchronized(lock) {
        val session = current ?: return false
        current = null
        session.close(reason)
    }
}

/**
 * Activity-side side of the held session. Implemented in
 * CaptureServiceWiring.kt (ActivityCaptureSessionProvider): shows the
 * ONE system dialog for the plan (through the UNCHANGED gate — Gemini's
 * final Round 3 code verdict approved CaptureConsentGate.kt as-is:
 * ensureFreshGrant returns READY when a session is live, so the gate
 * needs no modification to support one session per plan), mints the
 * projection from the granted result, and holds it in a
 * [CaptureSessionHolder] until the engine closes it. The engine only
 * ever calls [openSession] once per plan and [closeSession] in finally.
 * C-041: openSession() also guarantees the Android 14 prerequisite —
 * the mediaProjection foreground service is up (foreground-only mode,
 * the grant is NOT consumed by the legacy seam) — before minting.
 */
interface CaptureSessionProvider {
    /**
     * Opens (or returns the already-live) session for this plan, asking
     * the owner for the plan's ONE consent when needed. Returns null
     * when consent was denied, minting failed, the foreground service
     * could not be raised, the legacy seam already consumed the grant,
     * or the session could not be held — the gate then reports
     * CAPTURE_STOPPED and the engine continues tree-only (see
     * Step.needsVision).
     */
    suspend fun openSession(expectedCaptures: Int): CaptureSession?

    /** The live session, or null when none is held. */
    fun currentSession(): CaptureSession?

    /** Closes and drops the held session (no-op when none is held). */
    fun closeSession(reason: CaptureSessionCloseReason)

    /**
     * C-041: internal reason key for the last openSession() failure
     * ("denied", "foreground-missing", "grant-consumed",
     * "denied-or-failed"), or null when the last open succeeded / no
     * open was attempted. Lets the engine report the TRUE reason for
     * a failed open instead of labelling every failure a denial.
     * Default null for providers that do not track it.
     */
    val lastOpenFailureReason: String?
        get() = null
}

/**
 * Explicit stopped state (ChatGPT mitigation, C-036): the exact text
 * the owner sees when capture is unavailable for any reason (denial,
 * mint failure, timeout, emergency stop, system stop). The engine logs
 * this verbatim and continues with node-tree steps only — the state is
 * never implied by a missing frame. Owned here (not in the gate) so
 * the gate file stays exactly as Gemini's final Round 3 verdict
 * approved it.
 */
const val CAPTURE_STOPPED_MESSAGE: String = "الالتقاط متوقف؛ أكمل بعناصر الواجهة فقط"

/**
 * Pre-start notice (ChatGPT mitigation, C-036): shown/logged BEFORE
 * the plan starts, telling the owner how many captures to expect and
 * that the system dialog appears ONCE for the whole plan. Pure Kotlin.
 */
fun planCaptureNotice(expectedCaptures: Int): String =
    if (expectedCaptures <= 0) {
        "هذه الخطة لا تحتاج إلى التقاط الشاشة — لن تظهر موافقة الالتقاط."
    } else {
        "قبل البدء: هذه الخطة قد تحتاج إلى التقاط الشاشة $expectedCaptures عملية — " +
            "ستظهر موافقة النظام مرة واحدة فقط في البداية، " +
            "وتُغلق جلسة الالتقاط تلقائياً بعد 60 ثانية أو عند انتهاء الخطة."
    }

/**
 * The unsafe-step rule (C-036, ChatGPT mitigation): a step that needs
 * vision (Step.requiresVision, or a CAPTURE_AND_ANALYSE action) must
 * NEVER be attempted blind. When capture is unavailable the step is
 * SKIPPED with a documented reason — it is not executed via the node
 * tree (the tree cannot see canvas/WebView targets), not retried, and
 * not silently dropped: the engine logs "skipped-vision-unavailable",
 * records the step id in RunResult.skippedVisionSteps, and the plan
 * CONTINUES with tree-only steps. If a later step then fails its
 * state check (because the skipped step was load-bearing), rule 5e
 * still stops the plan — skipping never masks a broken plan, it only
 * refuses to act on evidence the agent cannot see.
 * Pure Kotlin: unit-testable without Android (see CaptureSessionTest).
 */
fun shouldSkipForMissingVision(step: Step, captureAvailable: Boolean): Boolean =
    step.needsVision && !captureAvailable

/**
 * C-041 — one vision step that was NOT executed because capture was
 * unavailable. Carried in RunResult.skippedVisionDetails so the owner
 * sees WHICH steps were skipped, not just a count.
 */
data class SkippedVisionStep(
    val id: String,
    val description: String,
    /** Internal reason key (see captureStoppedReasonText for the text). */
    val reason: String
)

/**
 * C-041 — plain-language (Arabic) text for the engine's internal
 * capture-stopped reason keys. Unknown keys fall back to the generic
 * "capture unavailable" text — a reason is never invented, and the
 * fallback never claims a specific cause that was not recorded.
 */
fun captureStoppedReasonText(reason: String?): String =
    when (reason) {
        "denied", "denied-or-failed" -> "رفضتَ موافقة الالتقاط أو فشل منحها"
        "timeout" -> "انتهت مهلة جلسة الالتقاط (60 ثانية)"
        "cap-reached" -> "بلغت الخطة حد طلبات الموافقة"
        "emergency-stop" -> "أوقفتَ الخطة بزر الإيقاف الطارئ"
        "system-stopped" -> "أوقف النظام الالتقاط"
        "session-closed" -> "أُغلقت جلسة الالتقاط قبل تنفيذ الخطوة"
        "foreground-missing" -> "تعذّر تشغيل خدمة الالتقاط الأمامية قبل المنح"
        "grant-consumed" -> "استُهلك إذن الالتقاط من مسار آخر قبل المنح"
        null -> "الالتقاط غير متاح"
        else -> "الالتقاط غير متاح ($reason)"
    }

/**
 * C-041 — refusal-clarity summary (ChatGPT point 2): lists the vision
 * steps that were NOT executed, with their count and their reason, so
 * the run summary can never read as "everything succeeded" when steps
 * were skipped. Empty input yields an empty string (nothing to report).
 * Pure Kotlin: unit-testable without Android.
 */
fun skippedVisionSummary(skipped: List<SkippedVisionStep>): String {
    if (skipped.isEmpty()) return ""
    val listed = skipped.joinToString("، ") { step -> "${step.id} «${step.description}»" }
    val reason = captureStoppedReasonText(skipped.firstOrNull()?.reason)
    return "لم تُنفَّذ ${skipped.size} خطوة تحتاج رؤية: $listed — السبب: $reason."
}

// ---------------------------------------------------------------------------
// C-041 — measurement: RAM / battery as TARGETS, with real measuring code.
// ---------------------------------------------------------------------------

/** One sampled reading (RAM in kB, battery in whole %). Null = unmeasured. */
interface CaptureSessionMeter {
    /** App PSS in kB (ActivityManager), or null when it cannot be read. */
    fun sampleRamKb(): Long?

    /** Battery level in whole % (BatteryManager), or null when unreadable. */
    fun sampleBatteryPercent(): Int?
}

/**
 * Real meter: PSS via ActivityManager.getProcessMemoryInfo (the same
 * number Android Studio's profiler reports for the app), battery via
 * BatteryManager.BATTERY_PROPERTY_CAPACITY (whole % only). Best-effort:
 * every sample returns null instead of throwing.
 */
class AndroidCaptureSessionMeter(private val context: Context) : CaptureSessionMeter {
    override fun sampleRamKb(): Long? {
        return try {
            val activityManager =
                context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val infos = activityManager.getProcessMemoryInfo(intArrayOf(Process.myPid()))
            infos.firstOrNull()?.totalPss?.toLong()
        } catch (e: Exception) {
            null
        }
    }

    override fun sampleBatteryPercent(): Int? {
        return try {
            val batteryManager =
                context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val level = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (level in 0..100) level else null
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * C-041 — one measured capture session: start/end samples plus the
 * session's own counters. The TARGETS are kept separate from the
 * MEASURED values: [withinRamTarget] is null when nothing was measured,
 * and [reportText] always labels the targets as targets. The battery
 * target (<0.2% per 60 s) is BELOW the whole-% resolution of the meter,
 * so a 0-point delta is reported as "below meter resolution", never as
 * a measured 0.0% — a 0 delta proves nothing about a 0.2% target.
 */
data class CaptureSessionMeasurement(
    val durationMs: Long,
    val framesGrabbed: Int,
    val startRamKb: Long?,
    val endRamKb: Long?,
    val startBatteryPercent: Int?,
    val endBatteryPercent: Int?
) {
    /** Peak-approximation: end PSS minus start PSS, in kB (null if unmeasured). */
    val ramDeltaKb: Long?
        get() = if (startRamKb != null && endRamKb != null) endRamKb - startRamKb else null

    /** Battery delta in whole points (null if unmeasured). */
    val batteryDeltaPercent: Int?
        get() = if (startBatteryPercent != null && endBatteryPercent != null) {
            endBatteryPercent - startBatteryPercent
        } else {
            null
        }

    /**
     * C-043 (c) — True when the session's own RAM cost fits the target:
     * the DELTA (end PSS minus start PSS) is at most the top of the
     * target range (28 MB). The old code compared the END PSS of the
     * WHOLE app (800–1500+ MB) against 20–28 MB, so it returned false
     * for every real session — the measurement could never pass. Only
     * the 28 MB ceiling binds: a delta below the range's bottom
     * (20 MB) is SUCCESS, not failure — a 5 MB session is well
     * within target, not outside it. Null when nothing was measured.
     */
    fun withinRamTarget(): Boolean? {
        val deltaMb = ramDeltaKb?.let { it / 1024 } ?: return null
        return deltaMb <= CAPTURE_SESSION_RAM_TARGET_MB.last
    }

    /** One audit line: measured values + targets, labelled as such. */
    fun reportText(): String {
        val ramText = if (endRamKb != null) {
            "ذاكرة نهاية الجلسة ${endRamKb / 1024} MB (الهدف ${CAPTURE_SESSION_RAM_TARGET_MB.first}–${CAPTURE_SESSION_RAM_TARGET_MB.last} MB)"
        } else {
            "الذاكرة غير مقاسة (الهدف ${CAPTURE_SESSION_RAM_TARGET_MB.first}–${CAPTURE_SESSION_RAM_TARGET_MB.last} MB)"
        }
        val batteryText = if (batteryDeltaPercent != null) {
            if (batteryDeltaPercent == 0) {
                "تغيّر البطارية 0 نقطة خلال ${durationMs / 1000} ثانية — دون دقة المقياس (نسبة صحيحة فقط)؛ لا يثبت بلوغ هدف <${CAPTURE_SESSION_BATTERY_TARGET_PERCENT_PER_60S}%"
            } else {
                "تغيّر البطارية $batteryDeltaPercent نقطة خلال ${durationMs / 1000} ثانية (الهدف <${CAPTURE_SESSION_BATTERY_TARGET_PERCENT_PER_60S}% لكل 60 ثانية)"
            }
        } else {
            "البطارية غير مقاسة (الهدف <${CAPTURE_SESSION_BATTERY_TARGET_PERCENT_PER_60S}% لكل 60 ثانية)"
        }
        return "قياس جلسة الالتقاط: $framesGrabbed إطاراً في ${durationMs / 1000} ثانية؛ $ramText؛ $batteryText."
    }
}

// ---------------------------------------------------------------------------
// C-041 — second-createVirtualDisplay experiment (dispute settler).
// ---------------------------------------------------------------------------

/** Outcome of calling createVirtualDisplay() a SECOND time on one projection. */
enum class SecondVirtualDisplayOutcome {
    /** The second display was created (no exception). */
    SUCCESS,

    /** SecurityException — the Android 14 behaviour the design assumes. */
    SECURITY_EXCEPTION,

    /** Some other exception (class + message recorded). */
    OTHER_FAILURE,

    /** No grant was obtained, so the attempt never ran. */
    NO_GRANT
}

/**
 * Recorded result of the instrumented experiment
 * (SecondVirtualDisplayExperimentTest): the outcome, the exception's
 * class + text when one was thrown, and the device it ran on. Pure
 * Kotlin so the formatting is unit-testable; the Android test fills it.
 */
data class SecondVirtualDisplayResult(
    val outcome: SecondVirtualDisplayOutcome,
    val exceptionClass: String?,
    val exceptionMessage: String?,
    val deviceModel: String,
    val androidSdk: Int
)

/**
 * One human-readable record of the experiment result, for the audit
 * log and the C-041 device-test report. States the outcome and the
 * exception text verbatim when there is one; never claims more than
 * the single run observed.
 */
fun formatSecondVirtualDisplayResult(result: SecondVirtualDisplayResult): String {
    val header = "تجربة createVirtualDisplay الثانية على ${result.deviceModel} (SDK ${result.androidSdk}): "
    return when (result.outcome) {
        SecondVirtualDisplayOutcome.SUCCESS ->
            header + "نجحت — أُنشئ عرض افتراضي ثانٍ على نفس الـ projection دون استثناء."
        SecondVirtualDisplayOutcome.SECURITY_EXCEPTION ->
            header + "SecurityException — ${result.exceptionMessage ?: "بلا نص"}."
        SecondVirtualDisplayOutcome.OTHER_FAILURE ->
            header + "${result.exceptionClass ?: "استثناء"} — ${result.exceptionMessage ?: "بلا نص"}."
        SecondVirtualDisplayOutcome.NO_GRANT ->
            header + "لم تُمنح الموافقة — لم تُجرَّب المحاولة."
    }
}
