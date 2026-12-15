package com.musa.ai.runtime

import com.musa.ai.GeminiSecurity
import com.musa.ai.RemoteProtocol
import com.musa.ai.ToolAudit

import com.musa.ai.data.OfflineCommandDao
import com.musa.ai.data.OfflineCommandEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * مدير الطابور غير المتصل الدائم:
 * - يحفظ الأوامر في Room بـ Idempotency-Key ثابت لا يتغير عند إعادة المحاولة.
 * - يمنع إعادة تنفيذ أوامر MUTATING تلقائيًا بعد الانقطاع أو إعادة التشغيل (تتحول إلى NEEDS_REAPPROVAL).
 */
class PersistentOfflineQueueManager(
    private val dao: OfflineCommandDao
) {
    val queueItems: Flow<List<OfflineCommandEntity>> = dao.observeAll()
    val pendingCount: Flow<Int> = dao.observePendingCount()

    /** يُستدعى مرة واحدة عند إقلاع التطبيق في MusaApplication / StartupGate */
    suspend fun sanitizeOnAppLaunch(): Int = withContext(Dispatchers.IO) {
        dao.parkMutatingForReapproval(System.currentTimeMillis())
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
            approvalToken = if (effectiveMutating) approvalToken else null,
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
            val res = sender(item)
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

    /** إعادة تنفيذ أمر MUTATING فقط بعد موافقة صريحة جديدة من المستخدم وبنفس Idempotency-Key */
    suspend fun reapproveAndExecuteMutating(
        commandId: String,
        freshApprovalToken: String,
        sender: suspend (OfflineCommandEntity) -> Result<Unit>
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (freshApprovalToken.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("رمز الموافقة الصريح مطلوب."))
        }
        val item = dao.getById(commandId)
            ?: return@withContext Result.failure(IllegalArgumentException("الأمر غير موجود في الطابور."))
        if (item.status == "SENT" || item.status == "CANCELLED") {
            return@withContext Result.failure(IllegalStateException("الأمر منتهٍ بالفعل (${item.status})."))
        }

        val approvedItem = item.copy(approvalToken = freshApprovalToken, status = "PENDING")
        val res = sender(approvedItem)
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