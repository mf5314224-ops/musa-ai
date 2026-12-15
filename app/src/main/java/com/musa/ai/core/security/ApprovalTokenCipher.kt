package com.musa.ai.core.security

import com.musa.ai.SecureKeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Gemini Batch1 f2 (block 46), adapted to the real repo:
 * - SecureKeyStore is an `object` in com.musa.ai (GeminiNext.kt), NOT a class
 *   in core.security and NOT constructor-injected. Its real API is
 *   encrypt(plain): String ("base64(iv):base64(ct)", AES-256-GCM,
 *   AndroidKeyStore) / decrypt(stored): String? — so the production impl
 *   below uses those directly and GeminiNext.kt needs NO overwrite
 *   (Gemini's f1 encryptOpaqueString/decryptOpaqueString snippet is not
 *   required; see KOTLIN_NOTES.md).
 * - Stored format is always "ENC_V1:" + ciphertext. Anything without the
 *   prefix is legacy plaintext and decrypts to null (never trusted).
 */
interface ApprovalTokenCipher {
    fun encryptForStorage(plainToken: String): String
    fun decryptFromStorage(storedValue: String?): String?
    fun isEncryptedFormat(storedValue: String?): Boolean =
        !storedValue.isNullOrBlank() && storedValue.startsWith(PREFIX_ENC_V1)

    companion object {
        const val PREFIX_ENC_V1 = "ENC_V1:"
    }
}

/**
 * التنفيذ الإنتاجي: AndroidKeyStore AES-256-GCM عبر SecureKeyStore الحقيقي.
 * No-arg on purpose: PersistentOfflineQueueManager(dao) callers (MikaDshUi)
 * keep compiling via the default parameter, and merely constructing this
 * class touches no Android API — the Keystore is hit only on encrypt/decrypt.
 */
class KeystoreApprovalTokenCipher : ApprovalTokenCipher {

    override fun encryptForStorage(plainToken: String): String {
        val clean = plainToken.trim()
        require(clean.isNotEmpty()) { "رمز الموافقة فارغ." }
        if (clean.startsWith(ApprovalTokenCipher.PREFIX_ENC_V1)) return clean
        return ApprovalTokenCipher.PREFIX_ENC_V1 + SecureKeyStore.encrypt(clean)
    }

    override fun decryptFromStorage(storedValue: String?): String? {
        if (storedValue.isNullOrBlank()) return null
        if (!storedValue.startsWith(ApprovalTokenCipher.PREFIX_ENC_V1)) {
            // رفض اعتبار أي نص صريح قديم رمزًا صالحًا للتنفيذ
            return null
        }
        val stored = storedValue.removePrefix(ApprovalTokenCipher.PREFIX_ENC_V1)
        return SecureKeyStore.decrypt(stored)?.takeIf { it.isNotBlank() }
    }
}

/**
 * تنفيذ AES-256-GCM قياسي يعمل على JVM الخالص لاختبارات الوحدة بدون محاكي.
 * Payload after the prefix: Base64(12-byte IV || ciphertext+tag).
 */
class JvmAesGcmApprovalTokenCipher(
    private val rawKey32: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
) : ApprovalTokenCipher {

    init {
        require(rawKey32.size == 32) { "مفتاح AES-256 يجب أن يكون 32 بايت." }
    }

    override fun encryptForStorage(plainToken: String): String {
        val clean = plainToken.trim()
        require(clean.isNotEmpty()) { "رمز الموافقة فارغ." }
        if (clean.startsWith(ApprovalTokenCipher.PREFIX_ENC_V1)) return clean
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(rawKey32, "AES"), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return ApprovalTokenCipher.PREFIX_ENC_V1 + Base64.getEncoder().encodeToString(combined)
    }

    override fun decryptFromStorage(storedValue: String?): String? {
        if (storedValue.isNullOrBlank() ||
            !storedValue.startsWith(ApprovalTokenCipher.PREFIX_ENC_V1)
        ) return null
        return runCatching {
            val combined = Base64.getDecoder()
                .decode(storedValue.removePrefix(ApprovalTokenCipher.PREFIX_ENC_V1))
            if (combined.size <= 12) return null
            val iv = combined.copyOfRange(0, 12)
            val encrypted = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(rawKey32, "AES"), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
