/*
 * C-039 — OcrSyntheticFrames: rendered-text benchmark frames for OCR
 * ============================================================================
 * Item:        C-039 (OCR measurement on device)
 * Title:       OcrSyntheticFrames — Arabic / English / mixed text rendered
 *              to Bitmaps with a known ground-truth transcript
 * Path:        app/src/main/java/com/musa/ai/control/OcrSyntheticFrames.kt
 * Problem:     The fixed REAL frames (OcrBenchFrames: Settings EN/AR,
 *              Musa chat mixed) have no full transcript — a screenshot
 *              of Settings cannot be scored by character error rate,
 *              only by "expected words found". Without a transcript
 *              there is no honest accuracy number (CER) at all, and
 *              without screenshots in hand there is nothing to measure
 *              on the bench before the device run.
 *
 * What this file IS: a generator that renders three FIXED texts
 * (Arabic, English, mixed) to white Bitmaps with black text, using
 * the device's own text stack (StaticLayout: shaping, bidi and
 * line-breaking, including Arabic joining), and returns each Bitmap
 * together with its OcrFrameSpec — whose groundTruth is the exact
 * rendered text. OcrBench scores those frames by CER + word
 * accuracy; runSynthetic() recycles the Bitmaps afterwards.
 *
 * What this file is NOT — documented, not hidden:
 *   - Synthetic frames are RENDERED text: perfectly clean, system
 *     font, no noise, no rotation, no glare, no low contrast.
 *     They measure the engine's BEST case. A good CER here does
 *     NOT prove good accuracy on real screenshots; a bad CER here
 *     DOES prove a real problem (the engine fails even on clean
 *     text). The device verdict still needs the three real frames.
 *   - The texts are fixed constants (same on every run), so runs
 *     are comparable; they are NOT a substitute for varied real
 *     UI text (small fonts, coloured backgrounds, dense lists).
 *   - Rendering needs android.graphics and runs on device only.
 *     specs() (data only, no Bitmap) is JVM-safe and unit-tested;
 *     render() is exercised on device, like the rest of the bench.
 *
 * Dependencies: none new (android.graphics, android.text).
 */

package com.musa.ai.control

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint

object OcrSyntheticFrames {

    /** Render width in pixels (matches the engine's 1080px downscale cap). */
    const val WIDTH_PX: Int = 1080

    /** Horizontal/vertical margin around the text, pixels. */
    const val MARGIN_PX: Int = 48

    /** Text size in pixels (large, legible — best-case measurement). */
    const val TEXT_SIZE_PX: Float = 64f

    /** Fixed Arabic text (ground truth = this exact string). */
    const val ARABIC_TEXT: String =
        "السلام عليكم ورحمة الله وبركاته\n" +
            "هذا اختبار للتعرف الضوئي على الحروف العربية\n" +
            "الإعدادات البطارية الواي فاي البلوتوث"

    /** Fixed English text (ground truth = this exact string). */
    const val ENGLISH_TEXT: String =
        "The quick brown fox jumps over the lazy dog\n" +
            "Settings Battery Wi-Fi Bluetooth\n" +
            "Hello world this is a test of optical character recognition"

    /** Fixed mixed Arabic+English text (ground truth = this exact string). */
    const val MIXED_TEXT: String =
        "Hello موسى، افتح Settings الآن\n" +
            "The battery is البطارية low\n" +
            "Welcome to Musa AI مرحباً بك"

    /** The three synthetic frame specs (data only — JVM-safe). */
    fun specs(): List<OcrFrameSpec> = listOf(
        OcrFrameSpec(
            id = "synth-ar",
            script = OcrScript.ARABIC,
            capture = "Synthetic (rendered, not a screenshot): ARABIC_TEXT drawn " +
                "on a white 1080px bitmap, black system-font text.",
            expects = listOf("السلام", "الإعدادات", "البطارية"),
            groundTruth = ARABIC_TEXT,
            synthetic = true
        ),
        OcrFrameSpec(
            id = "synth-en",
            script = OcrScript.ENGLISH,
            capture = "Synthetic (rendered, not a screenshot): ENGLISH_TEXT drawn " +
                "on a white 1080px bitmap, black system-font text.",
            expects = listOf("Settings", "Battery", "quick"),
            groundTruth = ENGLISH_TEXT,
            synthetic = true
        ),
        OcrFrameSpec(
            id = "synth-mixed",
            script = OcrScript.MIXED,
            capture = "Synthetic (rendered, not a screenshot): MIXED_TEXT drawn " +
                "on a white 1080px bitmap, black system-font text.",
            expects = listOf("Hello", "موسى", "Settings"),
            groundTruth = MIXED_TEXT,
            synthetic = true
        )
    )

    /**
     * Renders [spec]'s ground-truth text to a white Bitmap (black
     * text, system font, StaticLayout shaping — Arabic joining and
     * bidi handled by the platform). The caller owns the Bitmap and
     * must recycle it (OcrBench.runSynthetic does). Returns null
     * ground truth as an empty render — never called with one:
     * every synthetic spec carries its ground truth.
     */
    fun render(spec: OcrFrameSpec): Bitmap {
        val text = spec.groundTruth ?: ""
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = TEXT_SIZE_PX
        }
        val textWidth = WIDTH_PX - 2 * MARGIN_PX
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(true)
            .build()
        val bitmap = Bitmap.createBitmap(
            WIDTH_PX, layout.height + 2 * MARGIN_PX, Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.save()
        canvas.translate(MARGIN_PX.toFloat(), MARGIN_PX.toFloat())
        layout.draw(canvas)
        canvas.restore()
        return bitmap
    }

    /** Renders all three synthetic frames (spec + bitmap each). */
    fun renderAll(): List<Pair<OcrFrameSpec, Bitmap>> =
        specs().map { spec -> spec to render(spec) }
}
