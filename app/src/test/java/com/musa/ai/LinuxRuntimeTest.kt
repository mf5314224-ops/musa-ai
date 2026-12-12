package com.musa.ai

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * LinuxRuntimeTest — pure JVM unit tests for the PRoot foundation.
 * No Android, no real proot binary, no real rootfs: detection is
 * tested against temp directory layouts, and the one end-to-end
 * execute() test uses a FAKE proot shell script to prove wiring only.
 * A real binary + rootfs on device remain unproven until staged.
 */
class LinuxRuntimeTest {

    // -- helpers -------------------------------------------------------

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    private fun write(file: File, content: String = "x"): File {
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    private fun runtime(
        filesDir: File = tempDir("musa-linux-files"),
        nativeLibDir: File? = tempDir("musa-linux-native"),
        config: LinuxRuntimeConfig = LinuxRuntimeConfig()
    ): LinuxRuntime = LinuxRuntime(filesDir, nativeLibDir, config)

    /** Creates a complete-looking rootfs under [filesDir]. */
    private fun installRootfs(filesDir: File) {
        write(File(filesDir, "linux/rootfs/bin/sh"), "fake-shell")
        write(File(filesDir, "linux/rootfs/etc/os-release"), "ID=fake")
    }

    // -- Arabic labels ---------------------------------------------------

    @Test
    fun everyStateHasDistinctArabicLabelAndDescription() {
        val labels = LinuxRuntimeState.entries.map { it.arabicLabel }
        assertEquals(labels.size, labels.toSet().size)
        for (state in LinuxRuntimeState.entries) {
            assertTrue(state.arabicLabel.isNotBlank())
            assertTrue(state.arabicDescription.isNotBlank())
        }
    }

    // -- Config: no invented URL / checksum ------------------------------

    @Test
    fun rootfsConfigDefaultsToUnconfigured() {
        val config = LinuxRootfsConfig()
        assertNull(config.downloadUrl)
        assertNull(config.sha256)
        assertFalse(config.isDownloadConfigured)
    }

    @Test
    fun rootfsConfigRequiresHttpsAndWellFormedChecksum() {
        try {
            LinuxRootfsConfig(downloadUrl = "http://example.invalid/rootfs.tar.gz")
            fail("plain http URL must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            LinuxRootfsConfig(sha256 = "not-a-checksum")
            fail("malformed checksum must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        val configured = LinuxRootfsConfig(
            downloadUrl = "https://example.invalid/rootfs.tar.gz",
            sha256 = "a".repeat(64)
        )
        assertTrue(configured.isDownloadConfigured)
    }

    @Test
    fun runtimeConfigRejectsRelativeGuestPathsAndBadLimits() {
        try {
            LinuxRuntimeConfig(shell = "bin/sh")
            fail("relative shell must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            LinuxRuntimeConfig(defaultTimeoutMs = 0)
            fail("zero timeout must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            LinuxBindMount(hostPath = "/data/x", guestPath = "relative")
            fail("relative guest bind must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    // -- SHA-256 -----------------------------------------------------------

    @Test
    fun sha256MatchesKnownVectors() {
        // FIPS 180-4 examples.
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex("abc".toByteArray(Charsets.UTF_8))
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.hex(ByteArray(0))
        )
    }

    @Test
    fun sha256VerifyAcceptsMatchAndRejectsEverythingElse() {
        val file = write(File(tempDir("musa-sha"), "rootfs.tar.gz"), "abc")
        val good = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertTrue(Sha256.verify(file, good))
        assertTrue(Sha256.verify(file, good.uppercase()))
        assertFalse(Sha256.verify(file, "0".repeat(64)))
        // No pinned checksum must never count as verified.
        assertFalse(Sha256.verify(file, null))
        assertFalse(Sha256.verify(file, ""))
        assertFalse(Sha256.verify(file, "xyz"))
        assertFalse(Sha256.verify(File(file.parentFile, "missing.bin"), good))
    }

    @Test
    fun requireVerifiedGatesExtraction() {
        val file = write(File(tempDir("musa-sha-gate"), "rootfs.tar.gz"), "abc")
        val good = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        Sha256.requireVerified(file, good) // must not throw
        try {
            Sha256.requireVerified(file, "0".repeat(64))
            fail("mismatched checksum must throw")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.isNotBlank())
        }
        try {
            Sha256.requireVerified(file, null)
            fail("missing checksum must throw")
        } catch (expected: IllegalStateException) {
            // expected
        }
    }

    // -- Safe extract guard ------------------------------------------------

    @Test
    fun safeExtractAcceptsNormalRelativeEntries() {
        val rootfs = tempDir("musa-rootfs")
        assertEquals(
            File(rootfs, "etc/os-release").canonicalPath,
            SafeExtract.safeTarget(rootfs, "etc/os-release")!!.canonicalPath
        )
        assertEquals(
            File(rootfs, "usr/bin/sh").canonicalPath,
            SafeExtract.safeTarget(rootfs, "./usr/bin/sh")!!.canonicalPath
        )
        assertTrue(SafeExtract.isSafeEntryName("a/b/c.txt"))
    }

    @Test
    fun safeExtractRejectsTraversalAndAbsoluteEntries() {
        val rootfs = tempDir("musa-rootfs-evil")
        val evil = listOf(
            "../etc/passwd",
            "a/../../etc/passwd",
            "..",
            "/etc/passwd",
            "..\\..\\etc\\passwd",
            "a\\..\\..\\b",
            "C:/windows/system32",
            "",
            ".",
            "./",
            "a/\u0000/b"
        )
        for (entry in evil) {
            assertNull("entry must be rejected: $entry", SafeExtract.safeTarget(rootfs, entry))
            assertFalse("entry must be unsafe: $entry", SafeExtract.isSafeEntryName(entry))
        }
    }

    @Test
    fun safeLinkTargetStaysInsideRootfs() {
        assertTrue(SafeExtract.isSafeLinkTarget("usr/bin/sh", "dash"))
        assertTrue(SafeExtract.isSafeLinkTarget("usr/bin/sh", "../lib/dash"))
        assertFalse(SafeExtract.isSafeLinkTarget("usr/bin/sh", "../../../etc/passwd"))
        assertFalse(SafeExtract.isSafeLinkTarget("bin/sh", "/usr/bin/dash"))
        assertFalse(SafeExtract.isSafeLinkTarget("bin/sh", ""))
    }

    // -- ProotCommandBuilder -----------------------------------------------

    @Test
    fun builderProducesExpectedArgvAndEnvironment() {
        val proot = File("/native/libproot.so")
        val rootfs = File("/files/linux/rootfs")
        val command = ProotCommandBuilder.build(proot, rootfs, "echo hello")

        assertEquals(
            listOf(
                "/native/libproot.so",
                "--kill-on-exit",
                "-0",
                "-r", "/files/linux/rootfs",
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys",
                "-w", "/root",
                "/bin/sh", "-lc", "echo hello"
            ),
            command.argv
        )
        assertEquals("/root", command.environment["HOME"])
        assertTrue(command.environment["PATH"]!!.contains("/usr/bin"))
        assertEquals("xterm-256color", command.environment["TERM"])
        // Loader/tmp env only when those files were actually found.
        assertFalse(command.environment.containsKey("PROOT_LOADER"))
        assertFalse(command.environment.containsKey("PROOT_TMP_DIR"))
    }

    @Test
    fun builderHonoursConfigBindsLoaderAndTmpDir() {
        val config = LinuxRuntimeConfig(
            shell = "/bin/bash",
            workDir = "/home/user",
            homeDir = "/home/user",
            term = "vt100",
            fakeRoot = false,
            extraBinds = listOf(LinuxBindMount("/sdcard/Download", "/mnt/download"))
        )
        val command = ProotCommandBuilder.build(
            prootBinary = File("/native/libproot.so"),
            rootfsDir = File("/files/linux/rootfs"),
            userCommand = "ls -la",
            config = config,
            loaderBinary = File("/native/libproot-loader.so"),
            prootTmpDir = File("/files/linux/tmp")
        )
        assertFalse(command.argv.contains("-0"))
        assertTrue(command.argv.contains("/sdcard/Download:/mnt/download"))
        assertTrue(command.argv.contains("/home/user"))
        assertEquals("/bin/bash", command.argv[command.argv.size - 3])
        assertEquals("/home/user", command.environment["HOME"])
        assertEquals("vt100", command.environment["TERM"])
        assertEquals(
            "/native/libproot-loader.so", command.environment["PROOT_LOADER"]
        )
        assertEquals("/files/linux/tmp", command.environment["PROOT_TMP_DIR"])
    }

    @Test
    fun builderKeepsUserCommandAsOneArgvElementAndRejectsBlank() {
        val tricky = "echo 'it'\"s\"; rm -rf / # not a comment to us"
        val command = ProotCommandBuilder.build(
            File("/native/libproot.so"), File("/files/linux/rootfs"), tricky
        )
        // Verbatim single element after -lc: ProcessBuilder never
        // re-parses it through a host shell.
        assertEquals(tricky, command.argv.last())
        assertEquals("-lc", command.argv[command.argv.size - 2])
        try {
            ProotCommandBuilder.build(
                File("/native/libproot.so"), File("/files/linux/rootfs"), "   "
            )
            fail("blank command must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun shellQuoteEscapesSingleQuotes() {
        assertEquals("'echo hello'", ProotCommandBuilder.shellQuote("echo hello"))
        assertEquals("''", ProotCommandBuilder.shellQuote(""))
        assertEquals("'it'\\''s'", ProotCommandBuilder.shellQuote("it's"))
        val rendered = ProotCommandBuilder.build(
            File("/native/libproot.so"), File("/files/linux/rootfs"), "echo it's ok"
        ).toShellString()
        assertTrue(rendered.contains("'echo it'\\''s ok'"))
    }

    // -- Detection -----------------------------------------------------------

    @Test
    fun detectEmptyInstallIsNotInstalled() {
        val status = runtime().detect()
        assertEquals(LinuxRuntimeState.NotInstalled, status.state)
        assertNull(status.prootBinary)
        assertFalse(status.rootfsComplete)
    }

    @Test
    fun detectBinaryOnlyIsNotInstalled() {
        val native = tempDir("musa-native-only")
        write(File(native, "libproot.so"), "fake-proot")
        val status = runtime(nativeLibDir = native).detect()
        assertEquals(LinuxRuntimeState.NotInstalled, status.state)
        assertNotNull(status.prootBinary)
    }

    @Test
    fun detectRootfsWithoutBinaryIsMissingBinary() {
        val files = tempDir("musa-rootfs-only")
        installRootfs(files)
        val status = runtime(filesDir = files).detect()
        assertEquals(LinuxRuntimeState.MissingBinary, status.state)
        assertTrue(status.rootfsComplete)
    }

    @Test
    fun detectBinaryPlusCompleteRootfsIsReady() {
        val files = tempDir("musa-ready-files")
        val native = tempDir("musa-ready-native")
        installRootfs(files)
        write(File(native, "libproot.so"), "fake-proot")
        write(File(native, "libproot-loader.so"), "fake-loader")
        val status = runtime(files, native).detect()
        assertEquals(LinuxRuntimeState.Ready, status.state)
        assertEquals("libproot.so", status.prootBinary!!.name)
        assertEquals("libproot-loader.so", status.loaderBinary!!.name)
        assertEquals(
            File(files, "linux/rootfs").absolutePath,
            status.rootfsDir.absolutePath
        )
    }

    @Test
    fun detectPrefersNativeLibraryBinaryOverFilesDirFallback() {
        val files = tempDir("musa-pref-files")
        val native = tempDir("musa-pref-native")
        installRootfs(files)
        write(File(files, "bin/proot"), "fallback-proot")
        write(File(native, "libproot.so"), "native-proot")
        val rt = runtime(files, native)
        assertEquals("libproot.so", rt.findProotBinary()!!.name)
        // Fallback is used when the native one is absent.
        File(native, "libproot.so").delete()
        assertEquals("proot", rt.findProotBinary()!!.name)
    }

    @Test
    fun detectIgnoresEmptyBinaryAndIncompleteRootfs() {
        val files = tempDir("musa-incomplete-files")
        val native = tempDir("musa-incomplete-native")
        write(File(native, "libproot.so"), "") // zero bytes: not a binary
        write(File(files, "linux/rootfs/random.txt"), "partial extract")
        val status = runtime(files, native).detect()
        assertNull(status.prootBinary)
        assertFalse(status.rootfsComplete)
        // Rootfs present but binary missing wins over NotInstalled.
        assertEquals(LinuxRuntimeState.MissingBinary, status.state)
    }

    @Test
    fun detectInstallingAndFailedMarkers() {
        val files = tempDir("musa-markers-files")
        val native = tempDir("musa-markers-native")
        val rt = runtime(files, native)

        rt.markInstalling()
        assertEquals(LinuxRuntimeState.Installing, rt.detect().state)

        rt.markFailed("checksum mismatch")
        val failed = rt.detect()
        assertEquals(LinuxRuntimeState.Failed, failed.state)
        assertEquals("checksum mismatch", failed.failureReason)

        rt.clearFailed()
        assertEquals(LinuxRuntimeState.NotInstalled, rt.detect().state)
    }

    @Test
    fun detectReadyOverridesStaleFailureMarker() {
        val files = tempDir("musa-stale-files")
        val native = tempDir("musa-stale-native")
        installRootfs(files)
        write(File(native, "libproot.so"), "fake-proot")
        val rt = runtime(files, native)
        rt.markFailed("old failure")
        assertEquals(LinuxRuntimeState.Ready, rt.detect().state)
    }

    // -- Execution -----------------------------------------------------------

    @Test
    fun executeWhenNotReadyRunsNothingAndExplainsInArabic() {
        val result = runtime().execute("echo hello")
        assertNull(result.exitCode)
        assertEquals("", result.output)
        assertFalse(result.succeeded)
        assertNotNull(result.errorArabic)
        assertTrue(result.errorArabic!!.isNotBlank())
    }

    @Test
    fun executeWithFakeProotScriptProvesWiringOnly() {
        assumeTrue(File("/bin/sh").exists())
        val files = tempDir("musa-exec-files")
        installRootfs(files)
        // FAKE proot: ignores every argument, prints a marker. This
        // proves detect->build->ProcessBuilder wiring, NOT real PRoot.
        val fakeProot = write(
            File(files, "bin/proot"),
            "#!/bin/sh\necho guest-ok\nexit 0\n"
        )
        fakeProot.setExecutable(true)
        val rt = runtime(filesDir = files, nativeLibDir = tempDir("musa-exec-native"))
        assertEquals(LinuxRuntimeState.Ready, rt.detect().state)
        val result = rt.execute("echo hello")
        assertTrue(result.output.contains("guest-ok"))
        assertEquals(0, result.exitCode)
        assertTrue(result.succeeded)
    }

    @Test
    fun runProcessCapturesOutputExitCodeAndEnvironment() {
        assumeTrue(File("/bin/sh").exists())
        val ok = runProcessCapped(
            argv = listOf("/bin/sh", "-c", "echo \"hi-\$MUSA_TEST_VAR\""),
            environment = mapOf("MUSA_TEST_VAR" to "linux"),
            workingDirectory = null,
            timeoutMs = 5_000,
            maxOutputBytes = 4096
        )
        assertTrue(ok.output.contains("hi-linux"))
        assertEquals(0, ok.exitCode)
        assertTrue(ok.succeeded)

        val failing = runProcessCapped(
            argv = listOf("/bin/sh", "-c", "echo oops >&2; exit 3"),
            environment = emptyMap(),
            workingDirectory = null,
            timeoutMs = 5_000,
            maxOutputBytes = 4096
        )
        assertEquals(3, failing.exitCode)
        assertTrue(failing.output.contains("oops")) // stderr merged
        assertFalse(failing.succeeded)
    }

    @Test
    fun runProcessEnforcesTimeout() {
        assumeTrue(File("/bin/sh").exists())
        val result = runProcessCapped(
            argv = listOf("/bin/sh", "-c", "sleep 5"),
            environment = emptyMap(),
            workingDirectory = null,
            timeoutMs = 200,
            maxOutputBytes = 4096
        )
        assertTrue(result.timedOut)
        assertNull(result.exitCode)
        assertFalse(result.succeeded)
        assertTrue(result.durationMs < 4_000)
    }

    @Test
    fun runProcessCapsOutput() {
        assumeTrue(File("/bin/sh").exists())
        val result = runProcessCapped(
            argv = listOf(
                "/bin/sh", "-c",
                "i=0; while [ \$i -lt 5000 ]; do printf x; i=\$((i+1)); done"
            ),
            environment = emptyMap(),
            workingDirectory = null,
            timeoutMs = 10_000,
            maxOutputBytes = 1024
        )
        assertEquals(0, result.exitCode)
        assertTrue(result.outputTruncated)
        assertTrue(result.output.length <= 1024)
    }
}
