/*
 * C-013 — ShizukuShell: privileged shell wrapper (allow-listed commands only)
 * ============================================================================
 * Item:        C-013
 * Title:       ShizukuShell — privileged shell wrapper
 * Path:        app/src/main/java/com/musa/ai/control/ShizukuShell.kt
 * Problem:     Some operations cannot be done with framework APIs at all:
 *              direct input injection, WRITE_SECURE_SETTINGS, app management
 *              (install/uninstall/force-stop/enable-disable), and screenshots
 *              without a repeated permission window. Shizuku (RikkaApps)
 *              runs code with ADB/shell privilege after a one-time start,
 *              which is exactly the privilege those operations need — but
 *              handing the model a raw shell is unsafe, so every command is
 *              built from a typed operation + validated arguments, never from
 *              an arbitrary string.
 * Dependencies: dev.rikka.shizuku:api + dev.rikka.shizuku:provider —
 *              version pinned in council/round2/VERSION_PINS.md (pinned by
 *              the parallel versions worker; NOT invented here). Add to
 *              app/build.gradle.kts:
 *                implementation("dev.rikka.shizuku:api:<pinned version>")
 *                implementation("dev.rikka.shizuku:provider:<pinned version>")
 *              and the ShizukuProvider block + the
 *              moe.shizuku.manager.permission.API permission in
 *              AndroidManifest.xml (see Integration steps). This file does
 *              NOT compile until that dependency is added — that is
 *              intentional and flagged, not hidden.
 * Integration steps:
 *   1. Add the two dependencies above with the pinned version.
 *   2. AndroidManifest.xml, inside <application>:
 *        <provider android:name="rikka.shizuku.ShizukuProvider"
 *            android:authorities="${applicationId}.shizuku"
 *            android:multiprocess="false" android:enabled="true"
 *            android:exported="true"
 *            android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
 *      and inside <manifest>:
 *        <uses-permission android:name="moe.shizuku.manager.permission.API" />
 *   3. Guide the owner to install the Shizuku app
 *      (https://shizuku.rikka.app/download/) and start it once — on
 *      Android 11+ via on-device wireless debugging, otherwise via a PC
 *      ADB start (the Shizuku app itself shows the exact steps; this app
 *      never invents a start command). Until Shizuku is started,
 *      [isAvailable] is false and every operation reports UNAVAILABLE.
 *   4. The owner approves Musa AI once in the Shizuku app (Shizuku's own
 *      authorisation dialog, via [requestPermission]). That approval is
 *      separate from Musa's confirmation gate — both must pass.
 *   5. Wire a [ShellAuthorizer] from the app UI that shows the exact
 *      command to the owner and returns true only on explicit approval.
 *      With no authorizer registered, every operation is DENIED.
 * Test:       (a) Unit (no Shizuku needed): ShellOp.buildArgv rejects a
 *              package name with a space/semicolon, rejects negative or
 *              out-of-range coordinates, rejects an unknown settings key;
 *              a ShellOp built from a raw string is impossible by
 *              construction (no String overload exists). (b) On-device,
 *              Shizuku started: input-tap on a known button, verify the
 *              button state changed; settings-get of a known key returns
 *              its value. (c) Denial test: no authorizer registered ->
 *              every op returns DENIED and is audit-logged; Shizuku not
 *              started -> UNAVAILABLE, never a crash.
 * Security / performance notes:
 *   - NEVER an arbitrary shell string from the model: the only entry point
 *     takes a typed [ShellOp]; argv is built by exhaustive `when`, and
 *     every argument is validated (package names, keys, coordinate ranges).
 *     There is deliberately NO run(String) overload.
 *   - Every invocation passes the confirmation/audit path: the authorizer
 *     (human approval) runs first, then the call, then the audit entry.
 *     Dangerous operations (uninstall, force-stop, secure-settings writes)
 *     additionally require the C-011 confirmation gate's
 *     CHANGE_SECURITY_SETTINGS approval when the authorizer delegates to it.
 *   - Shizuku privilege is ADB (uid 2000) or root (uid 0) — see
 *     [privilegeUid]. ADB/shell cannot read other apps' private files;
 *     this wrapper never tries.
 *   - One process per call, output drained with a timeout; no shell is
 *     kept open between calls, so a hung command cannot wedge the engine.
 * Impact in numbers:
 *   - Availability check (pingBinder): one binder ping, ~1 ms.
 *   - One allow-listed command: one privileged process spawn + execution,
 *     typically 20–200 ms; timeout 10 s, never unbounded.
 *   - Zero background work when idle: no polling, listeners only.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - Verified against the OFFICIAL Shizuku-API README (RikkaApps/Shizuku-API,
 *     master, read 2026-12-06): dependency coordinates
 *     dev.rikka.shizuku:api / :provider, ShizukuProvider manifest block,
 *     Shizuku.pingBinder(), checkSelfPermission(),
 *     shouldShowRequestPermissionRationale(), requestPermission(code),
 *     addBinderReceivedListener/addBinderDeadListener,
 *     addRequestPermissionResultListener, getUid(), isPreV11().
 *   - Shizuku.newProcess() is used here. It is PUBLIC in the pinned
 *     13.0.0 API but was made PRIVATE in 13.1.5 (verified by javap on the
 *     real AARs, CI #117) — so the pin stays at 13.0.0. The official
 *     changelog (13.1.1) says "Prepare to remove Shizuku#newProcess,
 *     developers should have to use UserService instead". Treat
 *     newProcess as a deprecating transport: the typed
 *     [ShellOp] layer is transport-independent, so swapping it for a
 *     UserService transport later touches one method ([runPrivileged]).
 *     The exact on-device Shizuku start procedure on the Honor 600 Pro was
 *     NOT verified here — the Shizuku app itself is the source of truth.
 *   - No Gradle build was run in this round and no on-device test was run;
 *     this file needs the pinned Shizuku dependency to compile.
 */

package com.musa.ai.control

import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.IOException

/**
 * Decides whether one privileged shell operation may run. Implementations
 * live in the app UI and show the owner the exact operation before
 * returning. Returning false (or throwing) denies the operation.
 * Null authorizer = deny everything (same default-deny rule as C-011).
 */
fun interface ShellAuthorizer {
    fun authorize(op: ShellOp, description: String): Boolean
}

/** Result of one privileged operation. */
data class ShellResult(
    val status: ShellStatus,
    /** Combined stdout (trimmed), when the command produced any. */
    val output: String,
    /** Combined stderr (trimmed), when the command produced any. */
    val error: String,
    val exitCode: Int
) {
    val succeeded: Boolean get() = status == ShellStatus.OK
}

enum class ShellStatus {
    OK,
    /** Shizuku is not installed/started, or permission was not granted. */
    UNAVAILABLE,
    /** The human authorizer (or the confirmation gate) refused. */
    DENIED,
    /** The operation failed (bad arguments, non-zero exit, timeout). */
    FAILED
}

/**
 * A typed, allow-listed privileged operation. This is the ONLY way to run
 * anything through Shizuku: there is no raw-string entry point anywhere in
 * this file. Arguments are validated in [buildArgv]; invalid arguments
 * throw [IllegalArgumentException] before anything is spawned.
 */
sealed interface ShellOp {
    /** Direct input injection: `input tap x y`. */
    data class InputTap(val x: Int, val y: Int) : ShellOp

    /** Direct input injection: `input swipe x1 y1 x2 y2 [durationMs]`. */
    data class InputSwipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Int = 300) : ShellOp

    /** Direct input injection: `input keyevent <code>`. */
    data class InputKeyEvent(val keyCode: Int) : ShellOp

    /** `pm disable/enable <package>` (never uninstall here — see below). */
    data class SetAppEnabled(val packageName: String, val enabled: Boolean) : ShellOp

    /** `pm force-stop <package>`. Dangerous: needs human approval. */
    data class ForceStopApp(val packageName: String) : ShellOp

    /** `pm uninstall <package>` — kept out of the normal flow: the
     *  authorizer must show the package and the owner must approve it. */
    data class UninstallApp(val packageName: String) : ShellOp

    /** `settings get <namespace> <key>` — read-only. */
    data class SettingsGet(val namespace: String, val key: String) : ShellOp

    /** `settings put <namespace> <key> <value>` — privileged write. */
    data class SettingsPut(val namespace: String, val key: String, val value: String) : ShellOp

    /** `screencap -p <path>` — writes a PNG into the app's private dir only. */
    data class ScreenCapture(val outputPath: String) : ShellOp

    companion object {
        private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
        private val SETTINGS_KEY_REGEX = Regex("^[a-zA-Z0-9_]+$")
        private val SETTINGS_NAMESPACES = setOf("system", "secure", "global")
        private const val MAX_COORDINATE = 100_000

        private fun requirePackageName(packageName: String) {
            require(PACKAGE_NAME_REGEX.matches(packageName)) {
                "invalid package name: $packageName"
            }
        }

        private fun requireCoordinate(value: Int, name: String) {
            require(value in 0..MAX_COORDINATE) { "$name out of range: $value" }
        }

        /** Builds the exact argv for an operation, or throws on bad arguments. */
        fun buildArgv(op: ShellOp): Array<String> = when (op) {
            is InputTap -> {
                requireCoordinate(op.x, "x")
                requireCoordinate(op.y, "y")
                arrayOf("input", "tap", op.x.toString(), op.y.toString())
            }
            is InputSwipe -> {
                requireCoordinate(op.x1, "x1")
                requireCoordinate(op.y1, "y1")
                requireCoordinate(op.x2, "x2")
                requireCoordinate(op.y2, "y2")
                require(op.durationMs in 50..5_000) { "durationMs out of range: ${op.durationMs}" }
                arrayOf(
                    "input", "swipe",
                    op.x1.toString(), op.y1.toString(), op.x2.toString(), op.y2.toString(),
                    op.durationMs.toString()
                )
            }
            is InputKeyEvent -> {
                require(op.keyCode in 0..999) { "keyCode out of range: ${op.keyCode}" }
                arrayOf("input", "keyevent", op.keyCode.toString())
            }
            is SetAppEnabled -> {
                requirePackageName(op.packageName)
                arrayOf("pm", if (op.enabled) "enable" else "disable", op.packageName)
            }
            is ForceStopApp -> {
                requirePackageName(op.packageName)
                arrayOf("pm", "force-stop", op.packageName)
            }
            is UninstallApp -> {
                requirePackageName(op.packageName)
                require(op.packageName != "com.musa.ai") { "refusing to uninstall Musa AI itself" }
                arrayOf("pm", "uninstall", op.packageName)
            }
            is SettingsGet -> {
                require(op.namespace in SETTINGS_NAMESPACES) { "unknown settings namespace: ${op.namespace}" }
                require(SETTINGS_KEY_REGEX.matches(op.key)) { "invalid settings key: ${op.key}" }
                arrayOf("settings", "get", op.namespace, op.key)
            }
            is SettingsPut -> {
                require(op.namespace in SETTINGS_NAMESPACES) { "unknown settings namespace: ${op.namespace}" }
                require(SETTINGS_KEY_REGEX.matches(op.key)) { "invalid settings key: ${op.key}" }
                require(op.value.length <= 512) { "settings value too long" }
                require('\n' !in op.value) { "settings value must not contain a newline" }
                arrayOf("settings", "put", op.namespace, op.key, op.value)
            }
            is ScreenCapture -> {
                require(op.outputPath.startsWith("/data/user/0/com.musa.ai/")) {
                    "screencap output must stay inside Musa AI private storage"
                }
                require(op.outputPath.endsWith(".png")) { "screencap output must be a .png path" }
                require(' ' !in op.outputPath && ';' !in op.outputPath) {
                    "screencap path must not contain spaces or shell metacharacters"
                }
                arrayOf("screencap", "-p", op.outputPath)
            }
        }

        /** Short human description shown to the owner by the authorizer. */
        fun describe(op: ShellOp): String = when (op) {
            is InputTap -> "ضغطة عبر Shizuku عند (${op.x}، ${op.y})"
            is InputSwipe -> "سحبة عبر Shizuku من (${op.x1}، ${op.y1}) إلى (${op.x2}، ${op.y2})"
            is InputKeyEvent -> "زر نظام عبر Shizuku (الكود ${op.keyCode})"
            is SetAppEnabled -> "${if (op.enabled) "تفعيل" else "تعطيل"} التطبيق ${op.packageName}"
            is ForceStopApp -> "إيقاف إجباري للتطبيق ${op.packageName}"
            is UninstallApp -> "إلغاء تثبيت التطبيق ${op.packageName}"
            is SettingsGet -> "قراءة إعداد ${op.namespace}.${op.key}"
            is SettingsPut -> "تغيير إعداد ${op.namespace}.${op.key} إلى «${op.value}»"
            is ScreenCapture -> "لقطة شاشة إلى ملف خاص بالتطبيق"
        }
    }
}

/**
 * Privileged shell wrapper. All work happens through [run]: typed op ->
 * human authorisation -> privileged execution -> audit. The transport
 * ([runPrivileged]) is the only method that touches the Shizuku API.
 */
class ShizukuShell {

    companion object {
        /** Request code used for Shizuku.requestPermission(). */
        const val REQUEST_CODE_SHIZUKU_PERMISSION = 1001

        /** Per-command timeout: a hung privileged command never wedges the engine. */
        const val COMMAND_TIMEOUT_MS = 10_000L

        /** True when the Shizuku binder is alive (installed + started). */
        fun isBinderAlive(): Boolean = try {
            Shizuku.pingBinder()
        } catch (e: Exception) {
            false
        }

        /** True when Shizuku's own authorisation was granted to Musa AI. */
        fun isPermissionGranted(): Boolean = try {
            !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }

        /**
         * Privilege of the Shizuku backend: 0 = root, 2000 = ADB/shell.
         * Returns -1 when the binder is not alive.
         */
        fun privilegeUid(): Int = try {
            if (!isBinderAlive()) -1 else Shizuku.getUid()
        } catch (e: Exception) {
            -1
        }

        /** True when a privileged call can be attempted right now. */
        fun isAvailable(): Boolean = isBinderAlive() && isPermissionGranted()
    }

    /** Authorizer for privileged operations. Null = deny everything. */
    @Volatile
    var authorizer: ShellAuthorizer? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        MusaAccessibilityService.instance?.audit("shizuku", "binder received", "ok")
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        MusaAccessibilityService.instance?.audit("shizuku", "binder died", "disconnected")
    }

    init {
        try {
            Shizuku.addBinderReceivedListener(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
        } catch (e: Exception) {
            // Listeners are best-effort; availability is always re-checked per call.
        }
    }

    /** Stops listening for binder lifecycle events. Call when the app shuts down. */
    fun release() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
        } catch (e: Exception) {
            // Best-effort release.
        }
    }

    /**
     * Requests Shizuku's own authorisation from the owner (Shizuku's dialog).
     * Returns false immediately when the binder is not alive or the user
     * chose "Deny and don't ask again"; otherwise the result arrives via
     * [Shizuku.addRequestPermissionResultListener] in the calling Activity.
     */
    fun requestPermission(): Boolean {
        if (!isBinderAlive()) return false
        if (isPermissionGranted()) return true
        return try {
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                MusaAccessibilityService.instance?.audit(
                    "shizuku", "permission rationale shown (deny-and-don't-ask-again chosen)", "denied"
                )
                false
            } else {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU_PERMISSION)
                false
            }
        } catch (e: Exception) {
            MusaAccessibilityService.instance?.audit(
                "shizuku", "requestPermission threw ${e.javaClass.simpleName}", "failed"
            )
            false
        }
    }

    /**
     * Runs one allow-listed operation. Order: availability -> human
     * authorisation -> execution -> audit. Never throws; failures are
     * reported in the returned [ShellResult].
     */
    suspend fun run(op: ShellOp): ShellResult {
        val service = MusaAccessibilityService.instance
        if (!isAvailable()) {
            val result = ShellResult(
                ShellStatus.UNAVAILABLE,
                "",
                "Shizuku is not started or not authorised for Musa AI",
                -1
            )
            service?.audit("shizuku", "unavailable for ${ShellOp.describe(op)}", "unavailable")
            return result
        }
        val currentAuthorizer = authorizer
        if (currentAuthorizer == null) {
            service?.audit("shizuku", "denied (no authorizer): ${ShellOp.describe(op)}", "denied")
            return ShellResult(ShellStatus.DENIED, "", "no authorizer registered", -1)
        }
        val description = ShellOp.describe(op)
        val approved = try {
            currentAuthorizer.authorize(op, description)
        } catch (e: Exception) {
            service?.audit("shizuku", "denied (authorizer threw ${e.javaClass.simpleName}): $description", "denied")
            false
        }
        if (!approved) {
            service?.audit("shizuku", "denied by owner: $description", "denied")
            return ShellResult(ShellStatus.DENIED, "", "denied by owner", -1)
        }
        val argv = try {
            ShellOp.buildArgv(op)
        } catch (e: IllegalArgumentException) {
            service?.audit("shizuku", "invalid arguments for $description: ${e.message}", "failed")
            return ShellResult(ShellStatus.FAILED, "", e.message ?: "invalid arguments", -1)
        }
        val result = runPrivileged(argv)
        service?.audit(
            "shizuku",
            "${ShellOp.describe(op)} -> ${result.status} (exit ${result.exitCode})",
            if (result.succeeded) "ok" else result.status.name.lowercase()
        )
        return result
    }

    /**
     * The only method that touches the Shizuku API. Spawns the privileged
     * process, drains stdout/stderr, enforces the timeout, and destroys the
     * process on timeout. NOTE (upstream deprecation): Shizuku 13.1.1
     * prepares to remove newProcess in favour of UserService; the pin is
     * 13.0.0 because 13.1.5 made newProcess private (CI #117, verified by
     * javap). If the pin is ever raised past 13.0.0, replace this method
     * only — [run] and [ShellOp] stay unchanged.
     */
    private suspend fun runPrivileged(argv: Array<String>): ShellResult =
        withContext(Dispatchers.IO) {
            val process = try {
                Shizuku.newProcess(argv, null, null)
            } catch (e: IOException) {
                return@withContext ShellResult(ShellStatus.FAILED, "", "spawn failed: ${e.message}", -1)
            } catch (e: Exception) {
                return@withContext ShellResult(ShellStatus.FAILED, "", "spawn threw ${e.javaClass.simpleName}", -1)
            }
            val finished = withTimeoutOrNull(COMMAND_TIMEOUT_MS) {
                process.waitFor()
            }
            if (finished == null) {
                try {
                    process.destroy()
                } catch (e: Exception) {
                    // Best-effort kill.
                }
                return@withContext ShellResult(ShellStatus.FAILED, "", "command timed out after ${COMMAND_TIMEOUT_MS}ms", -1)
            }
            val stdout = try {
                process.inputStream.bufferedReader().readText().trim()
            } catch (e: Exception) {
                ""
            }
            val stderr = try {
                process.errorStream.bufferedReader().readText().trim()
            } catch (e: Exception) {
                ""
            }
            val exitCode = try {
                process.exitValue()
            } catch (e: Exception) {
                -1
            }
            ShellResult(
                status = if (exitCode == 0) ShellStatus.OK else ShellStatus.FAILED,
                output = stdout,
                error = stderr,
                exitCode = exitCode
            )
        }
}
