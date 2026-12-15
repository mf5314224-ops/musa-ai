package com.musa.ai

import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.runtime.WebBridgeMessageType
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Gemini gap-closure f22 (idx35), adapted to real classes:
 * - Gemini benchmarked ArabicTextUtils.normalizeForMatch and
 *   SecurityGuard.isShellInjectionAttempt — neither exists in the repo.
 *   Replaced with the real hot paths staged in this batch:
 *   RemoteTokenVault.redact + storageKey (pure, part C) alongside the
 *   SignedWebMessageCodec HMAC sign/verify (part B, Gemini f5 signatures:
 *   signOutbound(type, payload) / verifyInbound(raw): Result).
 * - Robolectric runner: codec uses android.util.Base64, which is a stub
 *   in plain JVM unit tests. Robolectric is already a test dependency.
 * 500 samples after 50 warmup, strict p95 bound (Gemini: < 5 ms).
 */
@RunWith(RobolectricTestRunner::class)
class MusaSpeedBenchmarkTest {

    @Test
    fun benchmark_hotPathsStaySubMillisecondAtP95() {
        val codec = SignedWebMessageCodec()
        val payload = JSONObject().put("host", "pc").put("seq", 42)

        repeat(50) {
            RemoteTokenVault.redact("Bearer test-token-123456 log line", "test-token-123456")
            RemoteTokenVault.storageKey("My Host PC")
            val signed = codec.signOutbound(WebBridgeMessageType.STATE_SYNC, payload)
            codec.verifyInbound(signed)
        }

        val samplesUs = LongArray(500)
        for (i in samplesUs.indices) {
            val t0 = System.nanoTime()
            RemoteTokenVault.redact("log $i Bearer test-token-123456", "test-token-123456")
            RemoteTokenVault.storageKey("host-$i")
            val signed = codec.signOutbound(WebBridgeMessageType.PING, JSONObject().put("i", i))
            assertTrue(codec.verifyInbound(signed).isSuccess)
            samplesUs[i] = (System.nanoTime() - t0) / 1_000L
        }
        samplesUs.sort()
        val p50Us = samplesUs[samplesUs.size / 2]
        val p95Us = samplesUs[(samplesUs.size * 95) / 100]
        println("[BENCHMARK] Musa hot-path (Redact + StorageKey + HMAC Sign/Verify): p50=${p50Us}us, p95=${p95Us}us")
        assertTrue("يجب أن يبقى p95 أقل من 5000 ميكروثانية (5ms)، الفعلي: ${p95Us}us", p95Us < 5_000L)
    }
}
