package com.musa.ai.runtime

import com.musa.ai.GeminiSecurity
import com.musa.ai.RemoteProtocol
import com.musa.ai.ToolAudit
import com.musa.ai.core.security.ApprovalTokenCipher
import com.musa.ai.core.security.KeystoreApprovalTokenCipher
import com.musa.ai.data.OfflineCommandDao
import com.musa.ai.data.OfflineCommandEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * مدير الطابور غير المتصل الدائم:
 * - يحفظ الأوامر في Room بـ Idempotency-Key ثابت لا يتغير عند إعادة المحاولة.
 * - يمنع إعادة تنفيذ أوامر MUTATING تلقائيًا بعد الانقطاع أو إعادة التشغيل (تتحول إلى NEEDS_REAPPROVAL).
 *
 * Gemini Batch1 f3 (block 47), adapted to the real repo / CI370 bases:
 * - DAO/entity are com.musa.ai.data.* (not data.local.*).
 * - No SecurityGuard: real ToolAudit.shellAllowed + RemoteProtocol.needsApproval
 *   + GeminiSecurity.redact, exactly as the gap-closure base.
 * - tokenCipher defaults to KeystoreApprovalTokenCipher() so the existing
 *   one-arg caller PersistentOfflineQueueManager(dao) in MikaDshUi is unchanged;
 *   tests inject JvmAesGcmApprovalTokenCipher.
 * - approvalToken is NEVER stored plaintext: encryptForStorage (ENC_V1:…)
 *   before Room, decrypted only in memory at send time, cleared right after.
 *   Legacy plaintext rows are sanitized to NEEDS_REAPPROVAL on launch.
 */
class PersistentOfflineQueueManager(
    private val dao: OfflineCommandDao,
    private val tokenCipher: ApprovalTokenCipher = KeystoreApprovalTokenCipher()
) {
    val queueItems: Flow<List<OfflineCommandEntity>> = dao.observeAll()
    val pendingCount: Flow<Int> = dao.observePendingCount()

    /**
     * يُستدعى مرة واحدة عند إقلاع التطبيق:
     * 1) أوامر MUTATING المعلّقة -> NEEDS_REAPPROVAL ورمزها يُصفّر (DAO).
     * 2) أي رمز متبقٍ بصيغة نص صريح قديمة (بلا ENC_V1:) يُمسح ويُحجز الأمر
     *    في NEEDS_REAPPROVAL — ما عدا الحالات المنتهية SENT/CANCELLED فيُمسح
     *    الرمز فقط دون إحياء الأمر.
     * Returns how many rows were parked/cleaned.
     */
    suspend fun sanitizeOnAppLaunch(): Int = withContext(Dispatchers.IO) {
        var cleaned = dao.parkMutatingForReapproval(System.currentTimeMillis())
        val now = System.currentTimeMillis()
        for (item in dao.observeAll().first()) {
            val token = item.approvalToken
            if (token.isNullOrBlank() || tokenCipher.isEncryptedFormat(token)) continue
            val nextStatus = if (item.status == "SENT" || item.status == "CANCELLED") {
                item.status
            } else {
                "NEEDS_REAPPROVAL"
            }
            dao.updateState(
                item.id, nextStatus, null, item.attempts,
                "legacy plaintext approval token cleared", now
            )
            cleaned++
        }
        cleaned
    }

    suspend fun enqueue(
        hostId: String,
        sessionId: String,
        commandType: String,
        payloadJson: String,
        isMutating: Boolean,
        approvalToken: String?,
        idempotencyKey: String = UUID.randomUUID().toString()
    ): Result<OfflineCommandEntity> = withContext(Dispatchers.IO) {
        // Adaptation: no such guard class in repo -> real ToolAudit.shellAllowed (All112b).
        if (!ToolAudit.shellAllowed("$commandType $payloadJson")) {
            return@withContext Result.failure(SecurityException("مرفوض أمنيًا: محاولة حقن أوامر Shell."))
        }
        if (dao.countActivePending() >= MAX_QUEUE_SIZE) {
            return@withContext Result.failure(IllegalStateException("طابور الأوامر ممتلئ (الحد الأقصى $MAX_QUEUE_SIZE)."))
        }

        // Adaptation: real RemoteProtocol.needsApproval (GeminiLive) — only
        // status/health/logs/ping are read-only; everything else needs approval.
        val effectiveMutating = isMutating || RemoteProtocol.needsApproval(commandType)
        val initialStatus = if (effectiveMutating && approvalToken.isNullOrBlank()) "NEEDS_REAPPROVAL" else "PENDING"
        // Batch1: encrypt before Room; if encryption fails, fail the enqueue
        // rather than ever persisting a plaintext approval token.
        val encryptedToken = if (effectiveMutating && !approvalToken.isNullOrBlank()) {
            runCatching { tokenCipher.encryptForStorage(approvalToken) }.getOrElse {
                return@withContext Result.failure(
                    IllegalStateException("تعذّر تشفير رمز الموافقة؛ لم يُحفظ الأمر.")
                )
            }
        } else {
            null
        }
        val now = System.currentTimeMillis()

        val entity = OfflineCommandEntity(
            id = UUID.randomUUID().toString(),
            hostId = hostId,
            sessionId = sessionId,
            commandType = commandType,
            payloadJson = payloadJson,
            idempotencyKey = idempotencyKey,
            riskLevel = if (effectiveMutating) "MUTATING" else "READ_ONLY",
            status = initialStatus,
            approvalToken = encryptedToken,
            createdAtMs = now,
            updatedAtMs = now
        )
        val rowId = dao.enqueue(entity)
        if (rowId == -1L) {
            return@withContext Result.failure(IllegalStateException("أمر مكرر: نفس Idempotency-Key محفوظ مسبقًا."))
        }
        Result.success(entity)
    }

    /** تفريغ تلقائي آمن: يعيد إرسال أوامر READ_ONLY فقط بنفس Idempotency-Key عند عودة الاتصال */
    suspend fun flushSafeReadOnly(
        hostId: String,
        sender: suspend (OfflineCommandEntity) -> Result<Unit>
    ): Result<Int> = withContext(Dispatchers.IO) {
        val safeItems = dao.getAutoReplayableReadOnly(hostId)
        var sentCount = 0
        for (item in safeItems) {
            // Read-only replay never carries an approval token on the wire,
            // even if a legacy/encrypted value somehow sits in the row.
            val res = sender(item.copy(approvalToken = null))
            val now = System.currentTimeMillis()
            if (res.isSuccess) {
                dao.updateState(item.id, "SENT", null, item.attempts + 1, "", now)
                sentCount++
            } else {
                val err = GeminiSecurity.redact(res.exceptionOrNull()?.message ?: "تعذّر الإرسال").take(200)
                val nextStatus = if (item.attempts + 1 >= MAX_ATTEMPTS) "FAILED" else "PENDING"
                dao.updateState(item.id, nextStatus, null, item.attempts + 1, err, now)
                return@withContext Result.failure(IllegalStateException(err))
            }
        }
        dao.pruneOld(System.currentTimeMillis() - PRUNE_AFTER_MS)
        Result.success(sentCount)
    }

    /**
     * إعادة تنفيذ أمر MUTATING فقط بعد موافقة صريحة جديدة من المستخدم وبنفس
     * Idempotency-Key. Batch1: الرمز الجديد يُشفّر قبل أي كتابة في Room،
     * يُفك في الذاكرة لحظة الإرسال فقط، ويُمسح من Room فور انتهاء المحاولة
     * (نجاحًا -> SENT، فشلًا -> NEEDS_REAPPROVAL بلا رمز).
     */
    suspend fun reapproveAndExecuteMutating(
        commandId: String,
        freshApprovalToken: String,
        sender: suspend (OfflineCommandEntity) -> Result<Unit>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanApproval = freshApprovalToken.trim()
        if (cleanApproval.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("رمز الموافقة الصريح مطلوب."))
        }
        val item = dao.getById(commandId)
            ?: return@withContext Result.failure(IllegalArgumentException("الأمر غير موجود في الطابور."))
        if (item.status == "SENT" || item.status == "CANCELLED") {
            return@withContext Result.failure(IllegalStateException("الأمر منتهٍ بالفعل (${item.status})."))
        }

        val encrypted = runCatching { tokenCipher.encryptForStorage(cleanApproval) }.getOrElse {
            return@withContext Result.failure(
                IllegalStateException("تعذّر تشفير رمز الموافقة؛ لم يُنفّذ الأمر.")
            )
        }
        dao.updateState(item.id, "PENDING", encrypted, item.attempts, "", System.currentTimeMillis())

        val decryptedForWire = tokenCipher.decryptFromStorage(encrypted)
        if (decryptedForWire.isNullOrBlank()) {
            // Never leave a stuck PENDING row holding an undecryptable token.
            dao.updateState(
                item.id, "NEEDS_REAPPROVAL", null, item.attempts + 1,
                "approval token decrypt failed", System.currentTimeMillis()
            )
            return@withContext Result.failure(IllegalStateException("فشل فك تشفير رمز الموافقة."))
        }

        val transientCommand = item.copy(approvalToken = decryptedForWire, status = "PENDING")
        val res = sender(transientCommand)
        val now = System.currentTimeMillis()
        if (res.isSuccess) {
            dao.updateState(item.id, "SENT", null, item.attempts + 1, "", now)
            Result.success(Unit)
        } else {
            val err = GeminiSecurity.redact(res.exceptionOrNull()?.message ?: "فشل التنفيذ").take(200)
            // يعود إلى NEEDS_REAPPROVAL ولا يُعاد إرساله تلقائيًا أبدًا
            dao.updateState(item.id, "NEEDS_REAPPROVAL", null, item.attempts + 1, err, now)
            Result.failure(IllegalStateException(err))
        }
    }

    suspend fun cancelCommand(commandId: String) = withContext(Dispatchers.IO) {
        dao.cancel(commandId, System.currentTimeMillis())
    }

    companion object {
        private const val MAX_QUEUE_SIZE = 50
        private const val MAX_ATTEMPTS = 5
        private const val PRUNE_AFTER_MS = 7L * 24L * 3600L * 1000L
    }
}
