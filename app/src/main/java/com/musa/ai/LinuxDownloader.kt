package com.musa.ai

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream

/*
 * LinuxDownloader — pinned Ubuntu rootfs download + safe extract.
 * Upload path: app/src/main/java/com/musa/ai/LinuxDownloader.kt
 *
 * Pin verified 2026-12-13 against the noble release SHA256SUMS on a
 * Canonical cdimage mirror (see ci-upload/linux-finish/PLAN.md):
 * ubuntu-base-24.04.4-base-arm64.tar.gz, 29,870,567 bytes.
 * The tarball is downloaded UNMODIFIED at install time (not bundled,
 * not redistributed by Musa AI); Canonical IP policy permits
 * redistribution of unmodified Ubuntu, and component licences inside
 * the rootfs are their own. PRoot itself is GPL-2.0-or-later and is
 * fetched at build time by scripts/fetch-proot.sh (pinned Termux
 * .deb + SHA-256), never downloaded by this file.
 *
 * Safety: HTTPS only, Range-resume into .part, SHA-256 gate BEFORE
 * extraction (Sha256.requireVerified), tar entries pass SafeExtract,
 * symlinked parents are never followed while writing, extraction
 * goes to rootfs.tmp and is renamed into place only when complete.
 * No new dependencies: HttpURLConnection + GZIPInputStream + a small
 * ustar/pax reader below.
 */
object LinuxRootfsPin {
    const val VERSION = "24.04.4"
    const val ARCHIVE_NAME = "ubuntu-base-24.04.4-base-arm64.tar.gz"
    const val DOWNLOAD_URL =
        "https://ftp.kaist.ac.kr/ubuntu-cdimage/ubuntu-base/releases/noble/release/" +
            "ubuntu-base-24.04.4-base-arm64.tar.gz"
    const val SHA256 =
        "04207713ece899c3740823d33690441ad3a7f0ded1101aca744e2b0f37ac7ff2"
    const val SIZE_BYTES = 29_870_567L

    val config: LinuxRootfsConfig
        get() = LinuxRootfsConfig(
            downloadUrl = DOWNLOAD_URL,
            sha256 = SHA256,
            archiveName = ARCHIVE_NAME
        )
}

/** Progress phases for the install UI. */
enum class LinuxInstallPhase { Downloading, Verifying, Extracting, Done }

data class LinuxInstallProgress(
    val phase: LinuxInstallPhase,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = LinuxRootfsPin.SIZE_BYTES,
    val extractedEntries: Int = 0
)

/**
 * Downloads + installs the pinned rootfs under [runtime]'s linux dir.
 * Blocking: call from Dispatchers.IO. [cancel] keeps the .part file
 * so a later run resumes; a hash mismatch deletes the archive.
 */
class LinuxDownloader(
    private val runtime: LinuxRuntime,
    private val config: LinuxRootfsConfig = LinuxRootfsPin.config
) {
    private val cancelled = AtomicBoolean(false)

    fun cancel() = cancelled.set(true)

    fun install(onProgress: (LinuxInstallProgress) -> Unit = {}) {
        require(config.isDownloadConfigured) { "rootfs download not configured" }
        val linuxDir = runtime.linuxDir.apply { mkdirs() }
        val archive = File(linuxDir, config.archiveName)
        val part = File(linuxDir, config.archiveName + ".part")
        runtime.markInstalling()
        try {
            if (!(archive.isFile && Sha256.verify(archive, config.sha256))) {
                download(part, onProgress)
                if (!part.renameTo(archive)) {
                    part.copyTo(archive, overwrite = true); part.delete()
                }
            }
            onProgress(LinuxInstallProgress(LinuxInstallPhase.Verifying))
            try {
                Sha256.requireVerified(archive, config.sha256)
            } catch (e: IllegalStateException) {
                archive.delete() // never keep a bad archive for resume
                throw e
            }
            onProgress(LinuxInstallProgress(LinuxInstallPhase.Extracting))
            val tmp = File(linuxDir, "rootfs.tmp")
            deleteTree(tmp)
            tmp.mkdirs()
            val count = TarGzExtractor.extract(archive, tmp) { cancelled.get() }
            File(tmp, ".musa-rootfs-ready").writeText(
                "ubuntu-base ${LinuxRootfsPin.VERSION} arm64\n", Charsets.UTF_8
            )
            val old = File(linuxDir, "rootfs.old")
            deleteTree(old)
            if (runtime.rootfsDir.exists() && !runtime.rootfsDir.renameTo(old)) {
                deleteTree(runtime.rootfsDir)
            }
            check(tmp.renameTo(runtime.rootfsDir)) { "تعذر نقل نظام لينكس لمكانه" }
            deleteTree(old)
            archive.delete()
            runtime.clearInstalling()
            runtime.clearFailed()
            onProgress(
                LinuxInstallProgress(LinuxInstallPhase.Done, extractedEntries = count)
            )
        } catch (e: Exception) {
            runtime.markFailed(e.message ?: e.javaClass.simpleName)
            throw e
        }
    }

    private fun download(part: File, onProgress: (LinuxInstallProgress) -> Unit) {
        var existing = if (part.isFile) part.length() else 0L
        if (existing > LinuxRootfsPin.SIZE_BYTES) { part.delete(); existing = 0 }
        val conn = (URL(config.downloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val code = conn.responseCode
            val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0
            if (code != HttpURLConnection.HTTP_OK && !append) {
                throw IOException("HTTP $code أثناء تحميل لينكس")
            }
            if (!append) existing = 0
            var done = existing
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled.get()) throw IOException("تم إلغاء تحميل لينكس")
                        val read = input.read(buf)
                        if (read < 0) break
                        out.write(buf, 0, read)
                        done += read
                        onProgress(LinuxInstallProgress(LinuxInstallPhase.Downloading, done))
                    }
                }
            }
            if (done != LinuxRootfsPin.SIZE_BYTES) {
                throw IOException("تحميل لينكس ناقص: $done من ${LinuxRootfsPin.SIZE_BYTES}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun deleteTree(file: File) {
        if (!file.exists() && !Files.isSymbolicLink(file.toPath())) return
        if (Files.isSymbolicLink(file.toPath()) || file.isFile) { file.delete(); return }
        file.listFiles()?.forEach { deleteTree(it) }
        file.delete()
    }
}

/**
 * Minimal tar.gz extractor (ustar + GNU longname + pax path).
 * Refuses: escaping entry names (SafeExtract), writing through a
 * symlinked parent, hardlinks to outside the rootfs, device/fifo
 * entries. Absolute symlink TARGETS are created as-is (Ubuntu needs
 * e.g. /bin/sh -> dash style links); creating a link cannot escape,
 * and later entries through it are refused by the parent check.
 */
object TarGzExtractor {

    fun extract(archive: File, destDir: File, isCancelled: () -> Boolean = { false }): Int {
        var count = 0
        GZIPInputStream(archive.inputStream().buffered()).use { gz ->
            var longName: String? = null
            var paxPath: String? = null
            while (true) {
                if (isCancelled()) throw IOException("تم إلغاء تثبيت لينكس")
                val header = readBlock(gz) ?: break
                if (header.all { it == 0.toByte() }) break
                val name = paxPath ?: longName ?: tarName(header)
                val size = tarSize(header)
                val mode = tarOctal(header, 100, 8)
                val type = header[156].toInt().toChar()
                val linkName = tarString(header, 157, 100)
                longName = null; paxPath = null
                when (type) {
                    'L' -> longName = readData(gz, size).toString(Charsets.UTF_8).trimEnd('\u0000')
                    'x', 'g' -> {
                        val data = readData(gz, size).toString(Charsets.UTF_8)
                        if (type == 'x') paxPath = parsePaxPath(data)
                    }
                    '5' -> { // directory
                        val dir = safeDest(destDir, name)
                        if (dir != null) { ensureParents(destDir, dir); dir.mkdirs() }
                        skipData(gz, size); count++
                    }
                    '2' -> { // symlink
                        val target = safeDest(destDir, name)
                        if (target != null && linkName.isNotBlank()) {
                            ensureParents(destDir, target)
                            deleteIfExists(target)
                            Files.createSymbolicLink(target.toPath(), File(linkName).toPath())
                        }
                        skipData(gz, size); count++
                    }
                    '1' -> { // hardlink: copy an already-extracted in-rootfs file
                        val target = safeDest(destDir, name)
                        val source = SafeExtract.safeTarget(destDir, linkName)
                        if (target != null && source != null && source.isFile &&
                            !Files.isSymbolicLink(source.toPath())
                        ) {
                            ensureParents(destDir, target)
                            deleteIfExists(target)
                            source.copyTo(target)
                            applyMode(target, mode)
                        }
                        skipData(gz, size); count++
                    }
                    '0', '\u0000' -> { // regular file
                        val target = safeDest(destDir, name)
                        if (target == null) {
                            skipData(gz, size)
                        } else {
                            ensureParents(destDir, target)
                            deleteIfExists(target)
                            FileOutputStream(target).use { out -> copyData(gz, size, out) }
                            applyMode(target, mode)
                        }
                        count++
                    }
                    else -> skipData(gz, size) // devices/fifos/etc: never create
                }
            }
        }
        return count
    }

    private fun safeDest(destDir: File, name: String): File? =
        SafeExtract.safeTarget(destDir, name.removePrefix("./"))

    /** Creates parent dirs, refusing any symlinked component. */
    private fun ensureParents(destDir: File, target: File) {
        var cur = destDir
        val rel = target.parentFile?.relativeToOrNull(destDir) ?: return
        for (segment in rel.path.split(File.separator)) {
            if (segment.isEmpty() || segment == ".") continue
            cur = File(cur, segment)
            check(!Files.isSymbolicLink(cur.toPath())) {
                "رابط رمزي داخل مسار التثبيت: ${cur.name}"
            }
            if (!cur.exists()) cur.mkdir()
        }
    }

    private fun deleteIfExists(file: File) {
        if (file.exists() || Files.isSymbolicLink(file.toPath())) {
            check(!file.isDirectory || Files.isSymbolicLink(file.toPath())) {
                "تعارض مجلد/ملف أثناء التثبيت: ${file.name}"
            }
            file.delete()
        }
    }

    private fun applyMode(file: File, mode: Long) {
        if (mode and 0b001_001_001L != 0L) file.setExecutable(true, false)
        file.setReadable(true, false)
        file.setWritable(true, true)
    }

    private fun readBlock(input: InputStream): ByteArray? {
        val block = ByteArray(512)
        var read = 0
        while (read < 512) {
            val n = input.read(block, read, 512 - read)
            if (n < 0) return if (read == 0) null else block
            read += n
        }
        return block
    }

    private fun padded(size: Long): Long = ((size + 511) / 512) * 512

    private fun readData(input: InputStream, size: Long): ByteArray {
        val data = ByteArray(size.toInt())
        var read = 0
        while (read < data.size) {
            val n = input.read(data, read, data.size - read)
            if (n < 0) break
            read += n
        }
        skipFully(input, padded(size) - size)
        return data
    }

    private fun copyData(input: InputStream, size: Long, out: FileOutputStream) {
        var left = size
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("أرشيف لينكس مقطوع")
            out.write(buf, 0, n); left -= n
        }
        skipFully(input, padded(size) - size)
    }

    private fun skipData(input: InputStream, size: Long) = skipFully(input, padded(size))

    private fun skipFully(input: InputStream, bytes: Long) {
        var left = bytes
        val buf = ByteArray(8192)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) return
            left -= n
        }
    }

    private fun tarString(header: ByteArray, offset: Int, length: Int): String {
        val slice = header.copyOfRange(offset, offset + length)
        val end = slice.indexOf(0.toByte()).let { if (it < 0) slice.size else it }
        return String(slice, 0, end, Charsets.UTF_8)
    }

    private fun tarName(header: ByteArray): String {
        val name = tarString(header, 0, 100)
        val prefix = tarString(header, 345, 155)
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    private fun tarOctal(header: ByteArray, offset: Int, length: Int): Long {
        val text = tarString(header, offset, length).trim()
        return if (text.isEmpty()) 0 else text.toLongOrNull(8) ?: 0
    }

    private fun tarSize(header: ByteArray): Long {
        // GNU base-256 size when the high bit of the first byte is set.
        if (header[124].toInt() and 0x80 != 0) {
            var value = 0L
            for (i in 125 until 136) value = (value shl 8) or (header[i].toLong() and 0xFF)
            return value
        }
        return tarOctal(header, 124, 12)
    }

    private fun parsePaxPath(data: String): String? {
        // Records: "<len> path=<value>\n"
        var i = 0
        while (i < data.length) {
            val space = data.indexOf(' ', i)
            if (space < 0) return null
            val len = data.substring(i, space).toIntOrNull() ?: return null
            val record = data.substring(space + 1, minOf(data.length, i + len)).trimEnd('\n')
            if (record.startsWith("path=")) return record.removePrefix("path=")
            i += len
        }
        return null
    }
}
