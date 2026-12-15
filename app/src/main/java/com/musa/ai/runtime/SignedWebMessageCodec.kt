package com.musa.ai.runtime

import com.musa.ai.GeminiSecurity

import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class WebBridgeMessageType(val wire: String) {
    STATE_SYNC("STATE_SYNC"),
    PING("PING"),
    PONG("PONG"),
    SWITCH_TO_NATIVE_CHAT("SWITCH_TO_NATIVE_CHAT");

    companion object {
        fun fromWire(raw: String): WebBridgeMessageType? = entries.firstOrNull { it.wire == raw }
    }
}

data class SignedWebEnvelope(
    val type: WebBridgeMessageType,
    val nonce: String,
    val timestampMs: Long,
    val payload: JSONObject,
    val signatureB64: String
)

/**
 * ترميز وتوقيع رسائل WebView باستخدام HMAC-SHA256 ومفتاح جلسة عشوائي (بلا واجهة JS مكشوفة).
 * يسمح فقط بقائمة أصول HTTPS صريحة (وlocalhost في Debug فقط).
 */
class SignedWebMessageCodec(
    private val allowedHttpsOrigins: Set<String> = DEFAULT_HTTPS_ORIGINS,
    // Adaptation: buildFeatures has only compose=true (no BuildConfig.DEBUG
    // in this repo), so debug-localhost is an explicit opt-in flag.
    // Callers must pass true ONLY for debug builds / emulator hosts.
    private val allowDebugLocalhost: Boolean = false
) {
    private val sessionSecret: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val seenNonces = LinkedHashSet<String>()

    /** Whether http loopback origins are allowed (debug opt-in only). */
    fun debugLocalhostAllowed(): Boolean = allowDebugLocalhost

    fun isOriginAllowed(rawUrl: String?, extraTrustedOrigin: String? = null): Boolean {
        val canonical = canonicalOrigin(rawUrl, allowDebugLocalhost) ?: return false
        if (allowedHttpsOrigins.contains(canonical)) return true
        val extra = canonicalOrigin(extraTrustedOrigin, allowDebugLocalhost)
        return extra != null && canonical == extra
    }

    fun signOutbound(type: WebBridgeMessageType, payload: JSONObject): String {
        val nonce = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        // Adaptation: real GeminiSecurity.redact (GeminiFull.kt). If redaction
        // ever breaks the JSON shape, send an explicit marker, never raw.
        val safePayload = runCatching {
            JSONObject(GeminiSecurity.redact(payload.toString()))
        }.getOrElse { JSONObject().put("redacted", true) }
        val sig = computeHmacB64("${type.wire}|$nonce|$ts|${safePayload}")
        return JSONObject()
            .put("type", type.wire)
            .put("nonce", nonce)
            .put("ts", ts)
            .put("payload", safePayload)
            .put("sig", sig)
            .toString()
    }

    @Synchronized
    fun verifyInbound(rawJson: String, nowMs: Long = System.currentTimeMillis()): Result<SignedWebEnvelope> = runCatching {
        val obj = JSONObject(rawJson)
        val type = WebBridgeMessageType.fromWire(obj.optString("type", ""))
            ?: error("نوع رسالة غير مصرح به.")
        val nonce = obj.optString("nonce", "").trim()
        require(nonce.length in 8..64) { "nonce غير صالح." }
        require(!seenNonces.contains(nonce)) { "رسالة مكررة (Replay Blocked)." }

        val ts = obj.optLong("ts", 0L)
        require(kotlin.math.abs(nowMs - ts) <= MAX_CLOCK_SKEW_MS) { "الرسالة منتهية الصلاحية." }

        val payload = obj.optJSONObject("payload") ?: JSONObject()
        val sig = obj.optString("sig", "").trim()
        val expected = computeHmacB64("${type.wire}|$nonce|$ts|$payload")
        require(MessageDigest.isEqual(sig.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8))) {
            "توقيع HMAC غير مطابق."
        }

        seenNonces.add(nonce)
        while (seenNonces.size > 200) {
            seenNonces.remove(seenNonces.first())
        }
        SignedWebEnvelope(type, nonce, ts, payload, sig)
    }

    private fun computeHmacB64(data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(sessionSecret, "HmacSHA256"))
        val digest = mac.doFinal(data.toByteArray(Charsets.UTF_8))
        // Adaptation: java.util.Base64 (minSdk 26, as in MikaDshPersist) —
        // pure-JVM testable, no android.util.Base64 stub in unit tests.
        return Base64.getEncoder().encodeToString(digest) // padded, == android NO_WRAP
    }

    companion object {
        private const val MAX_CLOCK_SKEW_MS = 60_000L
        val DEFAULT_HTTPS_ORIGINS: Set<String> = setOf("https://localhost")

        fun canonicalOrigin(rawUrl: String?, allowDebugLocalhost: Boolean = false): String? {
            if (rawUrl.isNullOrBlank()) return null
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase() ?: return null
            val isLocalDev = allowDebugLocalhost && scheme == "http" &&
                (host == "127.0.0.1" || host == "localhost" || host == "10.0.2.2")
            if (scheme != "https" && !isLocalDev) return null
            val portPart = when {
                uri.port == -1 -> ""
                scheme == "https" && uri.port == 443 -> ""
                scheme == "http" && uri.port == 80 -> ""
                else -> ":${uri.port}"
            }
            return "$scheme://$host$portPart"
        }
    }
}