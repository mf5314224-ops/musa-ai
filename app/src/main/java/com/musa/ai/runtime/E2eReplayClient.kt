package com.musa.ai.runtime

// Gemini Batch2 block 64, adapted to the real repo (no SecurityGuard and no
// data.local.MessageEntity exist in any staged base — grep of all ci-upload):
// - SecurityGuard.redactSecrets -> GeminiSecurity.redact (com.musa.ai,
//   GeminiFull.kt; same substitution as Batch1). NOTE: that redactor only
//   masks api_key/token/password= values and sk- keys.
// - SecurityGuard.isAllowedEndpointUrl -> isAllowedEndpointUrl() below,
//   self-contained, same rule as McpRpc.urlAllowed (GeminiNext.kt): HTTPS
//   only, http only for loopback. Consequence: an http:// LAN host baseUrl
//   (as block 68's caller builds for non-443 hosts) is REJECTED here.
// - MessageEntity -> ReplayMessage (self-contained data class below);
//   callers map their real message type to it. serializeConversation /
//   publishEncryptedReplay signatures otherwise unchanged.
// - Block 63 enforce snippet kept on BOTH publish and fetch (pinned
//   connection); key stays only in the #key= fragment, never in the
//   upload body, path, query, or headers (guarded below).

import com.musa.ai.GeminiSecurity
import com.musa.ai.core.security.TlsSpkiPinVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection

data class PublishedReplayLink(
    val replayId: String,
    val shareableUrl: String,
    val expiresAtMs: Long,
    val ciphertextBytes: Int
)

/** Self-contained replacement for Gemini's nonexistent MessageEntity. */
data class ReplayMessage(
    val role: String,
    val content: String,
    val createdAt: Long = 0L
)

data class DecodedReplaySession(
    val title: String,
    val exportedAtMs: Long,
    val messages: List<Pair<String, String>> // (role, content)
)

/**
 * عميل وتشفير E2E Replay (متوافق 100% مع JVM وAndroid API 26+ وWeb Crypto SubtleCrypto):
 * - يشفّر المحادثة محليًا بـ AES-256-GCM (IV 12 bytes + Ciphertext+Tag) بترميز Base64URL.
 * - يرفع الحمولة المشفّرة فقط إلى /v2/replay دون إرسال المفتاح أو أي نص صريح.
 * - يبني الرابط <base>/replay/<id>#key=<keyB64Url> بحيث يبقى المفتاح في fragment محليًا.
 */
object E2eReplayCrypto {

    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    fun encryptConversationJson(plainJson: String): Pair<String, String> {
        val rawKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val encrypted = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))

        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)

        val encoder = Base64.getUrlEncoder().withoutPadding()
        return encoder.encodeToString(combined) to encoder.encodeToString(rawKey)
    }

    fun decryptConversationJson(cipherB64Url: String, keyB64Url: String): Result<String> = runCatching {
        val decoder = Base64.getUrlDecoder()
        val combined = decoder.decode(cipherB64Url.trim())
        val rawKey = decoder.decode(keyB64Url.trim())
        require(combined.size > IV_LEN && rawKey.size == 32) { "حمولة أو مفتاح إعادة العرض غير صالح." }

        val iv = combined.copyOfRange(0, IV_LEN)
        val ciphertext = combined.copyOfRange(IV_LEN, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(rawKey, "AES"), GCMParameterSpec(TAG_BITS, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    fun serializeConversation(title: String, messages: List<ReplayMessage>): String {
        val arr = JSONArray()
        messages.forEach { m ->
            arr.put(
                JSONObject()
                    .put("role", m.role)
                    .put("content", GeminiSecurity.redact(m.content))
                    .put("createdAt", m.createdAt)
            )
        }
        return JSONObject()
            .put("schema", "musa.replay.v1")
            .put("title", title.take(80))
            .put("exportedAt", System.currentTimeMillis())
            .put("messages", arr)
            .toString()
    }

    fun parseDecodedSession(plainJson: String): Result<DecodedReplaySession> = runCatching {
        val obj = JSONObject(plainJson)
        val title = obj.optString("title", "محادثة موسى AI")
        val exportedAt = obj.optLong("exportedAt", 0L)
        val arr = obj.optJSONArray("messages") ?: JSONArray()
        val list = buildList {
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                add(m.optString("role", "user") to m.optString("content", ""))
            }
        }
        DecodedReplaySession(title, exportedAt, list)
    }

    /** HTTPS only; http only for loopback (mirrors McpRpc.urlAllowed). */
    fun isAllowedEndpointUrl(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        if (u.userInfo != null) return false
        return u.protocol == "https" ||
            (u.protocol == "http" && u.host in setOf("127.0.0.1", "localhost", "::1"))
    }

    fun extractFragmentKey(url: String): String? =
        Regex("#(?:.*&)?key=([A-Za-z0-9_\\-]+)").find(url)?.groupValues?.get(1)

    fun stripFragment(url: String): String = url.substringBefore("#")
}

class E2eReplayClient {

    /**
     * رفع الحمولة المشفّرة فقط إلى خادم المضيف وإرجاع رابط إعادة العرض المحتوي على #key= محليًا.
     */
    suspend fun publishEncryptedReplay(
        baseUrl: String,
        bearerToken: String?,
        pinnedFingerprint: String?,
        title: String,
        messages: List<ReplayMessage>,
        ttlSeconds: Int = 3600
    ): Result<PublishedReplayLink> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val endpoint = "$cleanBase/v2/replay"
        if (!E2eReplayCrypto.isAllowedEndpointUrl(endpoint)) {
            return@withContext Result.failure(SecurityException("رابط خادم إعادة العرض مرفوض أمنيًا (يجب HTTPS أو localhost في Debug)."))
        }

        val plainJson = E2eReplayCrypto.serializeConversation(title, messages)
        val (cipherB64Url, keyB64Url) = E2eReplayCrypto.encryptConversationJson(plainJson)

        // التحقق الصارم أن الحمولة المرسلة للخادم لا تحتوي المفتاح ولا النص الصريح
        val uploadBody = JSONObject()
            .put("schema", "musa.replay.v1")
            .put("payload_b64", cipherB64Url)
            .put("ttl_seconds", ttlSeconds.coerceIn(60, 86_400))
            .toString()
        check(!uploadBody.contains(keyB64Url)) { "مفتاح إعادة العرض يجب ألا يغادر الجهاز أبدًا." }

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 10_000
                doInput = true
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (!bearerToken.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $bearerToken")
            }
            if (conn is HttpsURLConnection) {
                TlsSpkiPinVerifier.enforceOnConnection(conn, pinnedFingerprint)
            }
            conn.outputStream.use { out ->
                out.write(uploadBody.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val code = conn.responseCode
            val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("فشل نشر إعادة العرض (HTTP $code): ${GeminiSecurity.redact(raw).take(120)}"))
            }
            val resp = JSONObject(raw)
            val replayId = resp.getString("replay_id")
            val expiresAt = resp.optLong("expires_at_ms", 0L)
            Result.success(
                PublishedReplayLink(
                    replayId = replayId,
                    shareableUrl = "$cleanBase/replay/$replayId#key=$keyB64Url",
                    expiresAtMs = expiresAt,
                    ciphertextBytes = cipherB64Url.length
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * فتح رابط إعادة عرض (سواء رابط خادم https://.../replay/<id>#key=... أو رابط محلي musa://replay?payload=...#key=...)
     * وفك تشفيره محليًا بالكامل.
     */
    suspend fun fetchAndDecryptReplay(
        shareableUrl: String,
        pinnedFingerprint: String? = null
    ): Result<DecodedReplaySession> = withContext(Dispatchers.IO) {
        val key = E2eReplayCrypto.extractFragmentKey(shareableUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("الرابط لا يحتوي على مفتاح فك التشفير المحلي (#key=)."))

        if (shareableUrl.startsWith("musa://replay")) {
            val payload = Regex("payload=([^#&]+)").find(shareableUrl)?.groupValues?.get(1)
                ?: return@withContext Result.failure(IllegalArgumentException("حمولة الرابط المحلي مفقودة."))
            val plain = E2eReplayCrypto.decryptConversationJson(payload, key)
                .getOrElse { return@withContext Result.failure(it) }
            return@withContext E2eReplayCrypto.parseDecodedSession(plain)
        }

        val urlWithoutFragment = E2eReplayCrypto.stripFragment(shareableUrl)
        val apiUrl = urlWithoutFragment.replace("/replay/", "/v2/replay/")
        if (!E2eReplayCrypto.isAllowedEndpointUrl(apiUrl)) {
            return@withContext Result.failure(SecurityException("رابط إعادة العرض غير مسموح به أمنيًا."))
        }

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/json")
            }
            if (conn is HttpsURLConnection) {
                TlsSpkiPinVerifier.enforceOnConnection(conn, pinnedFingerprint)
            }
            val code = conn.responseCode
            val raw = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) {
                return@withContext Result.failure(IllegalStateException("تعذّر جلب الحزمة المشفّرة (HTTP $code)."))
            }
            val cipherB64Url = JSONObject(raw).getString("payload_b64")
            val plain = E2eReplayCrypto.decryptConversationJson(cipherB64Url, key)
                .getOrElse { return@withContext Result.failure(it) }
            E2eReplayCrypto.parseDecodedSession(plain)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }
}
