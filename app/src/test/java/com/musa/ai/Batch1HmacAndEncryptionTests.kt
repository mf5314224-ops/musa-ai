package com.musa.ai

import com.musa.ai.core.security.JvmAesGcmApprovalTokenCipher
import com.musa.ai.data.OfflineCommandDao
import com.musa.ai.data.OfflineCommandEntity
import com.musa.ai.runtime.PersistentOfflineQueueManager
import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.runtime.WebBridgeMessageType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Gemini Batch1 f12 (block 56), adapted to real classes:
 * - DAO/entity are com.musa.ai.data.* (not data.local.*).
 * - runBlocking, not runTest: kotlinx-coroutines-test is not a test
 *   dependency in this repo (MigrationTest precedent).
 * - Robolectric runner, same as MusaGapClosureTests/MusaSpeedBenchmarkTest
 *   (codec path touches GeminiSecurity.redact).
 * - Extra: HANDSHAKE_INIT must be rejected inbound, and a legacy plaintext
 *   token row must be sanitized to NEEDS_REAPPROVAL with the token cleared.
 */
@RunWith(RobolectricTestRunner::class)
class Batch1HmacAndEncryptionTests {

    @Test
    fun batch1_item1_handshakeKeyAllowsWebClientToSignValidCanonicalHmac() {
        val codec = SignedWebMessageCodec()
        val handshakeRaw = codec.buildHandshakeInitMessage(
            JSONObject().put("host", "TermuxHost").put("seq", 5)
        )
        val handshake = JSONObject(handshakeRaw)
        assertEquals("HANDSHAKE_INIT", handshake.getString("type"))
        val keyBytes = Base64.getDecoder().decode(handshake.getString("keyB64"))
        assertEquals(32, keyBytes.size)

        // محاكاة توقيع صفحة الويب (بترتيب مفاتيح مختلف لإثبات قوة canonicalJson)
        val nonce = "web-nonce-123456"
        val ts = System.currentTimeMillis()
        val payloadFromWeb = JSONObject().put("z", 2).put("a", "hello")
        val canonical = SignedWebMessageCodec.canonicalJson(payloadFromWeb)
        assertEquals("""{"a":"hello","z":2}""", canonical)

        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(keyBytes, "HmacSHA256"))
        }
        val sig = Base64.getEncoder().encodeToString(
            mac.doFinal("PING|$nonce|$ts|$canonical".toByteArray(Charsets.UTF_8))
        )
        val inboundJson = JSONObject()
            .put("type", "PING")
            .put("nonce", nonce)
            .put("ts", ts)
            .put("payload", payloadFromWeb)
            .put("sig", sig)
            .toString()

        val verified = codec.verifyInbound(inboundJson)
        assertTrue("يجب قبول الرسالة الموقّعة بسر HANDSHAKE_INIT", verified.isSuccess)
        assertEquals(WebBridgeMessageType.PING, verified.getOrThrow().type)

        // HANDSHAKE_INIT وارد من الويب مرفوض دائمًا
        assertTrue(codec.verifyInbound(handshakeRaw).isFailure)

        // بعد تدوير السر يجب رفض أي توقيع بالمفتاح القديم
        codec.rotateSessionSecret()
        val afterRotate = codec.verifyInbound(inboundJson.replace(nonce, "web-nonce-999999"))
        assertTrue("يجب رفض المفتاح القديم بعد التدوير", afterRotate.isFailure)
    }

    @Test
    fun batch1_item2_approvalTokenIsEncryptedInRoomNeverPlaintextAndClearedOnLaunch() = runBlocking {
        val fakeDao = InMemoryOfflineCommandDao()
        val cipher = JvmAesGcmApprovalTokenCipher()
        val manager = PersistentOfflineQueueManager(fakeDao, cipher)

        val plainApproval = "usr-approval-secret-987654"
        val enqueued = manager.enqueue(
            hostId = "h1",
            sessionId = "s1",
            commandType = "exec.sandbox",
            payloadJson = """{"order":"test"}""",
            isMutating = true,
            approvalToken = plainApproval,
            idempotencyKey = "idem-mut-enc-1"
        ).getOrThrow()

        // القيمة المخزنة في Room مشفّرة بالكامل ولا تحتوي النص الصريح
        val stored = fakeDao.getById(enqueued.id)!!
        assertTrue(cipher.isEncryptedFormat(stored.approvalToken))
        assertFalse("ممنوع تخزين رمز الموافقة كنص صريح في Room", stored.approvalToken!!.contains(plainApproval))
        assertNotEquals(plainApproval, stored.approvalToken)
        assertEquals(plainApproval, cipher.decryptFromStorage(stored.approvalToken))

        // عند إعادة الإقلاع: تُحجز أوامر MUTATING وتُصفّر الرموز
        manager.sanitizeOnAppLaunch()
        val parked = fakeDao.getById(enqueued.id)!!
        assertEquals("NEEDS_REAPPROVAL", parked.status)
        assertNull(parked.approvalToken)

        // flushSafeReadOnly يجب ألا يعيد تنفيذ الأمر المغيّر
        var autoSent = 0
        manager.flushSafeReadOnly("h1") { autoSent++; Result.success(Unit) }
        assertEquals(0, autoSent)

        // بعد موافقة صريحة جديدة: يُفك الرمز لحظة الإرسال فقط ثم يُمسح من Room
        var receivedOnWire: String? = null
        val reapproved = manager.reapproveAndExecuteMutating(enqueued.id, "fresh-approval-777") { cmd ->
            receivedOnWire = cmd.approvalToken
            Result.success(Unit)
        }
        assertTrue(reapproved.isSuccess)
        assertEquals("fresh-approval-777", receivedOnWire)
        val afterSend = fakeDao.getById(enqueued.id)!!
        assertEquals("SENT", afterSend.status)
        assertNull("يجب مسح رمز الموافقة من Room فور انتهاء الإرسال", afterSend.approvalToken)

        // صف قديم برمز نص صريح: يُنظّف إلى NEEDS_REAPPROVAL بلا رمز
        fakeDao.enqueue(
            OfflineCommandEntity(
                id = "legacy-1", hostId = "h1", sessionId = "s1",
                commandType = "exec.sandbox", payloadJson = "{}",
                idempotencyKey = "idem-legacy-1", riskLevel = "MUTATING",
                status = "NEEDS_REAPPROVAL", approvalToken = "legacy-plaintext-token",
                createdAtMs = 1L, updatedAtMs = 1L
            )
        )
        manager.sanitizeOnAppLaunch()
        val legacy = fakeDao.getById("legacy-1")!!
        assertEquals("NEEDS_REAPPROVAL", legacy.status)
        assertNull(legacy.approvalToken)

        // المشفّر يرفض أي نص صريح غير مسبوق بـ ENC_V1:
        assertNull(cipher.decryptFromStorage("legacy-plaintext-token"))
        assertFalse(cipher.isEncryptedFormat("legacy-plaintext-token"))
    }

    private class InMemoryOfflineCommandDao : OfflineCommandDao {
        private val items = MutableStateFlow<List<OfflineCommandEntity>>(emptyList())

        override suspend fun getAutoReplayableReadOnly(hostId: String, limit: Int): List<OfflineCommandEntity> =
            items.value.filter { it.hostId == hostId && it.status == "PENDING" && it.riskLevel == "READ_ONLY" }.take(limit)

        override suspend fun getById(id: String): OfflineCommandEntity? = items.value.firstOrNull { it.id == id }
        override fun observeAll(): Flow<List<OfflineCommandEntity>> = items
        override fun observePendingCount(): Flow<Int> =
            items.map { l -> l.count { it.status in setOf("PENDING", "NEEDS_REAPPROVAL") } }
        override suspend fun countActivePending(): Int =
            items.value.count { it.status in setOf("PENDING", "NEEDS_REAPPROVAL") }

        override suspend fun enqueue(entity: OfflineCommandEntity): Long {
            if (items.value.any { it.idempotencyKey == entity.idempotencyKey }) return -1L
            items.value = items.value + entity
            return items.value.size.toLong()
        }

        override suspend fun parkMutatingForReapproval(nowMs: Long): Int {
            var count = 0
            items.value = items.value.map {
                if (it.riskLevel == "MUTATING" && it.status == "PENDING") {
                    count++
                    it.copy(status = "NEEDS_REAPPROVAL", approvalToken = null, updatedAtMs = nowMs)
                } else it
            }
            return count
        }

        override suspend fun updateState(
            id: String, status: String, approvalToken: String?,
            attempts: Int, lastError: String, nowMs: Long
        ) {
            items.value = items.value.map {
                if (it.id == id) {
                    it.copy(
                        status = status, approvalToken = approvalToken,
                        attempts = attempts, lastError = lastError, updatedAtMs = nowMs
                    )
                } else it
            }
        }

        override suspend fun cancel(id: String, nowMs: Long) {
            items.value = items.value.map {
                if (it.id == id) it.copy(status = "CANCELLED", approvalToken = null, updatedAtMs = nowMs) else it
            }
        }

        override suspend fun pruneOld(olderThanMs: Long) {
            items.value = items.value.filterNot {
                it.status in setOf("SENT", "CANCELLED") && it.updatedAtMs < olderThanMs
            }
        }

        override suspend fun clearAll() {
            items.value = emptyList()
        }
    }
}
