package com.musa.ai

import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.runtime.WebBridgeMessageType
import com.musa.ai.shizuku.MusaShizukuDiagService
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gemini gap-closure f24 (idx37), adapted to real/staged class names:
 * - SignedWebMessageCodec / WebBridgeMessageType: part B (Gemini f5),
 *   package com.musa.ai.runtime, signatures as in the verbatim block.
 * - MusaShizukuDiagService: part B (Gemini f12), com.musa.ai.shizuku,
 *   companion isAllowed(diagId) + runReadOnlyDiagnostic(diagId).
 * - RemoteTokenVault: part C (this batch), com.musa.ai, fake in-memory
 *   store injected — no AndroidKeyStore needed. Gemini's SecurityGuard
 *   (nonexistent) is replaced by RemoteTokenVault.redact.
 * - Offline queue (part A, PersistentOfflineQueueManager + Room DAO) is
 *   NOT covered here: it needs a Room in-memory DB fixture owned by part A.
 * Robolectric runner: codec uses android.util.Base64 (stub on plain JVM).
 * If part A/B renames any class above, update imports here before upload.
 */
@RunWith(RobolectricTestRunner::class)
class MusaGapClosureTests {

    @Test
    fun gap2_signedWebCodecEnforcesHttpsAllowlistAndBlocksReplay() {
        val codec = SignedWebMessageCodec()
        assertTrue(codec.isOriginAllowed("https://localhost/panel"))
        assertTrue(codec.isOriginAllowed("https://my.tailnet.ts.net:8443/app", "https://my.tailnet.ts.net:8443"))
        assertFalse(codec.isOriginAllowed("http://evil.example.com"))
        assertFalse(codec.isOriginAllowed("file:///data/local/tmp/x.html"))
        assertFalse(codec.isOriginAllowed("javascript:alert(1)"))

        val signed = codec.signOutbound(WebBridgeMessageType.STATE_SYNC, JSONObject().put("seq", 7))
        assertTrue(codec.verifyInbound(signed).isSuccess)
        assertTrue("يجب رفض إعادة إرسال نفس الرسالة (Replay)", codec.verifyInbound(signed).isFailure)

        val tampered = signed.replace("\"seq\":7", "\"seq\":999")
        assertTrue("يجب رفض أي تعديل في التوقيع", codec.verifyInbound(tampered).isFailure)
    }

    @Test
    fun gap3_shizukuServiceBlocksArbitraryShellAndAllowsFourOnly() {
        listOf("meminfo", "gfxinfo", "accessibility_state", "display_metrics").forEach {
            assertTrue(MusaShizukuDiagService.isAllowed(it))
        }
        assertFalse(MusaShizukuDiagService.isAllowed("sh -c id"))
        val out = MusaShizukuDiagService().runReadOnlyDiagnostic("rm -rf /sdcard")
        assertTrue(out.startsWith("DENIED_NOT_ALLOWLISTED"))
    }

    @Test
    fun gap6_tokenBearerHeaderOnlyNeverInUrlAndRedactedFromLogs() {
        val store = mutableMapOf<String, String>()
        val vault = RemoteTokenVault(
            readSecret = { store[it] ?: "" },
            writeSecret = { k, v -> if (v.isBlank()) store.remove(k) else store[k] = v }
        )
        assertFalse(vault.hasToken("pc"))
        vault.saveToken("pc", "  test-token-123456  ")
        assertTrue(vault.hasToken("pc"))

        // Header-only injection on a clean URL (no network: never connect()).
        // Fake connection: Robolectric/JDK HttpURLConnection does not reliably
        // return the Authorization request property after setting it (CI369).
        val conn = FakeConnection(URL("https://example.com/v2/control"))
        vault.attachBearerHeaderOnly("pc", conn)
        assertEquals("Bearer test-token-123456", conn.headers["Authorization"])

        // Token in URL query is refused outright.
        val bad = URL("https://example.com/v2?token=test-token-123456")
            .openConnection() as HttpURLConnection
        try {
            vault.attachBearerHeaderOnly("pc", bad)
            fail("token= in URL must be rejected")
        } catch (expected: IllegalArgumentException) {
            // expected
        } finally {
            bad.disconnect()
        }

        // Redaction: exact value, Bearer shape, and token= shape.
        val redacted = vault.redactIfPresent(
            "pc", "Authorization: Bearer test-token-123456 url?token=test-token-123456"
        )
        assertFalse(redacted.contains("test-token-123456"))
        assertTrue(redacted.contains("[REDACTED"))

        vault.deleteToken("pc")
        assertFalse(vault.hasToken("pc"))
    }
}

/** In-memory HttpURLConnection recording request headers; never connects. */
private class FakeConnection(url: URL) : HttpURLConnection(url) {
    val headers = mutableMapOf<String, String>()
    override fun setRequestProperty(key: String, value: String) {
        headers[key] = value
    }
    override fun getRequestProperty(key: String): String? = headers[key]
    override fun disconnect() {}
    override fun usingProxy(): Boolean = false
    override fun connect() {}
}
