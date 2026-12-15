package com.musa.ai

// Gemini Batch4b block 10. Adapted: MusaLiquidGlassTheme/
// LocalReducedMotion do not exist -> MusaTheme(darkTheme=true).

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.musa.ai.runtime.PipActionCommand
import com.musa.ai.runtime.PipEnterOutcome
import com.musa.ai.runtime.PipModeController
import com.musa.ai.runtime.PipUiState
import com.musa.ai.ui.pip.MusaPipSurface
import com.musa.ai.ui.theme.MusaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class PipRealModeInstrumentedTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pipSurface_rendersCompactRtlInsideRealPipWindowDimensions() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MusaTheme(darkTheme = true) {
                    // أبعاد نافذة PiP النموذجية على هواتف أندرويد (16:9 مضغوطة)
                    Box(modifier = Modifier.size(width = 220.dp, height = 124.dp)) {
                        MusaPipSurface(
                            pipState = PipUiState(
                                isInPipMode = true,
                                isSystemSupported = true,
                                isAppOpsAllowed = true,
                                activeStatusAr = "ينفّذ خطوة قراءة الشاشة",
                                completedSteps = 3,
                                totalSteps = 5
                            )
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("musa-pip-surface").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-pip-status-text").assertIsDisplayed()
        composeRule.onNodeWithText("3/5").assertIsDisplayed()
        composeRule.onNodeWithTag("musa-pip-progress").assertIsDisplayed()
    }

    @Test
    fun pipController_entersRealPipOnEmulatorAndHandlesRemoteActionBroadcast() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val pauseLatch = CountDownLatch(1)
        val stopLatch = CountDownLatch(1)
        val receivedCommands = mutableListOf<PipActionCommand>()

        val controller = PipModeController(targetContext) { cmd ->
            receivedCommands.add(cmd)
            if (cmd == PipActionCommand.TOGGLE_PAUSE) pauseLatch.countDown()
            if (cmd == PipActionCommand.STOP_AGENT) stopLatch.countDown()
        }
        controller.registerControlReceiver()

        try {
            // 1) بناء PictureInPictureParams بحدود آمنة وأزرار RemoteAction
            val params = controller.buildPipParams(width = 16, height = 9, autoEnter = true)
            assertNotNull(params)

            // 2) إثبات استلام أوامر RemoteAction عبر Broadcast محصور بحزمة التطبيق
            targetContext.sendBroadcast(
                Intent(controller.actionIntentName)
                    .setPackage(targetContext.packageName)
                    .putExtra(PipModeController.EXTRA_COMMAND, PipActionCommand.TOGGLE_PAUSE.wire)
            )
            assertTrue("لم يصل أمر TOGGLE_PAUSE إلى PipModeController", pauseLatch.await(3, TimeUnit.SECONDS))
            assertTrue(controller.state.value.isPaused)

            targetContext.sendBroadcast(
                Intent(controller.actionIntentName)
                    .setPackage(targetContext.packageName)
                    .putExtra(PipModeController.EXTRA_COMMAND, PipActionCommand.STOP_AGENT.wire)
            )
            assertTrue("لم يصل أمر STOP_AGENT إلى PipModeController", stopLatch.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(PipActionCommand.TOGGLE_PAUSE, PipActionCommand.STOP_AGENT), receivedCommands)

            // 3) محاولة دخول PiP الحقيقي عبر MainActivity على المحاكي
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val outcomeRef = AtomicReference<PipEnterOutcome>()
                scenario.onActivity { activity ->
                    controller.updateLiveStatus("جارٍ إثبات PiP", completedSteps = 1, totalSteps = 3)
                    outcomeRef.set(
                        controller.enterPipIfEligible(
                            activity = activity,
                            isPipEnabledByUser = true,
                            hasActiveSession = true
                        )
                    )
                }

                val outcome = outcomeRef.get()
                if (controller.hasPipSystemFeature() && controller.isPipAllowedByAppOps()) {
                    assertEquals("يجب نجاح دخول PiP عندما يدعم المحاكي الميزة", PipEnterOutcome.Entered, outcome)

                    // التحقق من انتقال Activity الفعلي إلى isInPictureInPictureMode == true
                    val enteredInOs = AtomicBoolean(false)
                    val deadline = System.currentTimeMillis() + 3_000L
                    while (System.currentTimeMillis() < deadline && !enteredInOs.get()) {
                        scenario.onActivity { activity ->
                            if (activity.isInPictureInPictureMode) {
                                controller.onPipModeChanged(true)
                                enteredInOs.set(true)
                            }
                        }
                        if (!enteredInOs.get()) Thread.sleep(100L)
                    }
                    assertTrue("النظام لم يؤكد isInPictureInPictureMode خلال 3 ثوانٍ", enteredInOs.get())
                    assertTrue(controller.state.value.isInPipMode)
                } else {
                    // إذا كان محاكي CI لا يوفّر FEATURE_PICTURE_IN_PICTURE يجب إثبات التراجع النظيف للكبسولة
                    assertTrue(outcome is PipEnterOutcome.FallbackCapsule)
                }
            }
        } finally {
            controller.unregisterControlReceiver()
        }
    }
}