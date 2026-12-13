package com.musa.ai.control

import android.graphics.Rect

/** Pure OCR target location: find line containing target, return tap centre scaled to screen. */
object OcrTargetLocator {
    /** Gemini gate: never tap an OCR word recognised below 70% confidence.
     *  Unknown confidence (null, e.g. fallback lines) also fails closed. */
    const val MIN_CONFIDENCE = 70f
    fun isConfident(line: OcrLine): Boolean =
        (line.confidence ?: 0f) >= MIN_CONFIDENCE
    fun locate(lines: List<OcrLine>, target: String, scaleX: Float = 1f, scaleY: Float = 1f): Pair<Float, Float>? {
        val t = target.trim()
        if (t.isEmpty()) return null
        val line = lines.firstOrNull { it.boundingBox != null && isConfident(it) && it.text.contains(t, ignoreCase = true) }
            ?: lines.firstOrNull { it.boundingBox != null && isConfident(it) && t.split(" ").any { w -> w.length > 2 && it.text.contains(w, ignoreCase = true) } }
            ?: return null
        val b: Rect = line.boundingBox ?: return null
        if (b.width() <= 0 || b.height() <= 0) return null
        return b.exactCenterX() * scaleX to b.exactCenterY() * scaleY
    }
}
