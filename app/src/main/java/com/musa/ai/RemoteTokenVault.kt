package com.musa.ai

import android.content.Context
import java.net.HttpURLConnection

/**
 * Gemini gap-closure f20 (idx33) RemoteTokenVault, adapted to the real code:
 * - Gemini assumed `SecureKeyStore.saveRemoteHostSecret/getRemoteHostSecret/
 *   deleteRemoteHostSecret` on an injected instance. Real SecureKeyStore
 *   (gemini-next staged GeminiNext.kt) is an `object` in package com.musa.ai
 *   with `read(context, key)` / `write(context, key, value)` backed by an
 *   AndroidKeyStore AES-256-GCM key; blank write deletes. This vault maps
 *   each host to key `remote_host_token_<hostId>` on that real API.
 * - Gemini assumed `SecurityGuard.redactSecrets` (does not exist in repo);
 *   redaction is implemented here as pure logic ([redact]) so it is unit
 *   testable without AndroidKeyStore.
 * - Token is injected ONLY as `Authorization: Bearer …` header, never in a
 *   URL; a URL carrying token=/auth= or the token value itself is refused.
 * - The store functions are injectable for plain-JVM tests; production uses
 *   the [Context] secondary constructor.
 */
class RemoteTokenVault(
    private val readSecret: (String) -> String,
    private val writeSecret: (String, String) -> Unit
) {
    constructor(context: Context) : this(
        readSecret = { key -> SecureKeyStore.read(context, key) },
        writeSecret = { key, value -> SecureKeyStore.write(context, key, value) }
    )

    fun saveToken(hostId: String, rawToken: String) {
        writeSecret(storageKey(hostId), rawToken.trim())
    }

    /** Raw token for the HTTP client constructor only; never log/display. */
    fun tokenForClient(hostId: String): String = readSecret(storageKey(hostId))

    fun hasToken(hostId: String): Boolean =
        readSecret(storageKey(hostId)).isNotBlank()

    fun deleteToken(hostId: String) {
        // SecureKeyStore.write with blank removes both _enc and legacy keys.
        writeSecret(storageKey(hostId), "")
    }

    /** Call only inside the HTTP layer, before connect(). */
    fun attachBearerHeaderOnly(hostId: String, connection: HttpURLConnection) {
        val urlText = connection.url.toString()
        require(!urlHasTokenParam(urlText)) {
            "مرفوض أمنيًا: يُمنع تمرير رمز المضيف في رابط URL."
        }
        val token = readSecret(storageKey(hostId)).takeIf { it.isNotBlank() } ?: return
        require(!urlText.contains(token)) { "مرفوض أمنيًا: تم رصد تسرب الرمز داخل الرابط." }
        connection.setRequestProperty("Authorization", "Bearer $token")
    }

    /** Redact the actual stored token (and generic Bearer/token= forms). */
    fun redactIfPresent(hostId: String, text: String): String =
        redact(text, readSecret(storageKey(hostId)).takeIf { it.length >= 6 })

    companion object {
        fun storageKey(hostId: String): String =
            "remote_host_token_" + hostId.trim().lowercase()
                .replace(Regex("[^a-z0-9_.-]"), "_")

        fun urlHasTokenParam(url: String): Boolean =
            url.contains("token=", ignoreCase = true) ||
                url.contains("auth=", ignoreCase = true)

        /**
         * Pure redaction (replaces nonexistent SecurityGuard.redactSecrets):
         * exact token value first, then `Bearer <value>` and `token=<value>`
         * shapes, so logs/errors never carry a credential.
         */
        fun redact(text: String, exactToken: String? = null): String {
            var out = text
            if (!exactToken.isNullOrBlank() && exactToken.length >= 6) {
                out = out.replace(exactToken, "[REDACTED_HOST_TOKEN]")
            }
            out = out.replace(
                Regex("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]{6,}"),
                "Bearer [REDACTED_SECRET]"
            )
            out = out.replace(
                Regex("(?i)(token|auth)=[^\\s&\"']+"),
                "$1=[REDACTED_SECRET]"
            )
            return out
        }
    }
}
