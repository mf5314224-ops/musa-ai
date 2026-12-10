package com.musa.ai

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/*
 * LinuxRuntime — in-app Linux (PRoot) foundation. STAGE 1 ONLY.
 * ============================================================================
 * Upload path: app/src/main/java/com/musa/ai/LinuxRuntime.kt
 * Tests:       app/src/test/java/com/musa/ai/LinuxRuntimeTest.kt
 *
 * HONEST SCOPE — what this file is and is NOT:
 *  - It is the detection / verification / command-building / execution
 *    foundation for running a Linux userland inside Musa AI via PRoot
 *    (ptrace-based, NO real root, NO kernel, NO VM).
 *  - It does NOT bundle a proot binary and does NOT bundle a rootfs.
 *    Nothing here downloads anything, and no download URL is invented:
 *    [LinuxRootfsConfig.downloadUrl] / [LinuxRootfsConfig.sha256] are
 *    nullable and default to null until a real, licensed rootfs source
 *    is chosen and its checksum is pinned by a human.
 *  - It never claims "Ubuntu" (or any distro) is installed. [detect]
 *    reports [LinuxRuntimeState.Ready] only when a real proot binary
 *    AND a real, complete-looking rootfs are actually on disk.
 *  - There is deliberately NO tar extractor yet. What exists is the
 *    safety gate an extractor must pass first: SHA-256 verification of
 *    the tarball ([Sha256.requireVerified]) and the pure path-traversal
 *    guard ([SafeExtract]). Extracting an unverified archive, or an
 *    archive whose entries escape the rootfs, must stay impossible.
 *
 * Where things live on device:
 *  - proot binary, preferred: <nativeLibraryDir>/libproot.so
 *    (packaged in jniLibs; Android allows executing code from the
 *    native library dir, while executing from the writable filesDir
 *    is blocked by W^X policy on modern targetSdk — so the filesDir
 *    location below is a fallback for sideloaded/dev setups only and
 *    may legitimately fail to launch on a release build).
 *  - proot binary, fallback:  <filesDir>/bin/proot
 *  - optional proot loader:   <nativeLibraryDir>/libproot-loader.so
 *    (or <filesDir>/bin/proot-loader) — exported as PROOT_LOADER when
 *    present, which PRoot builds for Android typically require.
 *  - rootfs:                  <filesDir>/linux/rootfs
 *  - host scratch for PRoot:  <filesDir>/linux/tmp  (PROOT_TMP_DIR)
 *  - install markers:         <filesDir>/linux/.installing
 *                             <filesDir>/linux/.install-failed
 *
 * Dependencies: NONE added. java.io / java.security / ProcessBuilder
 * only. All decision logic (state detection from a directory layout,
 * checksum, traversal guard, argv building, shell quoting) is pure or
 * file-based and unit-tested on the JVM; the only Android touchpoint
 * is [LinuxRuntime.fromContext].
 */

// ---------------------------------------------------------------------------
// States + Arabic labels
// ---------------------------------------------------------------------------

/** Lifecycle state of the in-app Linux runtime, as actually found on disk. */
enum class LinuxRuntimeState {
    /** No usable rootfs yet (binary may or may not be present). */
    NotInstalled,

    /** An install is in progress (marker file present). */
    Installing,

    /** proot binary + complete rootfs both present: commands can run. */
    Ready,

    /** A rootfs is present but no proot binary was found to run it. */
    MissingBinary,

    /** A previous install attempt failed (marker file with a reason). */
    Failed
}

/** Short Arabic label for UI. Never overstates what is installed. */
val LinuxRuntimeState.arabicLabel: String
    get() = when (this) {
        LinuxRuntimeState.NotInstalled -> "لينكس غير مثبّت"
        LinuxRuntimeState.Installing -> "جارٍ تثبيت لينكس…"
        LinuxRuntimeState.Ready -> "لينكس جاهز"
        LinuxRuntimeState.MissingBinary -> "ملف تشغيل لينكس (PRoot) غير موجود"
        LinuxRuntimeState.Failed -> "فشل تثبيت لينكس"
    }

/** One-line Arabic explanation of the state, for UI subtitles / logs. */
val LinuxRuntimeState.arabicDescription: String
    get() = when (this) {
        LinuxRuntimeState.NotInstalled ->
            "لا يوجد نظام لينكس داخل التطبيق بعد."
        LinuxRuntimeState.Installing ->
            "يتم تجهيز نظام لينكس الآن، انتظر حتى يكتمل."
        LinuxRuntimeState.Ready ->
            "يمكن تشغيل أوامر لينكس داخل التطبيق."
        LinuxRuntimeState.MissingBinary ->
            "ملفات لينكس موجودة لكن أداة التشغيل PRoot غير موجودة."
        LinuxRuntimeState.Failed ->
            "حدث خطأ أثناء التثبيت، ويمكن المحاولة مرة أخرى."
    }

// ---------------------------------------------------------------------------
// Configuration (no invented URL / checksum)
// ---------------------------------------------------------------------------

/**
 * Where a rootfs tarball WOULD come from. Both fields default to null:
 * until a real source is chosen and pinned, downloading is not
 * configured and any future installer must refuse to proceed.
 */
data class LinuxRootfsConfig(
    /** HTTPS URL of the rootfs tarball, or null = not configured. */
    val downloadUrl: String? = null,
    /** Expected SHA-256 (64 hex chars) of the tarball, or null. */
    val sha256: String? = null,
    /** Local file name the tarball is stored under before extraction. */
    val archiveName: String = "rootfs.tar.gz"
) {
    init {
        require(downloadUrl == null || downloadUrl.startsWith("https://")) {
            "rootfs downloadUrl must be https:// (was: $downloadUrl)"
        }
        require(sha256 == null || Sha256.isWellFormed(sha256)) {
            "rootfs sha256 must be 64 hex characters"
        }
        require(archiveName.isNotBlank() && '/' !in archiveName && '\\' !in archiveName) {
            "archiveName must be a plain file name"
        }
    }

    /** True only when BOTH a URL and a pinned checksum exist. */
    val isDownloadConfigured: Boolean
        get() = downloadUrl != null && sha256 != null
}

/** One host->guest bind mount for PRoot (`-b host:guest`). */
data class LinuxBindMount(val hostPath: String, val guestPath: String) {
    init {
        require(hostPath.startsWith("/") && guestPath.startsWith("/")) {
            "bind paths must be absolute: $hostPath -> $guestPath"
        }
        require(':' !in hostPath && ':' !in guestPath) {
            "bind paths must not contain ':' (PRoot -b separator)"
        }
        require('\n' !in hostPath && '\n' !in guestPath) {
            "bind paths must not contain newlines"
        }
    }
}

/** Tunables for the guest session. Defaults assume a minimal rootfs. */
data class LinuxRuntimeConfig(
    val rootfs: LinuxRootfsConfig = LinuxRootfsConfig(),
    /** Guest shell, absolute path inside the rootfs. */
    val shell: String = "/bin/sh",
    /** Guest working directory (`proot -w`). */
    val workDir: String = "/root",
    /** Guest HOME. */
    val homeDir: String = "/root",
    /** Guest TERM. */
    val term: String = "xterm-256color",
    /** Guest PATH. */
    val guestPath: String = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
    /**
     * PRoot `-0`: fake uid/gid 0 inside the guest. This is NOT real
     * root on the phone; it only makes guest tools that expect root
     * (package managers etc.) behave. Default on, as in proot-distro.
     */
    val fakeRoot: Boolean = true,
    /** Extra binds beyond the always-present /dev, /proc, /sys. */
    val extraBinds: List<LinuxBindMount> = emptyList(),
    /** Default per-command timeout. */
    val defaultTimeoutMs: Long = 30_000L,
    /** Default cap on captured output, in bytes. */
    val maxOutputBytes: Int = 64 * 1024
) {
    init {
        require(shell.startsWith("/")) { "shell must be an absolute guest path" }
        require(workDir.startsWith("/")) { "workDir must be an absolute guest path" }
        require(homeDir.startsWith("/")) { "homeDir must be an absolute guest path" }
        require(term.isNotBlank() && '\n' !in term) { "term must be a plain value" }
        require(guestPath.isNotBlank() && '\n' !in guestPath) { "guestPath must be a plain value" }
        require(defaultTimeoutMs > 0) { "defaultTimeoutMs must be > 0" }
        require(maxOutputBytes > 0) { "maxOutputBytes must be > 0" }
    }
}

// ---------------------------------------------------------------------------
// SHA-256 verification (gate before any extraction)
// ---------------------------------------------------------------------------

/** SHA-256 helpers. Verification is mandatory before extracting a rootfs. */
object Sha256 {

    private const val HEX = "0123456789abcdef"

    /** True when [value] is exactly 64 hex characters (any case). */
    fun isWellFormed(value: String): Boolean {
        val v = value.trim()
        return v.length == 64 && v.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }

    /** Lowercase hex SHA-256 of [bytes]. */
    fun hex(bytes: ByteArray): String = toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Lowercase hex SHA-256 of everything readable from [input]. Caller closes it. */
    fun hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
        return toHex(digest.digest())
    }

    /** Lowercase hex SHA-256 of [file]'s contents. */
    fun hex(file: File): String = file.inputStream().use { hex(it) }

    /**
     * True only when [file] exists and its SHA-256 equals [expected]
     * (case-insensitive). A null/blank/malformed expectation is NEVER
     * a match: "no checksum pinned" must not silently mean "verified".
     */
    fun verify(file: File, expected: String?): Boolean {
        if (expected == null || !isWellFormed(expected)) return false
        if (!file.isFile) return false
        val actual = hex(file)
        return MessageDigest.isEqual(
            actual.toByteArray(Charsets.US_ASCII),
            expected.trim().lowercase().toByteArray(Charsets.US_ASCII)
        )
    }

    /**
     * The pre-extraction gate: returns normally only when [file]
     * matches [expected]; throws [IllegalStateException] with an
     * Arabic, user-showable reason otherwise (missing file, no pinned
     * checksum, or mismatch). An installer MUST call this before
     * extracting a downloaded rootfs tarball.
     */
    fun requireVerified(file: File, expected: String?) {
        if (expected == null || !isWellFormed(expected)) {
            throw IllegalStateException(
                "لا توجد بصمة تحقق (SHA-256) مثبتة لملف لينكس، تم إيقاف التثبيت حفاظًا على الأمان."
            )
        }
        if (!file.isFile) {
            throw IllegalStateException("ملف لينكس غير موجود: ${file.name}")
        }
        val actual = hex(file)
        val matches = MessageDigest.isEqual(
            actual.toByteArray(Charsets.US_ASCII),
            expected.trim().lowercase().toByteArray(Charsets.US_ASCII)
        )
        if (!matches) {
            throw IllegalStateException(
                "بصمة ملف لينكس لا تطابق البصمة المتوقعة، تم إيقاف التثبيت حفاظًا على الأمان."
            )
        }
    }

    private fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v shr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }
}

// ---------------------------------------------------------------------------
// Safe extraction guard (pure functions; no extractor yet)
// ---------------------------------------------------------------------------

/**
 * Path-traversal guard for a future tar extractor. Pure: decisions are
 * made from the entry name alone, before anything touches the disk.
 *
 * Rules: an entry must be relative, must not contain NUL, backslashes
 * are treated as separators too (a Windows-crafted archive must not
 * smuggle `..\`), `.` segments are dropped, and any `..` segment —
 * or an empty result — rejects the entry. Link targets are checked
 * the same way, relative to the directory containing the link.
 * An extractor must ALSO refuse to follow symlinks already on disk
 * when writing (check each parent component); this guard covers the
 * archive-supplied names/targets, which is the part testable purely.
 */
object SafeExtract {

    /**
     * The file [entryName] would be extracted to under [rootfsDir],
     * or null when the entry is unsafe and must be rejected/skipped.
     */
    fun safeTarget(rootfsDir: File, entryName: String): File? {
        val segments = safeSegments(entryName) ?: return null
        if (segments.isEmpty()) return null
        var target = rootfsDir
        for (segment in segments) target = File(target, segment)
        // Second layer: canonical containment (catches anything the
        // segment rules missed, e.g. odd separators on this platform).
        val rootCanonical = rootfsDir.canonicalPath
        val targetCanonical = target.canonicalPath
        if (targetCanonical != rootCanonical &&
            !targetCanonical.startsWith(rootCanonical + File.separator)
        ) {
            return null
        }
        return target
    }

    /** True when [entryName] is a safe relative archive entry name. */
    fun isSafeEntryName(entryName: String): Boolean {
        val segments = safeSegments(entryName) ?: return false
        return segments.isNotEmpty()
    }

    /**
     * True when a symlink/hardlink at [entryName] pointing to
     * [linkTarget] stays inside the rootfs. Absolute link targets are
     * rejected: inside a rootfs they are common (e.g. /bin/sh ->
     * /usr/bin/dash) but resolving them safely is the extractor's job
     * at write time, so this conservative guard says no for now.
     */
    fun isSafeLinkTarget(entryName: String, linkTarget: String): Boolean {
        if (linkTarget.isBlank() || '\u0000' in linkTarget) return false
        if (linkTarget.startsWith("/") || linkTarget.startsWith("\\")) return false
        val entrySegments = safeSegments(entryName) ?: return false
        if (entrySegments.isEmpty()) return false
        // Resolve the target relative to the link's parent directory.
        val resolved = entrySegments.dropLast(1).toMutableList()
        for (segment in linkTarget.replace('\\', '/').split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    if (resolved.isEmpty()) return false
                    resolved.removeAt(resolved.lastIndex)
                }
                else -> resolved.add(segment)
            }
        }
        return resolved.isNotEmpty()
    }

    /** Normalized safe segments, or null when the name is unsafe. */
    private fun safeSegments(entryName: String): List<String>? {
        if (entryName.isBlank() || '\u0000' in entryName) return null
        val normalized = entryName.replace('\\', '/')
        if (normalized.startsWith("/")) return null
        // Windows drive form ("C:/...") must not slip through as relative.
        if (normalized.length >= 2 && normalized[1] == ':' &&
            (normalized[0] in 'A'..'Z' || normalized[0] in 'a'..'z')
        ) {
            return null
        }
        val segments = mutableListOf<String>()
        for (segment in normalized.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> return null
                else -> segments.add(segment)
            }
        }
        return segments
    }
}

// ---------------------------------------------------------------------------
// PRoot command building (pure / testable)
// ---------------------------------------------------------------------------

/** A fully-built guest command: argv + environment for ProcessBuilder. */
data class ProotCommand(
    val argv: List<String>,
    val environment: Map<String, String>
) {
    /** Display form: every argv element single-quote escaped. For logs/UI only. */
    fun toShellString(): String = argv.joinToString(" ") { ProotCommandBuilder.shellQuote(it) }
}

/**
 * Builds `proot -r <rootfs> -b /dev -b /proc -b /sys [-0] -w <workDir>
 * <shell> -lc <command>` argv lists. Pure: no I/O, fully unit-tested.
 *
 * Note on quoting: argv is handed to ProcessBuilder directly, so the
 * user command travels as ONE argv element after `-lc` and needs no
 * escaping — escaping it there would corrupt it. Single-quote escaping
 * ([shellQuote]) is applied where a command is rendered as a shell
 * STRING ([ProotCommand.toShellString]), which is the only place a
 * shell would re-parse it.
 */
object ProotCommandBuilder {

    /** Guest paths always bound from the host. */
    val DEFAULT_BINDS: List<String> = listOf("/dev", "/proc", "/sys")

    fun build(
        prootBinary: File,
        rootfsDir: File,
        userCommand: String,
        config: LinuxRuntimeConfig = LinuxRuntimeConfig(),
        loaderBinary: File? = null,
        prootTmpDir: File? = null
    ): ProotCommand {
        require(userCommand.isNotBlank()) { "userCommand must not be blank" }
        require('\u0000' !in userCommand) { "userCommand must not contain NUL" }

        val argv = mutableListOf<String>()
        argv.add(prootBinary.absolutePath)
        // Kill guest children when the proot process exits, so a timed
        // out command does not leave orphans holding the rootfs.
        argv.add("--kill-on-exit")
        if (config.fakeRoot) argv.add("-0")
        argv.add("-r")
        argv.add(rootfsDir.absolutePath)
        for (bind in DEFAULT_BINDS) {
            argv.add("-b")
            argv.add(bind)
        }
        for (bind in config.extraBinds) {
            argv.add("-b")
            argv.add("${bind.hostPath}:${bind.guestPath}")
        }
        argv.add("-w")
        argv.add(config.workDir)
        argv.add(config.shell)
        argv.add("-lc")
        argv.add(userCommand)

        val environment = linkedMapOf(
            "HOME" to config.homeDir,
            "PATH" to config.guestPath,
            "TERM" to config.term,
            "USER" to "root",
            "LANG" to "C.UTF-8"
        )
        if (loaderBinary != null) {
            environment["PROOT_LOADER"] = loaderBinary.absolutePath
        }
        if (prootTmpDir != null) {
            environment["PROOT_TMP_DIR"] = prootTmpDir.absolutePath
        }
        return ProotCommand(argv = argv, environment = environment)
    }

    /**
     * POSIX single-quote escaping: wrap in '...', and render each
     * embedded ' as '\'' (close, escaped quote, reopen). Safe for
     * rendering one argv element inside a shell command string.
     */
    fun shellQuote(value: String): String {
        if (value.isEmpty()) return "''"
        return "'" + value.replace("'", "'\\''") + "'"
    }
}

// ---------------------------------------------------------------------------
// Process execution with timeout + output cap
// ---------------------------------------------------------------------------

/** Outcome of one guest (or host) process run. Never fakes success. */
data class LinuxExecResult(
    /** Process exit code, or null when it never ran / was killed on timeout. */
    val exitCode: Int?,
    /** Captured stdout+stderr (merged), capped at the configured size. */
    val output: String,
    /** True when the timeout fired and the process was destroyed. */
    val timedOut: Boolean,
    /** True when output exceeded the cap and the tail was dropped. */
    val outputTruncated: Boolean,
    /** Wall-clock duration of the run. */
    val durationMs: Long,
    /** Arabic, user-showable error when the command could not run at all. */
    val errorArabic: String? = null
) {
    val succeeded: Boolean
        get() = !timedOut && errorArabic == null && exitCode == 0
}

/**
 * Runs [argv] via ProcessBuilder with a hard timeout and an output
 * cap. Output is drained on a reader thread (discarding beyond the
 * cap) so a chatty guest can neither deadlock on a full pipe nor
 * exhaust memory. On timeout: destroy(), brief grace, destroyForcibly().
 */
internal fun runProcessCapped(
    argv: List<String>,
    environment: Map<String, String>,
    workingDirectory: File?,
    timeoutMs: Long,
    maxOutputBytes: Int
): LinuxExecResult {
    require(argv.isNotEmpty()) { "argv must not be empty" }
    require(timeoutMs > 0) { "timeoutMs must be > 0" }
    require(maxOutputBytes > 0) { "maxOutputBytes must be > 0" }

    val startedAt = System.currentTimeMillis()
    val builder = ProcessBuilder(argv)
        .redirectErrorStream(true)
    if (workingDirectory != null) builder.directory(workingDirectory)
    builder.environment().putAll(environment)

    val process: Process = try {
        builder.start()
    } catch (e: Exception) {
        return LinuxExecResult(
            exitCode = null,
            output = "",
            timedOut = false,
            outputTruncated = false,
            durationMs = System.currentTimeMillis() - startedAt,
            errorArabic = "تعذر تشغيل لينكس: ${e.message ?: e.javaClass.simpleName}"
        )
    }

    val captured = StringBuilder()
    var truncated = false
    val reader = Thread {
        try {
            process.inputStream.use { input ->
                val buffer = ByteArray(8192)
                var keptBytes = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (keptBytes < maxOutputBytes) {
                        val keep = minOf(read, maxOutputBytes - keptBytes)
                        synchronized(captured) {
                            captured.append(String(buffer, 0, keep, Charsets.UTF_8))
                        }
                        keptBytes += keep
                        if (keep < read) truncated = true
                    } else {
                        truncated = true
                    }
                }
            }
        } catch (_: Exception) {
            // Stream closed by destroy(): whatever was captured stands.
        }
    }
    reader.isDaemon = true
    reader.start()

    var timedOut = false
    var exitCode: Int? = null
    try {
        if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            exitCode = process.exitValue()
        } else {
            timedOut = true
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                process.waitFor(500, TimeUnit.MILLISECONDS)
            }
        }
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        process.destroyForcibly()
        return LinuxExecResult(
            exitCode = null,
            output = synchronized(captured) { captured.toString() },
            timedOut = false,
            outputTruncated = truncated,
            durationMs = System.currentTimeMillis() - startedAt,
            errorArabic = "تم إيقاف أمر لينكس قبل اكتماله."
        )
    }
    reader.join(1_000)

    return LinuxExecResult(
        exitCode = exitCode,
        output = synchronized(captured) { captured.toString() },
        timedOut = timedOut,
        outputTruncated = truncated,
        durationMs = System.currentTimeMillis() - startedAt,
        errorArabic = if (timedOut) "انتهت مهلة أمر لينكس وتم إيقافه." else null
    )
}

// ---------------------------------------------------------------------------
// Runtime: detection + execution over a real directory layout
// ---------------------------------------------------------------------------

/** Snapshot of what [LinuxRuntime.detect] actually found on disk. */
data class LinuxRuntimeStatus(
    val state: LinuxRuntimeState,
    /** proot binary found, or null. */
    val prootBinary: File?,
    /** proot loader found, or null. */
    val loaderBinary: File?,
    /** Rootfs directory (whether or not it exists yet). */
    val rootfsDir: File,
    /** True when the rootfs looks complete (shell / os-release / ready marker). */
    val rootfsComplete: Boolean,
    /** Failure reason from the marker file, when state == Failed. */
    val failureReason: String? = null
) {
    val arabicLabel: String get() = state.arabicLabel
    val arabicDescription: String get() = state.arabicDescription
}

/**
 * The runtime over one app's directories. Construct via [fromContext]
 * on device, or directly with temp dirs in JVM tests.
 */
class LinuxRuntime(
    private val filesDir: File,
    private val nativeLibraryDir: File?,
    val config: LinuxRuntimeConfig = LinuxRuntimeConfig()
) {

    /** <filesDir>/linux */
    val linuxDir: File = File(filesDir, "linux")

    /** <filesDir>/linux/rootfs */
    val rootfsDir: File = File(linuxDir, "rootfs")

    /** <filesDir>/linux/tmp — PRoot scratch (PROOT_TMP_DIR). */
    val prootTmpDir: File = File(linuxDir, "tmp")

    private val installingMarker: File = File(linuxDir, ".installing")
    private val failedMarker: File = File(linuxDir, ".install-failed")

    /** Marker written by a future installer after a verified extract. */
    val rootfsReadyMarker: File = File(rootfsDir, ".musa-rootfs-ready")

    /**
     * Finds the proot binary: nativeLibraryDir/libproot.so first
     * (the only location release Android reliably lets us execute),
     * then filesDir/bin/proot as a dev/sideload fallback.
     * Existence + non-empty is the test; the executable bit is not
     * required because packaged .so files do not always carry it.
     */
    fun findProotBinary(): File? {
        val candidates = mutableListOf<File>()
        if (nativeLibraryDir != null) candidates.add(File(nativeLibraryDir, "libproot.so"))
        candidates.add(File(File(filesDir, "bin"), "proot"))
        return candidates.firstOrNull { it.isFile && it.length() > 0 }
    }

    /** Finds the optional PRoot loader next to wherever proot lives. */
    fun findLoaderBinary(): File? {
        val candidates = mutableListOf<File>()
        if (nativeLibraryDir != null) candidates.add(File(nativeLibraryDir, "libproot-loader.so"))
        candidates.add(File(File(filesDir, "bin"), "proot-loader"))
        return candidates.firstOrNull { it.isFile && it.length() > 0 }
    }

    /**
     * A rootfs counts as complete only with positive evidence:
     * the installer's ready-marker, a guest shell, or an os-release.
     * An empty/partial directory is NOT "installed".
     */
    fun isRootfsComplete(): Boolean {
        if (!rootfsDir.isDirectory) return false
        return rootfsReadyMarker.isFile ||
            File(rootfsDir, "bin/sh").exists() ||
            File(rootfsDir, "etc/os-release").isFile
    }

    private fun rootfsPresent(): Boolean =
        rootfsDir.isDirectory && (rootfsDir.list()?.isNotEmpty() == true)

    /**
     * Reports the state as found on disk. Precedence:
     * Installing (marker) > Ready (binary + complete rootfs, which
     * also overrides a stale failure marker) > Failed (marker) >
     * MissingBinary (rootfs present, no binary) > NotInstalled.
     */
    fun detect(): LinuxRuntimeStatus {
        val proot = findProotBinary()
        val loader = findLoaderBinary()
        val complete = isRootfsComplete()

        if (installingMarker.isFile) {
            return LinuxRuntimeStatus(
                LinuxRuntimeState.Installing, proot, loader, rootfsDir, complete
            )
        }
        if (proot != null && complete) {
            return LinuxRuntimeStatus(
                LinuxRuntimeState.Ready, proot, loader, rootfsDir, complete
            )
        }
        if (failedMarker.isFile) {
            val reason = try {
                failedMarker.readText(Charsets.UTF_8).trim().ifBlank { null }
            } catch (_: Exception) {
                null
            }
            return LinuxRuntimeStatus(
                LinuxRuntimeState.Failed, proot, loader, rootfsDir, complete,
                failureReason = reason
            )
        }
        if (proot == null && rootfsPresent()) {
            return LinuxRuntimeStatus(
                LinuxRuntimeState.MissingBinary, null, loader, rootfsDir, complete
            )
        }
        return LinuxRuntimeStatus(
            LinuxRuntimeState.NotInstalled, proot, loader, rootfsDir, complete
        )
    }

    // -- Install markers (used by the future installer; harmless now) --

    /** Marks an install as in progress so [detect] reports Installing. */
    fun markInstalling() {
        linuxDir.mkdirs()
        failedMarker.delete()
        installingMarker.writeText(
            System.currentTimeMillis().toString(), Charsets.UTF_8
        )
    }

    /** Clears the installing marker (call on success AND on failure). */
    fun clearInstalling() {
        installingMarker.delete()
    }

    /** Records an install failure with a human-readable reason. */
    fun markFailed(reason: String) {
        linuxDir.mkdirs()
        installingMarker.delete()
        failedMarker.writeText(reason, Charsets.UTF_8)
    }

    /** Clears a recorded failure (e.g. before retrying an install). */
    fun clearFailed() {
        failedMarker.delete()
    }

    // -- Execution --

    /**
     * Runs [userCommand] in the guest shell (`<shell> -lc <command>`)
     * when — and only when — [detect] reports Ready. In every other
     * state it returns an Arabic error result WITHOUT launching
     * anything: no fake output, no pretend Linux.
     *
     * Blocking call: invoke from a background thread / IO dispatcher.
     */
    fun execute(
        userCommand: String,
        timeoutMs: Long = config.defaultTimeoutMs,
        maxOutputBytes: Int = config.maxOutputBytes
    ): LinuxExecResult {
        val status = detect()
        val proot = status.prootBinary
        if (status.state != LinuxRuntimeState.Ready || proot == null) {
            return LinuxExecResult(
                exitCode = null,
                output = "",
                timedOut = false,
                outputTruncated = false,
                durationMs = 0,
                errorArabic = status.arabicLabel + " — " + status.arabicDescription
            )
        }
        prootTmpDir.mkdirs()
        val command = ProotCommandBuilder.build(
            prootBinary = proot,
            rootfsDir = rootfsDir,
            userCommand = userCommand,
            config = config,
            loaderBinary = status.loaderBinary,
            prootTmpDir = prootTmpDir
        )
        return runProcessCapped(
            argv = command.argv,
            environment = command.environment,
            workingDirectory = linuxDir,
            timeoutMs = timeoutMs,
            maxOutputBytes = maxOutputBytes
        )
    }

    companion object {
        /** Builds the runtime from the app's real directories. */
        fun fromContext(
            context: Context,
            config: LinuxRuntimeConfig = LinuxRuntimeConfig()
        ): LinuxRuntime {
            val nativeLib = context.applicationInfo.nativeLibraryDir
            return LinuxRuntime(
                filesDir = context.filesDir,
                nativeLibraryDir = if (nativeLib.isNullOrBlank()) null else File(nativeLib),
                config = config
            )
        }
    }
}
