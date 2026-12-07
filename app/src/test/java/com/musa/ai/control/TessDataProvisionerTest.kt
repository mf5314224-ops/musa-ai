package com.musa.ai.control

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * C-034 — TessDataProvisioner unit tests (JUnit, no Android).
 *
 * Tests the pure core (asset-opener lambda + plain File dir), so it
 * runs on the JVM: missing traineddata → status lists ara+eng
 * missing; ensureInstalled copies from fake assets; a second call is
 * a no-op (alreadyPresent); a zero-length/partial file is recopied;
 * a missing asset is reported per-language, never a crash. The
 * Context overload (assets + filesDir) is a thin wrapper over this
 * core and is exercised on device, not here.
 *
 * C-039 additions (Gemini Round 4 verdict): a dest whose length
 * mismatches the asset length is recopied, a dest whose length
 * matches is kept without opening the asset; a stale .tmp is
 * removed; concurrent calls all succeed with a correct final file.
 */
class TessDataProvisionerTest {

    private lateinit var tmpDir: File

    @Before
    fun setUp() {
        tmpDir = Files.createTempDirectory("tessdata-test").toFile()
    }

    @After
    fun tearDown() {
        tmpDir.deleteRecursively()
    }

    /** Fake assets: path → bytes (only the languages in the map exist). */
    private fun fakeAssets(vararg entries: Pair<String, ByteArray>): (String) -> ByteArrayInputStream? {
        val map = entries.toMap()
        return { path -> map[path]?.let { ByteArrayInputStream(it) } }
    }

    @Test
    fun missingDirStatusListsBothLanguagesMissing() {
        val status = TessDataProvisioner.status(tmpDir)
        assertEquals(emptyList<String>(), status.present)
        assertEquals(listOf("ara", "eng"), status.missing)
        assertTrue(!status.ready)
    }

    @Test
    fun ensureInstalledCopiesBothThenSecondCallIsNoop() {
        val opener = fakeAssets(
            "tessdata/ara.traineddata" to ByteArray(1430) { 0x41 },
            "tessdata/eng.traineddata" to ByteArray(4110) { 0x45 }
        )
        val first = TessDataProvisioner.ensureInstalled(opener, tmpDir)
        assertTrue(first.success)
        assertEquals(listOf("ara", "eng"), first.copied)
        assertEquals(5540L, first.bytesCopied)
        assertTrue(TessDataProvisioner.status(tmpDir).ready)

        val second = TessDataProvisioner.ensureInstalled(opener, tmpDir)
        assertTrue(second.success)
        assertEquals(emptyList<String>(), second.copied)
        assertEquals(listOf("ara", "eng"), second.alreadyPresent)
        assertEquals(0L, second.bytesCopied)
    }

    @Test
    fun zeroLengthFileIsRecopied() {
        val tessdataDir = File(tmpDir, "tessdata").apply { mkdirs() }
        File(tessdataDir, "ara.traineddata").writeBytes(ByteArray(0))
        val opener = fakeAssets(
            "tessdata/ara.traineddata" to ByteArray(1430) { 0x41 },
            "tessdata/eng.traineddata" to ByteArray(4110) { 0x45 }
        )
        val result = TessDataProvisioner.ensureInstalled(opener, tmpDir)
        assertTrue(result.success)
        assertTrue("ara" in result.copied)
        assertEquals(1430L, File(tessdataDir, "ara.traineddata").length())
    }

    @Test
    fun missingAssetReportedPerLanguageNotCrash() {
        // Only eng exists as a fake asset; ara is missing.
        val opener = fakeAssets(
            "tessdata/eng.traineddata" to ByteArray(4110) { 0x45 }
        )
        val result = TessDataProvisioner.ensureInstalled(opener, tmpDir)
        assertTrue(!result.success)
        assertEquals(listOf("eng"), result.copied)
        assertTrue("ara" in result.failed)
        assertTrue(result.failed.getValue("ara").contains("asset missing"))
        assertTrue(!TessDataProvisioner.status(tmpDir).ready)
    }

    @Test
    fun sizeMismatchIsRecopiedWhenAssetLengthKnown() {
        // C-039 item 3: a dest file whose length differs from the
        // asset's length must be recopied, not trusted.
        val tessdataDir = File(tmpDir, "tessdata").apply { mkdirs() }
        File(tessdataDir, "ara.traineddata").writeBytes(ByteArray(10) { 0x41 })
        val opener = fakeAssets(
            "tessdata/ara.traineddata" to ByteArray(1430) { 0x41 }
        )
        val assetLength: (String) -> Long = { 1430L }
        val result = TessDataProvisioner.ensureInstalled(
            opener, tmpDir, listOf("ara"), assetLength
        )
        assertTrue(result.success)
        assertTrue("ara" in result.copied)
        assertEquals(1430L, File(tessdataDir, "ara.traineddata").length())
    }

    @Test
    fun sizeMatchIsKeptWithoutOpeningAsset() {
        // C-039 item 3: a dest file whose length matches the asset's
        // length is kept — the asset is never opened for it.
        val tessdataDir = File(tmpDir, "tessdata").apply { mkdirs() }
        File(tessdataDir, "ara.traineddata").writeBytes(ByteArray(1430) { 0x41 })
        val opener: (String) -> ByteArrayInputStream? = { null }
        val assetLength: (String) -> Long = { 1430L }
        val result = TessDataProvisioner.ensureInstalled(
            opener, tmpDir, listOf("ara"), assetLength
        )
        assertTrue(result.success)
        assertEquals(listOf("ara"), result.alreadyPresent)
        assertEquals(0L, result.bytesCopied)
    }

    @Test
    fun staleTmpIsRemoved() {
        // C-039: a .tmp left by a crashed earlier copy must not
        // survive a later provisioning run.
        val tessdataDir = File(tmpDir, "tessdata").apply { mkdirs() }
        File(tessdataDir, "ara.traineddata.tmp").writeBytes(ByteArray(500) { 0x54 })
        val opener = fakeAssets(
            "tessdata/ara.traineddata" to ByteArray(1430) { 0x41 },
            "tessdata/eng.traineddata" to ByteArray(4110) { 0x45 }
        )
        val result = TessDataProvisioner.ensureInstalled(opener, tmpDir)
        assertTrue(result.success)
        assertTrue(!File(tessdataDir, "ara.traineddata.tmp").exists())
        assertTrue(!File(tessdataDir, "eng.traineddata.tmp").exists())
    }

    @Test
    fun concurrentCallsAllSucceed() {
        // C-039 item 2: concurrent first-use calls must not corrupt
        // each other (serialised by the core lock).
        val opener = fakeAssets(
            "tessdata/ara.traineddata" to ByteArray(1430) { 0x41 },
            "tessdata/eng.traineddata" to ByteArray(4110) { 0x45 }
        )
        val threadCount = 8
        val startGate = java.util.concurrent.CountDownLatch(1)
        val doneGate = java.util.concurrent.CountDownLatch(threadCount)
        val results = java.util.Collections.synchronizedList(
            mutableListOf<TessDataInstallResult>()
        )
        repeat(threadCount) {
            Thread {
                try {
                    startGate.await()
                    results += TessDataProvisioner.ensureInstalled(opener, tmpDir)
                } finally {
                    doneGate.countDown()
                }
            }.start()
        }
        startGate.countDown()
        assertTrue(doneGate.await(30, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(threadCount, results.size)
        assertTrue(results.all { it.success })
        assertEquals(1430L, File(tmpDir, "tessdata/ara.traineddata").length())
        assertEquals(4110L, File(tmpDir, "tessdata/eng.traineddata").length())
        assertTrue(!File(tmpDir, "tessdata/ara.traineddata.tmp").exists())
        assertTrue(!File(tmpDir, "tessdata/eng.traineddata.tmp").exists())
    }

    @Test
    fun partialCopyIsNotLeftBehind() {
        // An asset that throws mid-read must not leave a partial file
        // the engine could mistake for complete data.
        val opener: (String) -> ByteArrayInputStream? = { path ->
            when (path) {
                "tessdata/ara.traineddata" -> object : ByteArrayInputStream(ByteArray(100)) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        throw java.io.IOException("simulated read failure")
                    }
                }
                "tessdata/eng.traineddata" -> ByteArrayInputStream(ByteArray(4110) { 0x45 })
                else -> null
            }
        }
        val result = TessDataProvisioner.ensureInstalled(opener, tmpDir)
        assertTrue("ara" in result.failed)
        assertTrue(!File(tmpDir, "tessdata/ara.traineddata").exists())
        assertTrue(!File(tmpDir, "tessdata/ara.traineddata.tmp").exists())
    }
}
