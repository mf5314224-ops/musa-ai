package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

/** Pinned rootfs + tar extractor safety (no network). */
class LinuxDownloaderTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test fun pinIsWellFormed() {
        assertTrue(LinuxRootfsPin.config.isDownloadConfigured)
        assertTrue(LinuxRootfsPin.DOWNLOAD_URL.startsWith("https://"))
        assertTrue(Sha256.isWellFormed(LinuxRootfsPin.SHA256))
        assertEquals(29_870_567L, LinuxRootfsPin.SIZE_BYTES)
    }

    private fun tarGz(entries: List<Triple<String, ByteArray, Char>>): File {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { gz ->
            for ((name, data, type) in entries) {
                val header = ByteArray(512)
                fun put(offset: Int, text: String) {
                    text.toByteArray().copyInto(header, offset)
                }
                put(0, name)
                put(100, "0000755\u0000")
                put(124, data.size.toString(8).padStart(11, '0') + "\u0000")
                put(136, "00000000000\u0000")
                header[156] = type.code.toByte()
                if (type == '2') put(157, String(data))
                gz.write(header)
                if (type == '0') {
                    gz.write(data)
                    val pad = (512 - data.size % 512) % 512
                    gz.write(ByteArray(pad))
                }
            }
            gz.write(ByteArray(1024))
        }
        return File(tmp.root, "rootfs.tar.gz").apply { writeBytes(out.toByteArray()) }
    }

    @Test fun extractsFilesAndSymlink() {
        val archive = tarGz(
            listOf(
                Triple("etc/os-release", "ID=ubuntu\n".toByteArray(), '0'),
                Triple("bin/sh", "dash".toByteArray(), '2')
            )
        )
        val dest = File(tmp.root, "rootfs").apply { mkdirs() }
        assertEquals(2, TarGzExtractor.extract(archive, dest))
        assertEquals("ID=ubuntu\n", File(dest, "etc/os-release").readText())
        assertTrue(java.nio.file.Files.isSymbolicLink(File(dest, "bin/sh").toPath()))
    }

    @Test fun traversalEntryIsSkipped() {
        val archive = tarGz(
            listOf(
                Triple("../evil.txt", "x".toByteArray(), '0'),
                Triple("ok.txt", "y".toByteArray(), '0')
            )
        )
        val dest = File(tmp.root, "rootfs2").apply { mkdirs() }
        TarGzExtractor.extract(archive, dest)
        assertFalse(File(tmp.root, "evil.txt").exists())
        assertTrue(File(dest, "ok.txt").isFile)
    }
}
