package com.musa.ai.control

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * C-041 — instrumented experiment that settles the Gemini/ChatGPT
 * dispute EMPIRICALLY: does a SECOND createVirtualDisplay() on the
 * same MediaProjection throw SecurityException on MagicOS 11
 * (Android 14, targetSdk 34)?
 *
 * MANUAL-GATED: the test launches the system screen-capture dialog
 * and waits up to 120 s for the OWNER to tap Allow (or Deny). It never
 * dismisses the dialog itself and never proceeds without a grant: a
 * denial / timeout records NO_GRANT and the test still passes (a
 * missing grant is a missing measurement, not a failure).
 *
 * The test NEVER fails on the VD outcome itself — SUCCESS and
 * SecurityException are both legitimate measurements. It records the
 * outcome (plus the exception text verbatim) to Logcat (tag C-041)
 * AND to a file (c041-second-vd-result.txt in the app's external
 * files dir), and it asserts only the things that must hold
 * regardless of the outcome:
 *   - a result was recorded;
 *   - the foreground-only service start did NOT arm the legacy seam
 *     (P0 check: isCapturing() == false after startForegroundOnly —
 *     the grant must reach mintSession() unconsumed).
 *
 * HOW TO RUN (after CI builds the debug APK — no local build in
 * Round 5): install on the Honor 600 Pro (MagicOS 11), run
 * `./gradlew connectedDebugAndroidTest --tests
 * "com.musa.ai.control.SecondVirtualDisplayExperimentTest"`, tap
 * Allow on the system dialog when it appears, then read the result
 * from Logcat (tag C-041) or pull the file with adb:
 * `adb pull /sdcard/Android/data/com.musa.ai/files/c041-second-vd-result.txt`.
 * The production design is correct under EITHER outcome (one display
 * per session never calls createVirtualDisplay() twice); this
 * experiment only settles which side of the dispute was right.
 *
 * Requires the androidTestImplementation deps added by C-041
 * (androidx.test.ext:junit, runner, core). No local build was run in
 * this round, so compilation is verified by CI (C-032), not here.
 */
@RunWith(AndroidJUnit4::class)
class SecondVirtualDisplayExperimentTest {

    companion object {
        private const val TAG = "C-041"
        private const val GRANT_WAIT_SECONDS = 120L
        private const val RESULT_FILE_NAME = "c041-second-vd-result.txt"
    }

    @Test
    fun secondCreateVirtualDisplay_recordsOutcomeAndDoesNotConsumeGrantTwice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        SecondVirtualDisplayProbeActivity.reset()
        val scenario = ActivityScenario.launch(SecondVirtualDisplayProbeActivity::class.java)
        try {
            val answered = SecondVirtualDisplayProbeActivity.grantLatch
                .await(GRANT_WAIT_SECONDS, TimeUnit.SECONDS)
            val result = runExperiment(appContext, answered)
            val report = buildReport(result)
            Log.i(TAG, report)
            writeResultFile(appContext, report)
            // The only assertions: a result was recorded, and the
            // foreground-only start left the legacy seam disarmed.
            assertTrue(result.result.deviceModel.isNotEmpty())
            assertFalse(
                "P0: foreground-only start armed the legacy seam " +
                    "(isCapturing()==true) — the grant was consumed twice",
                result.legacySeamArmed
            )
        } finally {
            scenario.close()
            MusaCaptureService.stop(appContext)
            CaptureSessionResult.clear()
        }
    }

    private data class ExperimentRun(
        val result: SecondVirtualDisplayResult,
        val foregroundServiceUp: Boolean,
        val legacySeamArmed: Boolean,
        val legacySeamChecked: Boolean
    )

    private fun runExperiment(appContext: Context, answered: Boolean): ExperimentRun {
        val deviceModel = Build.MODEL ?: "unknown"
        if (!answered ||
            SecondVirtualDisplayProbeActivity.resultCode != Activity.RESULT_OK ||
            SecondVirtualDisplayProbeActivity.resultData == null
        ) {
            return ExperimentRun(
                result = SecondVirtualDisplayResult(
                    outcome = SecondVirtualDisplayOutcome.NO_GRANT,
                    exceptionClass = null,
                    exceptionMessage = null,
                    deviceModel = deviceModel,
                    androidSdk = Build.VERSION.SDK_INT
                ),
                foregroundServiceUp = false,
                legacySeamArmed = false,
                legacySeamChecked = false
            )
        }
        // Arm the grant holder exactly as the production flow does, then
        // raise the foreground service FOREGROUND-ONLY (no startCapture).
        CaptureSessionResult.resultCode = SecondVirtualDisplayProbeActivity.resultCode
        CaptureSessionResult.resultData = SecondVirtualDisplayProbeActivity.resultData
        val foregroundUp = runBlocking {
            MusaCaptureService.startForegroundOnlyAndAwaitArmed(appContext)
        }
        val serviceInstance = MusaAccessibilityService.instance
        val legacyArmed = serviceInstance?.isCapturing() == true
        if (!foregroundUp) {
            // Without the mediaProjection foreground service, Android 14
            // refuses getMediaProjection() for a DIFFERENT reason — the
            // VD question cannot be asked, so do not ask it.
            return ExperimentRun(
                result = SecondVirtualDisplayResult(
                    outcome = SecondVirtualDisplayOutcome.OTHER_FAILURE,
                    exceptionClass = "ForegroundServiceNotUp",
                    exceptionMessage = "mediaProjection foreground service did not come up " +
                        "within the arming timeout — mint not attempted",
                    deviceModel = deviceModel,
                    androidSdk = Build.VERSION.SDK_INT
                ),
                foregroundServiceUp = false,
                legacySeamArmed = legacyArmed,
                legacySeamChecked = serviceInstance != null
            )
        }
        val manager =
            appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            manager.getMediaProjection(
                CaptureSessionResult.resultCode, CaptureSessionResult.resultData!!
            )
        } catch (e: Exception) {
            return ExperimentRun(
                result = SecondVirtualDisplayResult(
                    outcome = SecondVirtualDisplayOutcome.OTHER_FAILURE,
                    exceptionClass = e.javaClass.name,
                    exceptionMessage = "getMediaProjection failed: ${e.message}",
                    deviceModel = deviceModel,
                    androidSdk = Build.VERSION.SDK_INT
                ),
                foregroundServiceUp = true,
                legacySeamArmed = legacyArmed,
                legacySeamChecked = serviceInstance != null
            )
        } ?: return ExperimentRun(
            result = SecondVirtualDisplayResult(
                outcome = SecondVirtualDisplayOutcome.OTHER_FAILURE,
                exceptionClass = null,
                exceptionMessage = "getMediaProjection returned null",
                deviceModel = deviceModel,
                androidSdk = Build.VERSION.SDK_INT
            ),
            foregroundServiceUp = true,
            legacySeamArmed = legacyArmed,
            legacySeamChecked = serviceInstance != null
        )
        // THE experiment: one display, then a second on the same projection.
        val metrics = appContext.resources.displayMetrics
        val width = (metrics.widthPixels / 2).coerceAtLeast(1)
        val height = (metrics.heightPixels / 2).coerceAtLeast(1)
        val mainHandler = Handler(Looper.getMainLooper())
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        var firstDisplay: android.hardware.display.VirtualDisplay? = null
        var secondDisplay: android.hardware.display.VirtualDisplay? = null
        val outcome: SecondVirtualDisplayOutcome
        var exceptionClass: String? = null
        var exceptionMessage: String? = null
        try {
            firstDisplay = projection.createVirtualDisplay(
                "c041-first",
                width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface, null, mainHandler
            )
            try {
                secondDisplay = projection.createVirtualDisplay(
                    "c041-second",
                    width, height, metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface, null, mainHandler
                )
                outcome = SecondVirtualDisplayOutcome.SUCCESS
            } catch (e: SecurityException) {
                outcome = SecondVirtualDisplayOutcome.SECURITY_EXCEPTION
                exceptionClass = e.javaClass.name
                exceptionMessage = e.message
            } catch (e: Exception) {
                outcome = SecondVirtualDisplayOutcome.OTHER_FAILURE
                exceptionClass = e.javaClass.name
                exceptionMessage = e.message
            }
        } catch (e: Exception) {
            outcome = SecondVirtualDisplayOutcome.OTHER_FAILURE
            exceptionClass = e.javaClass.name
            exceptionMessage = "first createVirtualDisplay failed: ${e.message}"
        } finally {
            try {
                secondDisplay?.release()
            } catch (ignored: Exception) {
            }
            try {
                firstDisplay?.release()
            } catch (ignored: Exception) {
            }
            try {
                reader.close()
            } catch (ignored: Exception) {
            }
            try {
                projection.stop()
            } catch (ignored: Exception) {
            }
        }
        return ExperimentRun(
            result = SecondVirtualDisplayResult(
                outcome = outcome,
                exceptionClass = exceptionClass,
                exceptionMessage = exceptionMessage,
                deviceModel = deviceModel,
                androidSdk = Build.VERSION.SDK_INT
            ),
            foregroundServiceUp = true,
            legacySeamArmed = legacyArmed,
            legacySeamChecked = serviceInstance != null
        )
    }

    private fun buildReport(run: ExperimentRun): String {
        val lines = StringBuilder()
        lines.appendLine(formatSecondVirtualDisplayResult(run.result))
        lines.appendLine("foreground-service-up=${run.foregroundServiceUp}")
        if (run.legacySeamChecked) {
            lines.appendLine("legacy-seam-armed-after-foreground-only-start=${run.legacySeamArmed} (expected false)")
        } else {
            lines.appendLine("legacy-seam-armed-after-foreground-only-start=not-checked (accessibility service instance is null)")
        }
        return lines.toString().trimEnd()
    }

    private fun writeResultFile(appContext: Context, report: String) {
        try {
            val dir = appContext.getExternalFilesDir(null) ?: return
            File(dir, RESULT_FILE_NAME).writeText(report + "\n")
            Log.i(TAG, "result written to ${File(dir, RESULT_FILE_NAME).absolutePath}")
        } catch (e: Exception) {
            Log.i(TAG, "could not write result file: ${e.message}")
        }
    }
}

/**
 * Test-only Activity that shows the system screen-capture dialog and
 * records the owner's answer. Kept in the androidTest source set so it
 * never ships in the app; declared in src/androidTest/AndroidManifest.xml.
 * The dialog itself is the system one — the test only waits for it.
 */
class SecondVirtualDisplayProbeActivity : ComponentActivity() {

    companion object {
        const val REQUEST_CAPTURE = 0xC041

        /** Single-use per run: reset() replaces it before each launch. */
        @Volatile
        var grantLatch = CountDownLatch(1)

        @Volatile
        var resultCode: Int = Activity.RESULT_CANCELED

        @Volatile
        var resultData: Intent? = null

        fun reset() {
            resultCode = Activity.RESULT_CANCELED
            resultData = null
            grantLatch = CountDownLatch(1)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CAPTURE) {
            Companion.resultCode = resultCode
            Companion.resultData = data
            grantLatch.countDown()
        }
    }
}
