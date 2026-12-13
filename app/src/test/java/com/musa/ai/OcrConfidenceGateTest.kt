package com.musa.ai

import android.graphics.Rect
import com.musa.ai.control.OcrLine
import com.musa.ai.control.OcrTargetLocator
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OcrConfidenceGateTest {
    private fun line(conf: Float?) = OcrLine("تحميل", Rect(100, 200, 300, 260), conf)
    @Test fun below70NoTap() { assertNull(OcrTargetLocator.locate(listOf(line(69.9f)), "تحميل")) }
    @Test fun unknownConfidenceNoTap() { assertNull(OcrTargetLocator.locate(listOf(line(null)), "تحميل")) }
    @Test fun at70Taps() { assertNotNull(OcrTargetLocator.locate(listOf(line(70f)), "تحميل")) }
    @Test fun confidentWordWinsOverLow() {
        val c = OcrTargetLocator.locate(listOf(line(40f),
            OcrLine("تحميل", Rect(500, 200, 700, 260), 95f)), "تحميل")
        assertNotNull(c); org.junit.Assert.assertEquals(600f, c!!.first, 0.01f)
    }
}
