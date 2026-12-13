package com.musa.ai

import android.graphics.Rect
import com.musa.ai.control.OcrLine
import com.musa.ai.control.OcrTargetLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OcrBatchTest {
    @Test fun locatesCentre() {
        val c = OcrTargetLocator.locate(listOf(OcrLine("تحميل", Rect(100, 200, 300, 260), 90f)), "تحميل")
        assertEquals(200f, c!!.first, 0.01f); assertEquals(230f, c.second, 0.01f)
    }
    @Test fun noBoxNoTap() {
        assertNull(OcrTargetLocator.locate(listOf(OcrLine("تحميل", null)), "تحميل"))
        assertNull(OcrTargetLocator.locate(emptyList(), "x"))
    }
}
