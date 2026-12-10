package com.musa.ai

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.util.DisplayMetrics
import android.view.Surface

/**
 * Live window phase 2 foundation: creates a VirtualDisplay surface the
 * agent can render into. Launching third-party apps onto it and injecting
 * input require shell privileges (Shizuku / wireless-debugging pairing);
 * without them this stays a safe no-op preview surface and the UI must
 * label it honestly. Never bypass secure windows / login screens.
 */
class VirtualDisplayManager(private val context: Context) {
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null

    fun start(width: Int = 720, height: Int = 1280, densityDpi: Int = DisplayMetrics.DENSITY_DEFAULT): Boolean {
        if (virtualDisplay != null) return true
        return runCatching {
            val r = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
            reader = r
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            virtualDisplay = dm.createVirtualDisplay(
                "musa-live-window", width, height, densityDpi, r.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            virtualDisplay != null
        }.getOrDefault(false)
    }

    fun surface(): Surface? = reader?.surface
    fun displayId(): Int? = virtualDisplay?.display?.displayId

    fun stop() {
        runCatching { virtualDisplay?.release() }
        runCatching { reader?.close() }
        virtualDisplay = null
        reader = null
    }
}
