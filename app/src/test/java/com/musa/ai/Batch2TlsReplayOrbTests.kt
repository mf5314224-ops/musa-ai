package com.musa.ai

// Gemini Batch2 block 69, adapted: MessageEntity -> runtime.ReplayMessage;
// Robolectric runner (Batch1/MusaGapClosureTests precedent; org.json +
// GeminiSecurity.redact on the serialize path). Orb test depends on the
// other agent's ui/components MusaOrbState (block 66: 5 states, labelAr,
// fromLegacyMode incl. CONFLICT->ERROR — verified against the download).
// Redaction assertion made real: message carries api_key=... which the real
// GeminiSecurity.redact masks (block 69's original content never contained
// the asserted secret, so its assertion was vacuous).

import com.musa.ai.core.security.TlsPinVerificationResult
import com.musa.ai.core.security.TlsSpkiPinVerifier
import com.musa.ai.runtime.E2eReplayCrypto
import com.musa.ai.runtime.ReplayMessage
import com.musa.ai.ui.components.MusaOrbState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.math.BigInteger
import java.security.Principal
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class Batch2TlsReplayOrbTests {

    @Test
    fun batch2_tlsSpkiPinSupportsPrimaryBackupRotationAndRejectsMismatch() {
        val leafA = FakeX509Cert(spki = "leaf-public-key-A-bytes".toByteArray(), encodedCert = "cert-A".toByteArray())
        val leafB = FakeX509Cert(spki = "leaf-public-key-B-bytes".toByteArray(), encodedCert = "cert-B".toByteArray())
        val attacker = FakeX509Cert(spki = "attacker-public-key".toByteArray(), encodedCert = "cert-evil".toByteArray())

        val pinA = TlsSpkiPinVerifier.computeSpkiPin(leafA)
        val pinB = TlsSpkiPinVerifier.computeSpkiPin(leafB)
        assertTrue(pinA.startsWith(TlsSpkiPinVerifier.PREFIX_SPKI))
        assertNotEquals(pinA, pinB)

        val combined = TlsSpkiPinVerifier.combinePrimaryAndBackup(pinA, pinB)
        assertEquals(2, TlsSpkiPinVerifier.parseConfiguredPins(combined).size)

        val okPrimary = TlsSpkiPinVerifier.verifyCertificateChain(arrayOf(leafA), combined)
        assertTrue(okPrimary is TlsPinVerificationResult.Verified)

        val okBackup = TlsSpkiPinVerifier.verifyCertificateChain(arrayOf(leafB), combined)
        assertTrue("يجب قبول الشهادة الاحتياطية أثناء التدوير", okBackup is TlsPinVerificationResult.Verified)

        val mismatch = TlsSpkiPinVerifier.verifyCertificateChain(arrayOf(attacker), combined)
        assertTrue("يجب رفض أي شهادة غير مطابقة للبصمة", mismatch is TlsPinVerificationResult.PinMismatch)

        // التوافق الخلفي مع صيغة SHA256: القديمة
        val legacyPin = TlsSpkiPinVerifier.computeLegacyCertPin(leafA)
        val okLegacy = TlsSpkiPinVerifier.verifyCertificateChain(arrayOf(leafA), legacyPin)
        assertTrue(okLegacy is TlsPinVerificationResult.Verified)
    }

    @Test
    fun batch2_e2eReplayEncryptsLocallyKeepsKeyInFragmentAndRejectsWrongKey() {
        val msgs = listOf(
            ReplayMessage("user", "احسب 15% من 850", createdAt = 100L),
            ReplayMessage("assistant", "result 127.5 api_key=AIzaSySecretKey", createdAt = 200L)
        )
        val plain = E2eReplayCrypto.serializeConversation("جلسة اختبار", msgs)
        assertFalse("يجب تنقيح الأسرار قبل التشفير", plain.contains("AIzaSySecretKey"))

        val (cipher, key) = E2eReplayCrypto.encryptConversationJson(plain)
        assertFalse(cipher.contains("127.5"))
        assertFalse(cipher.contains(key))

        val shareUrl = "https://host.example.com/replay/abc123#key=$key"
        assertEquals(key, E2eReplayCrypto.extractFragmentKey(shareUrl))
        assertEquals("https://host.example.com/replay/abc123", E2eReplayCrypto.stripFragment(shareUrl))
        assertFalse(E2eReplayCrypto.stripFragment(shareUrl).contains(key))

        val decrypted = E2eReplayCrypto.decryptConversationJson(cipher, key).getOrThrow()
        val parsed = E2eReplayCrypto.parseDecodedSession(decrypted).getOrThrow()
        assertEquals("جلسة اختبار", parsed.title)
        assertEquals(2, parsed.messages.size)
        assertEquals("user", parsed.messages[0].first)

        val wrongKey = key.reversed()
        assertTrue(E2eReplayCrypto.decryptConversationJson(cipher, wrongKey).isFailure)
        assertNull(E2eReplayCrypto.extractFragmentKey("https://host.example.com/replay/abc123"))
    }

    @Test
    fun batch2_backupPinRotationKeepsPrimaryAndEndpointRuleIsHttpsOrLoopback() {
        val pinA = TlsSpkiPinVerifier.computeSpkiPin(
            FakeX509Cert(spki = "kA".toByteArray(), encodedCert = "cA".toByteArray()))
        val pinB = TlsSpkiPinVerifier.computeSpkiPin(
            FakeX509Cert(spki = "kB".toByteArray(), encodedCert = "cB".toByteArray()))
        // Block 62 adapted (pure field rotation, no DAO exists yet)
        assertEquals("$pinA|$pinB", TlsSpkiPinVerifier.rotateBackupPin(pinA, pinB))
        assertEquals(pinA, TlsSpkiPinVerifier.rotateBackupPin("$pinA|$pinB", pinA))
        assertNull(TlsSpkiPinVerifier.rotateBackupPin(null, pinB))
        assertNull(TlsSpkiPinVerifier.rotateBackupPin(pinA, "not-a-pin"))
        // Endpoint rule replacing SecurityGuard.isAllowedEndpointUrl
        assertTrue(E2eReplayCrypto.isAllowedEndpointUrl("https://host.example.com/v2/replay"))
        assertTrue(E2eReplayCrypto.isAllowedEndpointUrl("http://127.0.0.1:8765/v2/replay"))
        assertFalse(E2eReplayCrypto.isAllowedEndpointUrl("http://192.168.1.10:8765/v2/replay"))
        assertFalse(E2eReplayCrypto.isAllowedEndpointUrl("https://user:pass@host.example.com/v2/replay"))
    }

    @Test
    fun batch2_orbStateMapsAllFiveStatesCleanly() {
        assertEquals(MusaOrbState.IDLE, MusaOrbState.fromLegacyMode("IDLE"))
        assertEquals(MusaOrbState.LISTENING, MusaOrbState.fromLegacyMode("LISTENING"))
        assertEquals(MusaOrbState.THINKING, MusaOrbState.fromLegacyMode("THINKING"))
        assertEquals(MusaOrbState.EXECUTING, MusaOrbState.fromLegacyMode("EXECUTING"))
        assertEquals(MusaOrbState.ERROR, MusaOrbState.fromLegacyMode("CONFLICT"))
        assertEquals(5, MusaOrbState.entries.size)
        assertTrue(MusaOrbState.entries.all { it.labelAr.isNotBlank() })
    }

    private class FakeX509Cert(
        private val spki: ByteArray,
        private val encodedCert: ByteArray
    ) : X509Certificate() {
        override fun getEncoded(): ByteArray = encodedCert.clone()
        override fun getPublicKey(): PublicKey = object : PublicKey {
            override fun getAlgorithm(): String = "RSA"
            override fun getFormat(): String = "X.509"
            override fun getEncoded(): ByteArray = spki.clone()
        }
        override fun checkValidity() = Unit
        override fun checkValidity(date: Date?) = Unit
        override fun getVersion(): Int = 3
        override fun getSerialNumber(): BigInteger = BigInteger.ONE
        override fun getIssuerDN(): Principal = Principal { "CN=Test" }
        override fun getSubjectDN(): Principal = Principal { "CN=Test" }
        override fun getNotBefore(): Date = Date(0)
        override fun getNotAfter(): Date = Date(Long.MAX_VALUE)
        override fun getTBSCertificate(): ByteArray = encodedCert
        override fun getSignature(): ByteArray = ByteArray(0)
        override fun getSigAlgName(): String = "SHA256withRSA"
        override fun getSigAlgOID(): String = "1.2.840.113549.1.1.11"
        override fun getSigAlgParams(): ByteArray? = null
        override fun getIssuerUniqueID(): BooleanArray? = null
        override fun getSubjectUniqueID(): BooleanArray? = null
        override fun getKeyUsage(): BooleanArray? = null
        override fun getBasicConstraints(): Int = -1
        override fun getCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
        override fun getExtensionValue(oid: String?): ByteArray? = null
        override fun getNonCriticalExtensionOIDs(): MutableSet<String> = mutableSetOf()
        override fun hasUnsupportedCriticalExtension(): Boolean = false
        override fun verify(key: PublicKey?) = Unit
        override fun verify(key: PublicKey?, sigProvider: String?) = Unit
        override fun toString(): String = "FakeX509Cert"
    }
}
