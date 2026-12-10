package com.musa.ai

import android.content.Context
import android.os.Environment
import java.io.File

/** Deletes stale capture/screenshot files older than 24h. Never touches user media. */
object CaptureCleanup {
    fun clean(context: Context, maxAgeMs: Long = 24L*60*60*1000): Int {
        val cutoff = System.currentTimeMillis() - maxAgeMs; var deleted = 0
        val dirs = listOf(File(Environment.getExternalStorageDirectory(), "MusaAI/agents"), File(context.cacheDir, "captures"))
        for (dir in dirs) { dir.listFiles()?.forEach { f -> if (f.isFile && f.lastModified() < cutoff && (f.name.startsWith("screenshot") || f.name.startsWith("capture") || f.extension == "png")) { if (f.delete()) deleted++ } } }
        return deleted
    }
}
