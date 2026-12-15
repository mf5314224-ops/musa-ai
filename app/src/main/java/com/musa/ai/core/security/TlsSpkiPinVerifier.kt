package com.musa.ai.core.security

// Gemini Batch2 block 60, staged verbatim except this header and
// rotateBackupPin() below (block 62's logic minus its DAO: no
// RemoteHostManager/RemoteHostEntity/getRemoteHost/upsertRemoteHost exists
// in any staged base — grep of all ci-upload, 2026-12-15 — so backup-pin
// rotation is exposed as a pure function on the stored pin field for the
// future host manager / caller to persist. Block 61's probe snippet
// (HostProbeResult/SSLSocket) likewise has no real host file to patch;
// computeSpkiPin() is its core and is here. Block 63's enforce snippet is
// wired in runtime/E2eReplayClient.kt (publish + fetch).)

import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

sealed class TlsPinVerificationResult {
    data class Verified(val matchedPin: String, val matchedChainIndex: Int) : TlsPinVerificationResult()
    data class PinMismatch(
        val expectedPins: List<String>,
        val actualLeafSpkiPin: String,
        val actualLeafCertPin: String
    ) : TlsPinVerificationResult()
    data object NotPinned : TlsPinVerificationResult()
    data class Error(val reasonAr: String) : TlsPinVerificationResult()
}

/**
 * تثبيت TLS عبر بصمة SPKI SHA-256 (SubjectPublicKeyInfo) مع دعم بصمتين (رئيسية + احتياطية للتدوير)
 * بصيغة "SPKI_SHA256:<b64>|SPKI_SHA256:<backup_b64>"، والتوافق الخلفي مع صيغة "SHA256:xx:yy:...".
 */
object TlsSpkiPinVerifier {

    const val PREFIX_SPKI = "SPKI_SHA256:"
    const val PREFIX_LEGACY_CERT = "SHA256:"

    fun computeSpkiPin(cert: X509Certificate): String {
        val spkiBytes = cert.publicKey.encoded
        val digest = MessageDigest.getInstance("SHA-256").digest(spkiBytes)
        return PREFIX_SPKI + Base64.getEncoder().encodeToString(digest)
    }

    fun computeLegacyCertPin(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        val hex = digest.joinToString("") { "%02x".format(it) }
        return PREFIX_LEGACY_CERT + hex.take(32).chunked(4).joinToString(":")
    }

    /** تحليل حقل البصمة المخزّن في RemoteHostEntity (يدعم بصمة واحدة أو primary|backup) */
    fun parseConfiguredPins(rawPinField: String?): List<String> {
        if (rawPinField.isNullOrBlank()) return emptyList()
        return rawPinField.split("|", ",", "\n")
            .map { it.trim() }
            .filter {
                it.startsWith(PREFIX_SPKI, ignoreCase = true) ||
                    it.startsWith(PREFIX_LEGACY_CERT, ignoreCase = true)
            }
            .distinct()
    }

    fun combinePrimaryAndBackup(primaryPin: String, backupPin: String? = null): String {
        val cleanPrimary = primaryPin.trim()
        val cleanBackup = backupPin?.trim().orEmpty()
        return if (cleanBackup.isEmpty()) cleanPrimary else "$cleanPrimary|$cleanBackup"
    }


    /**
     * Block 62 (updateHostBackupPin) adapted: pure rotation of the stored
     * pin field. Keeps the existing primary pin, replaces/adds the backup.
     * Caller persists the returned field (no DAO/entity exists yet).
     * Returns null when there is no valid primary pin or the backup is not
     * a recognised pin — never silently drops the primary.
     */
    fun rotateBackupPin(existingPinField: String?, backupSpkiPin: String): String? {
        val primary = parseConfiguredPins(existingPinField).firstOrNull() ?: return null
        val backup = parseConfiguredPins(backupSpkiPin).firstOrNull() ?: return null
        if (backup == primary) return primary
        return combinePrimaryAndBackup(primary, backup)
    }

    fun verifyCertificateChain(
        certificates: Array<out Certificate>?,
        configuredPinField: String?
    ): TlsPinVerificationResult {
        val expectedPins = parseConfiguredPins(configuredPinField)
        if (expectedPins.isEmpty()) return TlsPinVerificationResult.NotPinned
        if (certificates.isNullOrEmpty()) {
            return TlsPinVerificationResult.Error("لم يُقدّم الخادم سلسلة شهادات TLS للتحقق منها.")
        }

        val x509Chain = certificates.filterIsInstance<X509Certificate>()
        if (x509Chain.isEmpty()) {
            return TlsPinVerificationResult.Error("سلسلة شهادات TLS غير صالحة (ليست X.509).")
        }

        for ((index, cert) in x509Chain.withIndex()) {
            val spkiPin = computeSpkiPin(cert)
            val legacyPin = computeLegacyCertPin(cert)
            for (expected in expectedPins) {
                val matched = when {
                    expected.startsWith(PREFIX_SPKI, ignoreCase = true) ->
                        constantTimeEquals(spkiPin, expected)
                    expected.startsWith(PREFIX_LEGACY_CERT, ignoreCase = true) ->
                        constantTimeEquals(legacyPin.lowercase(), expected.lowercase())
                    else -> false
                }
                if (matched) {
                    return TlsPinVerificationResult.Verified(matchedPin = expected, matchedChainIndex = index)
                }
            }
        }

        val leaf = x509Chain.first()
        return TlsPinVerificationResult.PinMismatch(
            expectedPins = expectedPins,
            actualLeafSpkiPin = computeSpkiPin(leaf),
            actualLeafCertPin = computeLegacyCertPin(leaf)
        )
    }

    /**
     * يتحقق من اتصال HttpsURLConnection بعد connect() ويرمي SecurityException فورًا عند عدم التطابق.
     */
    fun enforceOnConnection(connection: HttpsURLConnection, configuredPinField: String?): TlsPinVerificationResult {
        val pins = parseConfiguredPins(configuredPinField)
        if (pins.isEmpty()) return TlsPinVerificationResult.NotPinned
        connection.connect()
        val result = verifyCertificateChain(connection.serverCertificates, configuredPinField)
        when (result) {
            is TlsPinVerificationResult.Verified, TlsPinVerificationResult.NotPinned -> return result
            is TlsPinVerificationResult.PinMismatch -> {
                connection.disconnect()
                throw SecurityException(
                    "تحذير أمني (TLS Pin Mismatch): بصمة المفتاح العام للمضيف تغيّرت (${result.actualLeafSpkiPin.take(26)}...) ولا تطابق البصمة الموثوقة."
                )
            }
            is TlsPinVerificationResult.Error -> {
                connection.disconnect()
                throw SecurityException(result.reasonAr)
            }
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}
