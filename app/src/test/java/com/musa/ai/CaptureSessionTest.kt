package com.musa.ai

import com.musa.ai.control.CAPTURE_SESSION_BATTERY_TARGET_PERCENT_PER_60S
import com.musa.ai.control.CAPTURE_SESSION_MAX_MS
import com.musa.ai.control.CAPTURE_SESSION_RAM_TARGET_MB
import com.musa.ai.control.CAPTURE_STOPPED_MESSAGE
import com.musa.ai.control.CaptureSession
import com.musa.ai.control.CaptureSessionCloseReason
import com.musa.ai.control.CaptureSessionHolder
import com.musa.ai.control.CaptureSessionMeasurement
import com.musa.ai.control.CaptureSessionState
import com.musa.ai.control.FrameSource
import com.musa.ai.control.HeldProjection
import com.musa.ai.control.SecondVirtualDisplayOutcome
import com.musa.ai.control.SecondVirtualDisplayResult
import com.musa.ai.control.SkippedVisionStep
import com.musa.ai.control.Step
import com.musa.ai.control.StepAction
import com.musa.ai.control.SessionExpiryWatchdog
import com.musa.ai.control.captureStoppedReasonText
import com.musa.ai.control.formatSecondVirtualDisplayResult
import com.musa.ai.control.needsVision
import com.musa.ai.control.planCaptureNotice
import com.musa.ai.control.shouldSkipForMissingVision
import com.musa.ai.control.skippedVisionSummary
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-036 + C-041 — CaptureSessionTest: pure JVM unit tests, no Android.
 * The session hides the framework types behind HeldProjection /
 * FrameSource, so its whole lifecycle is testable here with fakes
 * (the real adapters — AndroidHeldProjection and
 * VirtualDisplayFrameSource — are thin wrappers over framework calls
 * and need the on-device protocol in C-041_CAPTURE_SESSION_TEST.md).
 * C-041 changes under test: ONE VirtualDisplay + ImageReader opened
 * at session start (FakeFrameSource counts open()/close()), closed
 * together with the projection in EVERY close path; the lazy-60 s
 * close at every check point; refusal-clarity summaries; RAM/battery
 * targets recorded as targets with real measuring code; the
 * second-createVirtualDisplay experiment formatter.
 * The engine path (run -> provider -> session -> skip rule) is NOT
 * covered here: MusaAccessibilityService is an Android service and
 * cannot be faked on the JVM; it needs the on-device test. What IS
 * covered here is every pure decision the engine relies on: the
 * single-session guard, open/close/timeout/emergency-stop, the
 * unsafe-step skip rule, and the pre-start notice / stopped texts.
 * F-3 adds the session-level close-order tests: frame source before
 * projection stop, the watchdog funnelling through the same order,
 * close during a pending grab, and close not blocked by a parked
 * grabber (see the F-3 section at the end of this file).
 */
class CaptureSessionTest {

    /** Fake projection: counts stop() calls; never touches Android. */
    private class FakeProjection : HeldProjection {
        var stops: Int = 0
            private set

        override fun stop() {
            stops++
        }
    }

    /**
     * Fake frame source: counts open()/grabFrame()/close() calls.
     * C-041: open() is the single-display creation point — [openReturns]
     * lets a test simulate a failed createVirtualDisplay().
     */
    private class FakeFrameSource(var openReturns: Boolean = true) : FrameSource {
        var opens: Int = 0
            private set
        var grabs: Int = 0
            private set
        var closes: Int = 0
            private set

        override fun open(): Boolean {
            opens++
            return openReturns
        }

        override fun grabFrame(): android.graphics.Bitmap? {
            grabs++
            return null
        }

        override fun close() {
            closes++
        }
    }

    /** Controllable clock for the 60 s cap (starts at t=1000 ms). */
    private class FakeClock(var nowMs: Long = 1_000L) {
        fun clock(): Long = nowMs
    }

    private fun newSession(
        projection: FakeProjection = FakeProjection(),
        source: FakeFrameSource = FakeFrameSource(),
        clock: FakeClock = FakeClock(),
        maxSessionMs: Long = CAPTURE_SESSION_MAX_MS,
        closedReasons: MutableList<CaptureSessionCloseReason>? = null,
        openNow: Boolean = true
    ): CaptureSession {
        val session = CaptureSession(
            projection = projection,
            frameSource = source,
            clock = { clock.clock() },
            maxSessionMs = maxSessionMs,
            onClosed = { reason -> closedReasons?.add(reason) }
        )
        if (openNow) session.open()
        return session
    }

    @Test
    fun acquire_returnsSameLiveSession_andMintsOnlyOnce() {
        val holder = CaptureSessionHolder()
        var mints = 0
        val minter = {
            mints++
            newSession()
        }
        val first = holder.acquire(minter)
        val second = holder.acquire(minter)
        assertTrue(first != null)
        assertSame(first, second)
        assertEquals(1, mints)
        assertTrue(holder.isLive())
        assertSame(first, holder.current())
    }

    @Test
    fun acquire_minterFailure_failsClosed_returnsNullAndHoldsNothing() {
        val holder = CaptureSessionHolder()
        assertNull(holder.acquire { null })
        assertFalse(holder.isLive())
        assertNull(holder.current())
        // A later acquire with a working minter still succeeds.
        assertTrue(holder.acquire { newSession() } != null)
    }

    @Test
    fun acquire_sessionWhoseFrameSourceFailedToOpen_isRejectedAndClosed() {
        val holder = CaptureSessionHolder()
        val source = FakeFrameSource(openReturns = false)
        val session = newSession(source = source, openNow = false)
        assertFalse(session.open())
        assertNull(holder.acquire { session })
        assertFalse(holder.isLive())
        // The rejected session was closed (frame source + projection).
        assertEquals(CaptureSessionState.CLOSED, session.state)
        assertEquals(CaptureSessionCloseReason.SESSION_FAILED, session.closeReason)
        assertEquals(1, source.closes)
    }

    @Test
    fun acquire_afterClose_mintsFreshSession() {
        val holder = CaptureSessionHolder()
        var mints = 0
        val first = holder.acquire { mints++; newSession() }
        assertTrue(holder.release(CaptureSessionCloseReason.PLAN_END))
        assertFalse(holder.isLive())
        val second = holder.acquire { mints++; newSession() }
        assertEquals(2, mints)
        assertNotSame(first, second)
        assertTrue(second?.isLive() == true)
    }

    @Test
    fun release_withNoSession_isNoop() {
        val holder = CaptureSessionHolder()
        assertFalse(holder.release(CaptureSessionCloseReason.PLAN_END))
    }

    @Test
    fun release_closesFrameSourceAndProjectionExactlyOnce() {
        val holder = CaptureSessionHolder()
        val projection = FakeProjection()
        val source = FakeFrameSource()
        holder.acquire { newSession(projection = projection, source = source) }
        assertTrue(holder.release(CaptureSessionCloseReason.PLAN_END))
        assertEquals(1, source.closes)
        assertEquals(1, projection.stops)
    }

    @Test
    fun open_isIdempotent_createsDisplayOnce() {
        val source = FakeFrameSource()
        val session = newSession(source = source, openNow = false)
        assertTrue(session.open())
        assertTrue(session.open())
        assertEquals(1, source.opens)
        assertTrue(session.frameSourceOpen)
    }

    @Test
    fun open_failure_reportsFalse_andCloseStillReleasesOnce() {
        val projection = FakeProjection()
        val source = FakeFrameSource(openReturns = false)
        val session = newSession(projection = projection, source = source, openNow = false)
        assertFalse(session.open())
        assertFalse(session.frameSourceOpen)
        assertTrue(session.close(CaptureSessionCloseReason.SESSION_FAILED))
        assertEquals(1, source.opens)
        assertEquals(1, source.closes)
        assertEquals(1, projection.stops)
    }

    @Test
    fun captureFrame_delegatesToSource_whileLive() {
        val source = FakeFrameSource()
        val session = newSession(source = source)
        assertTrue(session.isLive())
        assertNull(session.captureFrame())
        assertEquals(1, source.grabs)
        assertEquals(1, source.opens)
        assertTrue(session.isLive())
        assertEquals(0, session.framesGrabbed)
    }

    @Test
    fun captureFrame_beforeOpen_returnsNullWithoutGrabbing() {
        val source = FakeFrameSource()
        val session = newSession(source = source, openNow = false)
        assertNull(session.captureFrame())
        assertEquals(0, source.grabs)
        assertEquals(0, source.opens)
    }

    @Test
    fun captureFrame_afterClose_doesNotTouchSource() {
        val source = FakeFrameSource()
        val session = newSession(source = source)
        assertTrue(session.close(CaptureSessionCloseReason.PLAN_END))
        val grabsBefore = source.grabs
        assertNull(session.captureFrame())
        assertEquals(grabsBefore, source.grabs)
        assertEquals(1, source.closes)
    }

    @Test
    fun close_isIdempotent_stopsProjectionOnce_closesSourceOnce_firesOnClosedOnce() {
        val projection = FakeProjection()
        val source = FakeFrameSource()
        val closed = mutableListOf<CaptureSessionCloseReason>()
        val session = newSession(projection = projection, source = source, closedReasons = closed)
        assertTrue(session.close(CaptureSessionCloseReason.PLAN_END))
        assertFalse(session.close(CaptureSessionCloseReason.PLAN_END))
        assertEquals(1, projection.stops)
        assertEquals(1, source.closes)
        assertEquals(listOf(CaptureSessionCloseReason.PLAN_END), closed)
        assertEquals(CaptureSessionState.CLOSED, session.state)
        assertEquals(CaptureSessionCloseReason.PLAN_END, session.closeReason)
    }

    /**
     * C-041 (ChatGPT point 1): EVERY close path releases the single
     * display/reader AND stops the projection exactly once — plan end,
     * timeout, emergency stop, system stop, session failure.
     */
    @Test
    fun close_everyReason_closesSourceAndProjectionExactlyOnce() {
        for (reason in CaptureSessionCloseReason.values()) {
            val projection = FakeProjection()
            val source = FakeFrameSource()
            val closed = mutableListOf<CaptureSessionCloseReason>()
            val session = newSession(projection = projection, source = source, closedReasons = closed)
            assertTrue("first close with $reason", session.close(reason))
            assertFalse("second close with $reason", session.close(reason))
            assertEquals("source closes for $reason", 1, source.closes)
            assertEquals("projection stops for $reason", 1, projection.stops)
            assertEquals("onClosed once for $reason", listOf(reason), closed)
        }
    }

    @Test
    fun timeout_captureFrameClosesSessionWithTimeout() {
        val clock = FakeClock()
        val projection = FakeProjection()
        val source = FakeFrameSource()
        val closed = mutableListOf<CaptureSessionCloseReason>()
        val session = newSession(projection = projection, source = source, clock = clock, closedReasons = closed)
        clock.nowMs += CAPTURE_SESSION_MAX_MS
        assertTrue(session.isExpired())
        assertEquals(0L, session.remainingMs())
        assertNull(session.captureFrame())
        assertEquals(CaptureSessionState.CLOSED, session.state)
        assertEquals(CaptureSessionCloseReason.TIMEOUT, session.closeReason)
        assertEquals(listOf(CaptureSessionCloseReason.TIMEOUT), closed)
        assertEquals(1, projection.stops)
        assertEquals(1, source.closes)
        assertEquals(0, source.grabs)
    }

    @Test
    fun timeout_justBeforeCap_stillLive_justAfterCap_expired() {
        val clock = FakeClock()
        val session = newSession(clock = clock)
        clock.nowMs += CAPTURE_SESSION_MAX_MS - 1
        assertTrue(session.isLive())
        assertFalse(session.isExpired())
        clock.nowMs += 1
        assertTrue(session.isExpired())
        assertFalse(session.isLive())
    }

    @Test
    fun checkExpiry_atStepBoundary_closesOnce() {
        val clock = FakeClock()
        val session = newSession(clock = clock)
        assertFalse(session.checkExpiry())
        clock.nowMs += CAPTURE_SESSION_MAX_MS + 5_000L
        assertTrue(session.checkExpiry())
        assertFalse(session.checkExpiry())
        assertEquals(CaptureSessionCloseReason.TIMEOUT, session.closeReason)
    }

    @Test
    fun checkExpiry_afterLongWait_closesSourceToo() {
        // C-041: the lazy check is the close point for long waits
        // (retry backoff / suspended step) — the source must close here,
        // not only at plan end.
        val clock = FakeClock()
        val source = FakeFrameSource()
        val session = newSession(source = source, clock = clock)
        clock.nowMs += CAPTURE_SESSION_MAX_MS + 30_000L
        assertTrue(session.checkExpiry())
        assertEquals(1, source.closes)
        assertEquals(CaptureSessionState.CLOSED, session.state)
    }

    @Test
    fun emergencyStop_close_blocksFurtherFrames() {
        val source = FakeFrameSource()
        val session = newSession(source = source)
        assertTrue(session.close(CaptureSessionCloseReason.EMERGENCY_STOP))
        assertNull(session.captureFrame())
        assertEquals(0, source.grabs)
        assertEquals(CaptureSessionCloseReason.EMERGENCY_STOP, session.closeReason)
    }

    @Test
    fun systemStop_closeReason_recorded() {
        val session = newSession()
        session.close(CaptureSessionCloseReason.SYSTEM_STOPPED)
        assertEquals(CaptureSessionCloseReason.SYSTEM_STOPPED, session.closeReason)
        assertFalse(session.isLive())
    }

    @Test
    fun remainingMs_countsDownFromCap() {
        val clock = FakeClock()
        val session = newSession(clock = clock)
        assertEquals(CAPTURE_SESSION_MAX_MS, session.remainingMs())
        clock.nowMs += 10_000L
        assertEquals(CAPTURE_SESSION_MAX_MS - 10_000L, session.remainingMs())
    }

    @Test
    fun shouldSkip_visionStepWithoutCapture_isSkipped() {
        val vision = Step(
            id = "s1", description = "اضغط زراً مرسوماً",
            action = StepAction.TAP_TEXT, requiresVision = true
        )
        assertTrue(shouldSkipForMissingVision(vision, captureAvailable = false))
        assertFalse(shouldSkipForMissingVision(vision, captureAvailable = true))
    }

    @Test
    fun shouldSkip_captureActionWithoutFlag_needsVisionToo() {
        val capture = Step(
            id = "s1", description = "حلّل الشاشة",
            action = StepAction.CAPTURE_AND_ANALYSE
        )
        assertTrue(capture.needsVision)
        assertTrue(shouldSkipForMissingVision(capture, captureAvailable = false))
        assertFalse(shouldSkipForMissingVision(capture, captureAvailable = true))
    }

    @Test
    fun shouldSkip_treeStepWithoutCapture_isNeverSkipped() {
        val tree = Step(
            id = "s1", description = "افتح الإعدادات",
            action = StepAction.OPEN_APP, targetText = "com.android.settings"
        )
        assertFalse(tree.needsVision)
        assertFalse(shouldSkipForMissingVision(tree, captureAvailable = false))
        assertFalse(shouldSkipForMissingVision(tree, captureAvailable = true))
    }

    @Test
    fun planCaptureNotice_countsExpectedCaptures_andPromisesOneDialog() {
        val notice = planCaptureNotice(3)
        assertTrue(notice.contains("3"))
        assertTrue(notice.contains("مرة واحدة"))
        assertTrue(notice.contains("60"))
    }

    @Test
    fun planCaptureNotice_zeroCaptures_promisesNoDialog() {
        val notice = planCaptureNotice(0)
        assertTrue(notice.contains("لا تحتاج"))
    }

    @Test
    fun captureStoppedMessage_isExactExplicitState() {
        assertEquals("الالتقاط متوقف؛ أكمل بعناصر الواجهة فقط", CAPTURE_STOPPED_MESSAGE)
    }

    // --- C-041: refusal clarity (ChatGPT point 2) ---

    @Test
    fun skippedVisionSummary_listsStepsWithCountAndReason() {
        val skipped = listOf(
            SkippedVisionStep("s2", "اضغط زر الدفع المرسوم", "denied-or-failed"),
            SkippedVisionStep("s5", "حلّل شاشة السلة", "denied-or-failed")
        )
        val summary = skippedVisionSummary(skipped)
        assertTrue(summary.contains("2"))
        assertTrue(summary.contains("s2"))
        assertTrue(summary.contains("اضغط زر الدفع المرسوم"))
        assertTrue(summary.contains("s5"))
        assertTrue(summary.contains("حلّل شاشة السلة"))
        assertTrue(summary.contains("السبب"))
        assertTrue(summary.contains("رفضتَ موافقة الالتقاط"))
    }

    @Test
    fun skippedVisionSummary_empty_isEmpty() {
        assertEquals("", skippedVisionSummary(emptyList()))
    }

    @Test
    fun skippedVisionSummary_timeoutReason_namesTimeout() {
        val summary = skippedVisionSummary(
            listOf(SkippedVisionStep("s3", "حلّل الشاشة", "timeout"))
        )
        assertTrue(summary.contains("60 ثانية"))
    }

    @Test
    fun captureStoppedReasonText_mapsKnownKeys_andFallsBack() {
        assertTrue(captureStoppedReasonText("timeout").contains("60 ثانية"))
        assertTrue(captureStoppedReasonText("emergency-stop").contains("الإيقاف الطارئ"))
        assertTrue(captureStoppedReasonText("system-stopped").contains("النظام"))
        assertTrue(captureStoppedReasonText("cap-reached").contains("حد طلبات"))
        assertTrue(captureStoppedReasonText(null).contains("غير متاح"))
        assertTrue(captureStoppedReasonText("foreground-missing").contains("الأمامية"))
        assertTrue(captureStoppedReasonText("grant-consumed").contains("مسار آخر"))
        // Unknown keys fall back to the generic text, never invent a cause.
        assertTrue(captureStoppedReasonText("something-new").contains("غير متاح"))
    }

    // --- C-041: RAM / battery as MEASUREMENT TARGETS (ChatGPT point 3) ---

    @Test
    fun measurementTargets_areRecordedAsTargetsNotFacts() {
        assertEquals(20..28, CAPTURE_SESSION_RAM_TARGET_MB)
        assertEquals(0.2, CAPTURE_SESSION_BATTERY_TARGET_PERCENT_PER_60S, 0.0)
    }

    @Test
    fun measurement_withinRamTarget_usesRamDelta() {
        // C-043: the predicate is the session's RAM DELTA (end PSS minus
        // start PSS), at most the 28 MB ceiling — NOT the whole-app end
        // PSS (800–1500+ MB), which made the old check fail every real
        // session. Delta 24 MB (inside the 20–28 MB planning range).
        val inside = CaptureSessionMeasurement(60_000L, 3, 800 * 1024L, 824 * 1024L, 80, 80)
        assertEquals(true, inside.withinRamTarget())
        // Delta 5 MB — below the range's bottom — is SUCCESS, not
        // failure: only the 28 MB ceiling binds.
        val small = CaptureSessionMeasurement(60_000L, 3, 800 * 1024L, 805 * 1024L, 80, 80)
        assertEquals(true, small.withinRamTarget())
        // Delta 32 MB — above the 28 MB ceiling — fails.
        val outside = CaptureSessionMeasurement(60_000L, 3, 800 * 1024L, 832 * 1024L, 80, 80)
        assertEquals(false, outside.withinRamTarget())
        // A large whole-app end PSS (1510 MB) with a small session delta
        // (10 MB) passes: the session is measured, not the app.
        val bigAppSmallSession =
            CaptureSessionMeasurement(60_000L, 3, 1_500 * 1024L, 1_510 * 1024L, 80, 80)
        assertEquals(true, bigAppSmallSession.withinRamTarget())
        val unmeasured = CaptureSessionMeasurement(60_000L, 3, null, null, null, null)
        assertNull(unmeasured.withinRamTarget())
    }

    @Test
    fun measurement_report_labelsTargetsAndMeasuredValues() {
        val measured = CaptureSessionMeasurement(60_000L, 3, 100_000L, 24 * 1024L, 80, 80)
        val text = measured.reportText()
        assertTrue(text.contains("24 MB"))
        assertTrue(text.contains("الهدف 20–28 MB"))
        assertTrue(text.contains("3 إطاراً"))
        // A 0-point battery delta must NOT be reported as a measured 0.0%.
        assertTrue(text.contains("دون دقة المقياس"))
        assertFalse(text.contains("0.0%"))
    }

    @Test
    fun measurement_unmeasured_reportSaysSo() {
        val text = CaptureSessionMeasurement(5_000L, 0, null, null, null, null).reportText()
        assertTrue(text.contains("غير مقاسة"))
    }

    // --- C-041: second-createVirtualDisplay experiment formatter ---

    @Test
    fun secondVirtualDisplay_success_isRecordedAsSuccess() {
        val text = formatSecondVirtualDisplayResult(
            SecondVirtualDisplayResult(
                SecondVirtualDisplayOutcome.SUCCESS, null, null, "Honor 600 Pro", 34
            )
        )
        assertTrue(text.contains("نجحت"))
        assertTrue(text.contains("Honor 600 Pro"))
    }

    @Test
    fun secondVirtualDisplay_securityException_keepsExceptionText() {
        val text = formatSecondVirtualDisplayResult(
            SecondVirtualDisplayResult(
                SecondVirtualDisplayOutcome.SECURITY_EXCEPTION,
                "java.lang.SecurityException",
                "MediaProjection has already created a VirtualDisplay",
                "Honor 600 Pro", 34
            )
        )
        assertTrue(text.contains("SecurityException"))
        assertTrue(text.contains("MediaProjection has already created a VirtualDisplay"))
    }

    @Test
    fun secondVirtualDisplay_noGrant_isRecordedNotFailed() {
        val text = formatSecondVirtualDisplayResult(
            SecondVirtualDisplayResult(
                SecondVirtualDisplayOutcome.NO_GRANT, null, null, "Honor 600 Pro", 34
            )
        )
        assertTrue(text.contains("لم تُمنح الموافقة"))
    }

    // --- F-3 (Round 6, س3): safe four-step close order ---
    //
    // What these tests CAN prove on the JVM: the session-level order
    // (frame source released before MediaProjection.stop(), step 4),
    // that the watchdog's close funnels through that same order, that
    // a close landing during a pending grab hands out no frame and
    // stops the projection exactly once, and that close() is not
    // blocked by a grab parked on its frame signal (the observable
    // side of countDown() running outside the lock, step 2).
    // What they CANNOT prove on the JVM: the ImageReader-level mutual
    // exclusion inside VirtualDisplayFrameSource (the same lock
    // between grabFrame()'s acquireLatestImage() … image.close() and
    // close()'s setOnImageAvailableListener(null, null) +
    // ImageReader.close(), step 3) — that code needs the framework
    // ImageReader / VirtualDisplay / Bitmap and only runs on-device.
    // Its proof gate stays the on-device protocol on MagicOS 11, as
    // with the rest of C-041. These tests pin the contract around it
    // so a future change cannot silently reorder the teardown.

    @Test
    fun f3_close_releasesFrameSourceBeforeStoppingProjection() {
        val events = mutableListOf<String>()
        val projection = object : HeldProjection {
            override fun stop() {
                events.add("projection.stop")
            }
        }
        val source = object : FrameSource {
            override fun open(): Boolean = true
            override fun grabFrame(): android.graphics.Bitmap? = null
            override fun close() {
                events.add("source.close")
            }
        }
        val session = CaptureSession(
            projection = projection, frameSource = source, clock = { 1_000L }
        )
        assertTrue(session.open())
        assertTrue(session.close(CaptureSessionCloseReason.PLAN_END))
        // F-3 step (4): MediaProjection.stop() runs LAST, after the
        // frame source (VirtualDisplay + ImageReader) is released.
        assertEquals(listOf("source.close", "projection.stop"), events)
    }

    @Test
    fun f3_watchdogClose_usesSameOrderedClose() = runBlocking {
        val events = mutableListOf<String>()
        val projection = object : HeldProjection {
            override fun stop() {
                events.add("projection.stop")
            }
        }
        val source = object : FrameSource {
            override fun open(): Boolean = true
            override fun grabFrame(): android.graphics.Bitmap? = null
            override fun close() {
                events.add("source.close")
            }
        }
        // Short test cap (200 ms): the watchdog fires while a step
        // would still be running, exactly like the 60 s cap mid-step.
        // CI #131: no frozen clock — the watchdog's fire() only closes
        // when isExpired() is true, and a frozen clock never expires,
        // so the watchdog could never fire. The real clock (default)
        // is what the other watchdog tests use.
        val session = CaptureSession(
            projection = projection, frameSource = source,
            maxSessionMs = 200L
        )
        assertTrue(session.open())
        val fired = CompletableDeferred<CaptureSession>()
        val watchdog = SessionExpiryWatchdog(session, this) { fired.complete(it) }
        watchdog.start()
        val firedSession = withTimeout(5_000L) { fired.await() }
        assertSame(session, firedSession)
        assertEquals(CaptureSessionCloseReason.TIMEOUT, session.closeReason)
        assertTrue(watchdog.hasFired)
        // The watchdog's only close path is session.close() — it must
        // follow the same F-3 order, never bypass it.
        assertEquals(listOf("source.close", "projection.stop"), events)
    }

    /**
     * F-3 harness: a live session whose fake frame source blocks
     * inside grabFrame() until [releaseGrab] is counted down — the
     * JVM model of a grab parked on its frame signal (or inside its
     * read) when close() lands from another thread.
     */
    private class PendingGrabHarness {
        val grabStarted = CountDownLatch(1)
        val releaseGrab = CountDownLatch(1)
        val grabDone = CountDownLatch(1)
        val projection = FakeProjection()
        val grabResult = AtomicReference<android.graphics.Bitmap?>()
        val grabError = AtomicReference<Throwable?>()
        var sourceCloses: Int = 0
            private set
        val session: CaptureSession

        init {
            val source = object : FrameSource {
                override fun open(): Boolean = true

                override fun grabFrame(): android.graphics.Bitmap? {
                    grabStarted.countDown()
                    releaseGrab.await(10, TimeUnit.SECONDS)
                    return null
                }

                override fun close() {
                    sourceCloses++
                }
            }
            session = CaptureSession(
                projection = projection, frameSource = source, clock = { 1_000L }
            )
            assertTrue(session.open())
        }

        fun startGrab() {
            Thread {
                try {
                    grabResult.set(session.captureFrame())
                } catch (e: Throwable) {
                    grabError.set(e)
                } finally {
                    grabDone.countDown()
                }
            }.start()
        }

        fun finishGrab() {
            releaseGrab.countDown()
            assertTrue("grab thread must finish after release", grabDone.await(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun f3_closeDuringPendingGrab_returnsNoFrame_andStopsProjectionOnce() {
        val harness = PendingGrabHarness()
        harness.startGrab()
        assertTrue(harness.grabStarted.await(5, TimeUnit.SECONDS))
        // Close lands while the grab is still pending: the session
        // must close cleanly and stop the projection exactly once.
        assertTrue(harness.session.close(CaptureSessionCloseReason.EMERGENCY_STOP))
        assertEquals(1, harness.projection.stops)
        assertEquals(1, harness.sourceCloses)
        harness.finishGrab()
        // No frame escapes a dead session, and the close was not
        // disturbed by the in-flight grab.
        assertNull(harness.grabError.get())
        assertNull(harness.grabResult.get())
        assertEquals(CaptureSessionState.CLOSED, harness.session.state)
        assertFalse(harness.session.close(CaptureSessionCloseReason.PLAN_END))
        assertEquals(1, harness.projection.stops)
        assertEquals(1, harness.sourceCloses)
    }

    @Test
    fun f3_closeWhileGrabberWaits_completesWithoutWaitingForGrab() {
        val harness = PendingGrabHarness()
        harness.startGrab()
        assertTrue(harness.grabStarted.await(5, TimeUnit.SECONDS))
        // F-3 step (2): a grab parked on its frame signal must not
        // hold any lock close() needs, so close() finishes while the
        // grab is still waiting — it is woken by the countDown, not
        // by the grab returning.
        val startedNs = System.nanoTime()
        val closed = harness.session.close(CaptureSessionCloseReason.EMERGENCY_STOP)
        val closeMs = (System.nanoTime() - startedNs) / 1_000_000L
        harness.finishGrab()
        assertTrue(closed)
        assertTrue("close() must finish while the grab is still parked (took ${closeMs} ms)", closeMs < 2_000L)
        assertEquals(1, harness.projection.stops)
        assertEquals(1, harness.sourceCloses)
    }
}
