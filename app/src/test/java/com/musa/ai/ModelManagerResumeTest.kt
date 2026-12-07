package com.musa.ai

import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * C-047 — resumable download tests, FINAL (Gemini + ChatGPT).
 * A local HTTP server plays the role of Hugging Face: it serves a fixed
 * byte array and honors Range requests (unless a test flag says otherwise).
 * Robolectric supplies the Context (filesDir + SharedPreferences).
 *
 * The fake server is a minimal java.net.ServerSocket implementation: it
 * accepts connections on an ephemeral localhost port, parses the request
 * line + Range header, and writes a raw HTTP/1.1 status line, the
 * Content-Range / Content-Length headers and the body bytes — including
 * partial-content 206, full 200 and 416 responses. ServerSocket needs no
 * extra module (the JDK built-in HTTP server is NOT on the
 * unit-test compile path, so it cannot be used here).
 *
 * Coverage (12 tests): resume from an existing .part; a server that
 * ignores Range (200 to a Range request) restarts clean; stall-then-resume;
 * incomplete-after-all-attempts keeps the .part and a later call resumes;
 * wrong and malformed Content-Range are rejected without appending; HTTP
 * 416 restarts from zero — except when the .part is already complete, in
 * which case it is kept and finalized; cancellation keeps the .part and a
 * later call resumes; a 96%-complete file is NOT complete; an understated
 * catalog size still yields a full file on first download, and a later
 * truncation is not "downloaded".
 */
@RunWith(RobolectricTestRunner::class)
class ModelManagerResumeTest {

    private lateinit var context: Context
    private lateinit var serverSocket: ServerSocket
    private lateinit var serverThread: Thread
    private lateinit var model: ModelInfo

    /** Stops the accept loop; set false in tearDown. */
    @Volatile private var serverRunning = false
    /** Sockets currently being served, so tearDown can close them all. */
    private val openSockets: MutableSet<Socket> =
        Collections.synchronizedSet(mutableSetOf())

    private val payload = ByteArray(64 * 1024) { (it % 251).toByte() }

    /** Fail the response after this many bytes (-1 = never). Volatile per test. */
    @Volatile private var failAfterBytes: Int = -1
    /** When true, fail EVERY request (not just the first). */
    @Volatile private var failEveryRequest: Boolean = false
    /** When true, answer 200 with the full body even if Range was requested. */
    @Volatile private var ignoreRange: Boolean = false
    /** When true, answer 206 but with a Content-Range starting at 0 (wrong start). */
    @Volatile private var wrongRangeStart: Boolean = false
    /** When true, answer 206 with a garbage Content-Range header. */
    @Volatile private var malformedContentRange: Boolean = false
    /** When true, answer 416 to every request. */
    @Volatile private var force416: Boolean = false
    /** When true, answer 416 to the first request only. */
    @Volatile private var fail416FirstRequest: Boolean = false
    private val requestCount = AtomicInteger(0)

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        failAfterBytes = -1
        failEveryRequest = false
        ignoreRange = false
        wrongRangeStart = false
        malformedContentRange = false
        force416 = false
        fail416FirstRequest = false
        requestCount.set(0)
        serverRunning = true
        serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        serverThread = Thread(::acceptLoop, "fake-http-server").apply {
            isDaemon = true
            start()
        }
        val port = serverSocket.localPort
        model = ModelInfo(
            id = "test-resume",
            displayName = "Test",
            fileName = "test-resume.litertlm",
            url = "http://127.0.0.1:$port/model",
            sizeBytes = payload.size.toLong(),
            sizeLabel = "64KB",
            speedNote = "",
            description = "",
            requiresToken = false,
            thinkingCapable = false
        )
    }

    @After
    fun tearDown() {
        // Stop accepting, close the listening socket (unblocks accept()),
        // close any connection still being served, then wait briefly for
        // the accept thread to exit. All server threads are daemons, so
        // even a stuck one cannot hang the test suite.
        serverRunning = false
        try { serverSocket.close() } catch (_: IOException) { }
        synchronized(openSockets) {
            openSockets.toList().forEach { socket ->
                try { socket.close() } catch (_: IOException) { }
            }
        }
        serverThread.join(2_000)
        ModelManager.deleteModel(context, model)
    }

    /** Accept loop: one daemon thread per connection, so a slow client
     *  can never block the next request. */
    private fun acceptLoop() {
        while (serverRunning) {
            try {
                val socket = serverSocket.accept()
                Thread({ handleConnection(socket) }, "fake-http-conn").apply {
                    isDaemon = true
                    start()
                }
            } catch (_: IOException) {
                // Listening socket closed during shutdown: exit the loop.
                break
            }
        }
    }

    /** Serve one HTTP request on [socket]: read the request line + headers,
     *  decide the response exactly as the previous handler did, and
     *  write a raw HTTP/1.1 response (status line, headers, body). */
    private fun handleConnection(socket: Socket) {
        openSockets.add(socket)
        try {
            socket.soTimeout = 10_000
            val reader = BufferedReader(
                InputStreamReader(socket.getInputStream(), Charsets.US_ASCII)
            )
            // Request line, e.g. "GET /model HTTP/1.1" — the path is
            // always /model; then headers until the blank line.
            var range: String? = null
            reader.readLine()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    range = line.substringAfter(":").trim()
                }
            }
            requestCount.incrementAndGet()
            val out: OutputStream = socket.getOutputStream()
            // 416 paths first: unsatisfied range.
            if (force416 || (fail416FirstRequest && requestCount.get() == 1)) {
                writeHeaders(
                    out,
                    "HTTP/1.1 416 Range Not Satisfiable",
                    listOf("Content-Range" to "bytes */${payload.size}", "Content-Length" to "0")
                )
                return
            }
            var start = 0
            var status = 200
            if (!ignoreRange && range != null && range.startsWith("bytes=")) {
                val parsed = range.removePrefix("bytes=").substringBefore("-").toLongOrNull()
                if (parsed != null && parsed < payload.size) {
                    start = parsed.toInt()
                    status = 206
                } else if (parsed != null) {
                    writeHeaders(
                        out,
                        "HTTP/1.1 416 Range Not Satisfiable",
                        listOf("Content-Range" to "bytes */${payload.size}", "Content-Length" to "0")
                    )
                    return
                }
            }
            val headers = mutableListOf<Pair<String, String>>()
            if (status == 206) {
                val contentRange = when {
                    wrongRangeStart -> "bytes 0-${payload.size - 1}/${payload.size}"
                    malformedContentRange -> "not-a-range"
                    else -> "bytes $start-${payload.size - 1}/${payload.size}"
                }
                headers += "Content-Range" to contentRange
            }
            val remaining = payload.size - start
            // Fail only the FIRST request by default (simulates one stall);
            // failEveryRequest fails all of them (simulates a dead network).
            val failAt = when {
                failAfterBytes < 0 -> -1
                failEveryRequest -> failAfterBytes
                requestCount.get() == 1 -> failAfterBytes
                else -> -1
            }
            val toSend = if (failAt >= 0) minOf(remaining, failAt) else remaining
            // Declare the FULL remaining length but send fewer bytes when
            // simulating a drop: the client must see EOF before the declared
            // length (a real truncation), not a short-but-complete response.
            headers += "Content-Length" to remaining.toString()
            val statusLine = if (status == 206) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
            writeHeaders(out, statusLine, headers)
            if (toSend > 0) out.write(payload, start, toSend)
            out.flush()
            // Closing the socket after fewer bytes than declared simulates a
            // stall/drop: the client sees EOF before the declared length.
        } catch (e: Exception) {
            // The client disconnecting mid-write (the drop simulation) is
            // expected: swallow it so the test server never fails a test.
        } finally {
            openSockets.remove(socket)
            try { socket.close() } catch (_: IOException) { }
        }
    }

    /** Writes "HTTP/1.1 <status>\r\n" + the given headers +
     *  "Connection: close\r\n\r\n". The body (if any) is written by the
     *  caller right after this returns. */
    private fun writeHeaders(
        out: OutputStream,
        statusLine: String,
        headers: List<Pair<String, String>>
    ) {
        val head = StringBuilder(statusLine).append("\r\n")
        for ((name, value) in headers) {
            head.append(name).append(": ").append(value).append("\r\n")
        }
        head.append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun partFile(): File = ModelManager.partFile(context, model)
    private fun modelFile(): File = ModelManager.modelFile(context, model)

    @Test
    fun resumeCompletesFromExistingPart() = runBlocking {
        // First half already on disk (e.g. from a stalled attempt).
        partFile().writeBytes(payload.copyOfRange(0, payload.size / 2))
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isSuccess)
        assertEquals(payload.size.toLong(), result.getOrThrow().length())
        assertTrue(result.getOrThrow().readBytes().contentEquals(payload))
        assertFalse(partFile().exists())
        assertEquals(1, requestCount.get())
    }

    @Test
    fun serverIgnoringRangeRestartsClean() = runBlocking {
        // The server returns 200 (full body from byte 0) even though the
        // client asked for a Range: the client must discard the stale
        // .part and restart instead of appending the full body after it.
        // (The server flag makes this a REAL ignore-Range test: without
        // it the handler would honor Range and return 206.)
        ignoreRange = true
        partFile().writeBytes(ByteArray(1024) { 0x7F })
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().readBytes().contentEquals(payload))
        // One request: the client sees the 200, discards the stale .part
        // and downloads the full body in the same attempt — no retry.
        assertEquals(1, requestCount.get())
    }

    @Test
    fun stallThenResumeCompletes() = runBlocking {
        // First request drops after 8 KB; the retry resumes and finishes.
        failAfterBytes = 8 * 1024
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().readBytes().contentEquals(payload))
        assertTrue("expected a retry, got ${requestCount.get()} requests", requestCount.get() >= 2)
    }

    @Test
    fun incompleteAfterAllAttemptsKeepsPartAndLaterCallResumes() = runBlocking {
        failAfterBytes = 8 * 1024
        failEveryRequest = true
        val first = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(first.isFailure)
        assertTrue("part must survive for resume", partFile().exists())
        // 4 attempts x 8 KB each (every response drops after 8 KB).
        assertEquals(4L * 8 * 1024, partFile().length())
        assertEquals(4, requestCount.get())
        // Network recovers: the next call resumes from the kept .part.
        failAfterBytes = -1
        failEveryRequest = false
        val second = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(second.isSuccess)
        assertTrue(second.getOrThrow().readBytes().contentEquals(payload))
    }

    @Test
    fun wrongContentRangeRejectsAppend() = runBlocking {
        // The server answers 206 but its Content-Range starts at 0 while
        // the client asked to resume from the half-way point: the client
        // must refuse to append (a wrong start would silently corrupt
        // the file) and must leave the kept .part byte-identical.
        partFile().writeBytes(payload.copyOfRange(0, payload.size / 2))
        wrongRangeStart = true
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.cause is RangeMismatchException)
        assertEquals(payload.size / 2L, partFile().length())
        assertTrue(partFile().readBytes().contentEquals(payload.copyOfRange(0, payload.size / 2)))
        assertEquals(4, requestCount.get())
    }

    @Test
    fun malformedContentRangeRejectsAppend() = runBlocking {
        // Same as above, but the Content-Range header is garbage: it
        // cannot be verified, so the client must refuse to append.
        partFile().writeBytes(payload.copyOfRange(0, payload.size / 2))
        malformedContentRange = true
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.cause is RangeMismatchException)
        assertEquals(payload.size / 2L, partFile().length())
        assertTrue(partFile().readBytes().contentEquals(payload.copyOfRange(0, payload.size / 2)))
        assertEquals(4, requestCount.get())
    }

    @Test
    fun http416RestartsFromZero() = runBlocking {
        // First request: 416 (the kept .part is stale). The client drops
        // it and downloads from zero on the next pass.
        partFile().writeBytes(ByteArray(1024) { 0x7F })
        fail416FirstRequest = true
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().readBytes().contentEquals(payload))
        assertEquals(2, requestCount.get())
    }

    @Test
    fun http416AlreadyCompleteKeepsFile() = runBlocking {
        // The .part already IS the complete file, so the server answers
        // 416 (nothing left to fetch). The client must keep the .part and
        // finalize it — not delete it and restart from zero.
        partFile().writeBytes(payload)
        force416 = true
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().readBytes().contentEquals(payload))
        assertFalse(partFile().exists())
        assertTrue(ModelManager.isDownloaded(context, model))
        assertEquals(1, requestCount.get())
    }

    @Test
    fun cancellationKeepsPartAndResumes() = runBlocking {
        // Cancel while the retry backoff waits (a prompt cancellation
        // point — a coroutine blocked in a socket read only unblocks on
        // data or the read timeout, so the backoff delay is the
        // deterministic point to cancel at). The .part must survive and
        // the next call must resume from it.
        failAfterBytes = 8 * 1024
        failEveryRequest = true
        val job = launch {
            ModelManager.download(context, model, null) { _, _ -> }
        }
        val deadline = System.currentTimeMillis() + 10_000
        while (requestCount.get() < 1 && System.currentTimeMillis() < deadline) delay(50)
        assertTrue("first attempt never ran", requestCount.get() >= 1)
        delay(300) // inside the 2 s backoff before attempt 2
        job.cancel()
        job.join()
        assertTrue("download job must report cancelled", job.isCancelled)
        assertTrue("cancelled download must keep the .part", partFile().exists())
        assertEquals(8L * 1024, partFile().length())
        // Network recovers: the next call resumes from the kept .part.
        failAfterBytes = -1
        failEveryRequest = false
        val second = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(second.isSuccess)
        assertTrue(second.getOrThrow().readBytes().contentEquals(payload))
    }

    @Test
    fun incompleteAt96PercentIsNotComplete() = runBlocking {
        // 96% of the payload is already on disk, but the server can no
        // longer send the rest: the file must NOT be renamed as complete.
        // (This is the test the old 95% rule would have failed.)
        val kept = payload.size * 96 / 100
        partFile().writeBytes(payload.copyOfRange(0, kept))
        failAfterBytes = 0
        failEveryRequest = true
        val result = ModelManager.download(context, model, null) { _, _ -> }
        assertTrue(result.isFailure)
        assertFalse("a 96% file must never be renamed as complete", modelFile().exists())
        assertEquals(kept.toLong(), partFile().length())
        assertEquals(4, requestCount.get())
    }

    @Test
    fun initialDownloadRequiresFullSize() = runBlocking {
        // Catalog understates the size (like the real Qwen3-0.6B: catalog
        // 328 MiB vs real 347,251,840 B). The download must still fetch
        // the FULL server-declared size, not stop at the catalog size.
        val understated = model.copy(sizeBytes = payload.size.toLong() * 90 / 100)
        val result = ModelManager.download(context, understated, null) { _, _ -> }
        assertTrue(result.isSuccess)
        val file = result.getOrThrow()
        assertEquals(payload.size.toLong(), file.length())
        assertTrue(file.readBytes().contentEquals(payload))
        assertTrue(ModelManager.isDownloaded(context, understated))
    }

    @Test
    fun laterTruncationIsNotDownloaded() = runBlocking {
        // After a successful full download, truncating the file below the
        // verified size must NOT count as downloaded — even though the
        // truncated file still passes a check against the understated
        // catalog size alone.
        val understated = model.copy(sizeBytes = payload.size.toLong() * 90 / 100)
        val result = ModelManager.download(context, understated, null) { _, _ -> }
        assertTrue(result.isSuccess)
        val file = result.getOrThrow()
        assertTrue(ModelManager.isDownloaded(context, understated))
        file.writeBytes(payload.copyOfRange(0, payload.size * 92 / 100))
        assertFalse(ModelManager.isDownloaded(context, understated))
    }
}
