package com.musa.ai.shizuku

import android.content.Context
import androidx.annotation.Keep
import com.musa.ai.ReplayExport
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Gemini gap-closure f12 (block 25): Shizuku UserService, 4 read-only checks.
 *
 * Adaptations vs Gemini verbatim:
 * - `com.musa.ai.core.security.SecurityGuard.redactSecrets` does not exist in
 *   the staged codebase -> real equivalent `ReplayExport.redact`
 *   (com.musa.ai, MikaDsh.kt), same redaction used for share/export text.
 * - `: IMusaShizukuDiagService.Stub` -> `Stub()` (constructor call; verbatim
 *   would not compile).
 * - Output is drained on a reader thread BEFORE waitFor: verbatim waited
 *   first, which deadlocks once output exceeds the pipe buffer.
 * - Allowlist NOT merged with ShizukuCore.allowedChecks (GeminiLive.kt:
 *   battery/foregroundApp/displaySize/uptime): those IDs have no argv
 *   mapping here and gating on both lists would deny all 4 checks. Parent
 *   may align ShizukuCore to these 4 IDs in GeminiLive.kt if desired.
 *
 * Runs in the Shizuku process (shell/root identity), so: fixed argv arrays
 * only, never a shell, never caller-supplied arguments.
 */
@Keep
class MusaShizukuDiagService() : IMusaShizukuDiagService.Stub() {

    // Shizuku UserService instantiation: no-arg primary constructor above,
    // plus the Context secondary constructor Shizuku may use.
    @Keep constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    override fun runReadOnlyDiagnostic(diagId: String?): String {
        val cleanId = diagId?.trim()?.lowercase().orEmpty()
        val argv = ALLOWLIST[cleanId]
            ?: return "DENIED_NOT_ALLOWLISTED: الأمر ($cleanId) غير مسموح به."

        return runCatching {
            // تنفيذ مصفوفة argv ثابتة مباشرة بدون /bin/sh -c (صفر Shell عشوائي)
            val proc = ProcessBuilder(argv).redirectErrorStream(true).start()
            val sb = StringBuilder()
            val reader = thread(name = "musa-shizuku-diag-reader") {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { r ->
                        while (sb.length < MAX_OUTPUT) {
                            val line = r.readLine() ?: break
                            synchronized(sb) { sb.appendLine(line) }
                        }
                    }
                }
            }
            if (!proc.waitFor(4L, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                reader.join(500L)
                return "TIMEOUT: انتهت مهلة الفحص (4 ثوانٍ)."
            }
            reader.join(1_000L)
            ReplayExport.redact(synchronized(sb) { sb.toString() }).take(MAX_OUTPUT).trim()
        }.getOrElse { err ->
            "DIAG_ERROR: ${ReplayExport.redact(err.message ?: "فشل الفحص")}"
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    companion object {
        private const val MAX_OUTPUT = 4_000
        val ALLOWLIST: Map<String, List<String>> = mapOf(
            "meminfo" to listOf("dumpsys", "meminfo", "com.musa.ai"),
            "gfxinfo" to listOf("dumpsys", "gfxinfo", "com.musa.ai"),
            "accessibility_state" to listOf("settings", "get", "secure", "enabled_accessibility_services"),
            "display_metrics" to listOf("wm", "size")
        )
        fun isAllowed(diagId: String): Boolean = ALLOWLIST.containsKey(diagId.trim().lowercase())
    }
}
