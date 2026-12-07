package com.musa.ai

import android.graphics.Bitmap
import com.musa.ai.control.CaptureSession
import com.musa.ai.control.CaptureSessionCloseReason
import com.musa.ai.control.CaptureSessionState
import com.musa.ai.control.FrameSource
import com.musa.ai.control.HeldProjection
import com.musa.ai.control.SessionExpiryWatchdog
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-044 — SessionExpiryWatchdogTest: pure JVM unit tests, no Android.
 * The watchdog is pure Kotlin over CaptureSession's public API, so its
 * whole contract is testable here with fakes and a SHORT test cap
 * (200-500 ms) — no test ever waits 60 s.
 * What is proved:
 *   (a) the watchdog closes the session at the cap DURING a stuck step
 *       (the step is still running when the close lands);
 *   (b) double close is harmless — the projection stops exactly once,
 *       the first close reason is kept, and a watchdog firing into an
 *       already-closed session reports nothing;
 *   (c) normal completion cancels the watchdog without closing early —
 *       the session stays live past the cap once cancelled;
 *   (d) the watchdog never fires before the cap;
 *   (e) starting twice fires only once.
 * The engine wiring (run() starts the watchdog, cancels it in finally,
 * records sessionForceClosedAtCap) is NOT covered here: the engine
 * needs MusaAccessibilityService, an Android service; it needs the
 * on-device test. What IS covered is every guarantee the engine
 * relies on: independent fire, at-most-once, idempotent close, clean
 * cancel.
 */
class SessionExpiryWatchdogTest {

    /** Fake projection: counts stop() calls; never touches Android. */
    private class FakeProjection : HeldProjection {
        var stops: Int = 0
            private set

        override fun stop() {
            stops++
        }
    }

    /** Fake frame source: counts open()/close(); grabs never return a frame. */
    private class FakeFrameSource : FrameSource {
        var opens: Int = 0
            private set
        var closes: Int = 0
            private set

        override fun open(): Boolean {
            opens++
            return true
        }

        override fun grabFrame(): Bitmap? = null

        override fun close() {
            closes++
        }
    }

    private fun newSession(
        maxSessionMs: Long,
        projection: FakeProjection = FakeProjection(),
        source: FakeFrameSource = FakeFrameSource()
    ): CaptureSession {
        val session = CaptureSession(
            projection = projection,
            frameSource = source,
            maxSessionMs = maxSessionMs
        )
        assertTrue(session.open())
        return session
    }

    @Test
    fun watchdog_closesSessionAtCap_duringStuckStep() = runBlocking {
        val projection = FakeProjection()
        val source = FakeFrameSource()
        val session = newSession(maxSessionMs = 200L, projection = projection, source = source)
        val fired = CompletableDeferred<CaptureSession>()
        val watchdog = SessionExpiryWatchdog(session, this) { fired.complete(it) }
        watchdog.start()
        // A step that never returns before the cap (a 90 s step, shortened).
        val stuckStep = launch { delay(10_000L) }
        withTimeout(5_000L) { fired.await() }
        assertFalse("the stuck step was still running when the watchdog fired", stuckStep.isCompleted)
        assertEquals(CaptureSessionState.CLOSED, session.state)
        assertEquals(CaptureSessionCloseReason.TIMEOUT, session.closeReason)
        assertTrue(watchdog.hasFired)
        assertEquals("projection stopped exactly once", 1, projection.stops)
        assertEquals("frame source closed exactly once", 1, source.closes)
        stuckStep.cancel()
    }

    @Test
    fun doubleClose_isHarmless_andWatchdogFireAfterManualClose_reportsNothing() = runBlocking {
        val projection = FakeProjection()
        val source = FakeFrameSource()
        val session = newSession(maxSessionMs = 200L, projection = projection, source = source)
        val expiredCalls = AtomicInteger(0)
        val watchdog = SessionExpiryWatchdog(session, this) { expiredCalls.incrementAndGet() }
        watchdog.start()
        // The engine finally block wins the race: normal end closes first.
        assertTrue("first close closes", session.close(CaptureSessionCloseReason.PLAN_END))
        assertFalse("second close is a no-op", session.close(CaptureSessionCloseReason.TIMEOUT))
        delay(500L)
        assertEquals("watchdog firing into a closed session reports nothing", 0, expiredCalls.get())
        assertFalse(watchdog.hasFired)
        assertEquals("first close reason is kept", CaptureSessionCloseReason.PLAN_END, session.closeReason)
        assertEquals("projection stopped exactly once", 1, projection.stops)
        assertEquals("frame source closed exactly once", 1, source.closes)
    }

    @Test
    fun normalCompletion_cancelsWatchdog_withoutClosingEarly() = runBlocking {
        val session = newSession(maxSessionMs = 300L)
        val expiredCalls = AtomicInteger(0)
        val watchdog = SessionExpiryWatchdog(session, this) { expiredCalls.incrementAndGet() }
        watchdog.start()
        delay(50L)
        // Normal plan end: cancel before the cap.
        watchdog.cancel()
        assertTrue(session.isLive())
        assertFalse(watchdog.isRunning)
        delay(600L)
        // CI #131: past the cap the session is expired, so isLive()
        // is false by design even though nothing closed it — the
        // watchdog's promise is "never CLOSED the session", which is
        // a state check, not a liveness check.
        assertEquals("cancelled watchdog never closed the session, even past the cap", CaptureSessionState.LIVE, session.state)
        assertEquals(0, expiredCalls.get())
        assertFalse(watchdog.hasFired)
        assertTrue("the plan's own finally close still works", session.close(CaptureSessionCloseReason.PLAN_END))
    }

    @Test
    fun watchdog_doesNotFireBeforeCap() = runBlocking {
        val session = newSession(maxSessionMs = 500L)
        val expiredCalls = AtomicInteger(0)
        val watchdog = SessionExpiryWatchdog(session, this) { expiredCalls.incrementAndGet() }
        watchdog.start()
        delay(150L)
        assertTrue(session.isLive())
        assertFalse(watchdog.hasFired)
        assertEquals(0, expiredCalls.get())
        watchdog.cancel()
        assertTrue(session.close(CaptureSessionCloseReason.PLAN_END))
    }

    @Test
    fun startTwice_firesOnlyOnce() = runBlocking {
        val session = newSession(maxSessionMs = 200L)
        val expiredCalls = AtomicInteger(0)
        val watchdog = SessionExpiryWatchdog(session, this) { expiredCalls.incrementAndGet() }
        watchdog.start()
        watchdog.start()
        delay(500L)
        assertEquals(1, expiredCalls.get())
        assertTrue(watchdog.hasFired)
        assertEquals(CaptureSessionCloseReason.TIMEOUT, session.closeReason)
    }
}
