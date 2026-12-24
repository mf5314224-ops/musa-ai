package com.musa.ai.agent.screenmap

import android.content.Context
import java.io.File

/**
 * Process-wide screen-map store backed by one small file in
 * app-private storage (`filesDir/screen_map.tsv`). App-private means
 * no other app can read it and it never leaves the phone; there is no
 * network code anywhere in the screen-map package.
 */
object ScreenMapStores {

    @Volatile
    private var instance: ScreenMapStore? = null

    fun get(context: Context): ScreenMapStore =
        instance ?: synchronized(this) {
            instance ?: ScreenMapStore(
                File(context.applicationContext.filesDir, "screen_map.tsv")
            ).also { instance = it }
        }
}
