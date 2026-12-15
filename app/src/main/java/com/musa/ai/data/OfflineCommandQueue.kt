package com.musa.ai.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "offline_command_queue",
    indices = [
        Index(value = ["hostId", "status", "createdAtMs"]),
        Index(value = ["idempotencyKey"], unique = true)
    ]
)
data class OfflineCommandEntity(
    @PrimaryKey val id: String,
    val hostId: String,
    val sessionId: String,
    val commandType: String,
    val payloadJson: String,
    val idempotencyKey: String,
    val riskLevel: String,          // "READ_ONLY" | "MUTATING"
    val status: String,             // "PENDING" | "NEEDS_REAPPROVAL" | "SENT" | "CANCELLED" | "FAILED"
    val approvalToken: String? = null,
    val attempts: Int = 0,
    val lastError: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Dao
interface OfflineCommandDao {
    @Query(
        """
        SELECT * FROM offline_command_queue
        WHERE hostId = :hostId AND status = 'PENDING' AND riskLevel = 'READ_ONLY'
        ORDER BY createdAtMs ASC LIMIT :limit
        """
    )
    suspend fun getAutoReplayableReadOnly(hostId: String, limit: Int = 50): List<OfflineCommandEntity>

    @Query("SELECT * FROM offline_command_queue WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): OfflineCommandEntity?

    @Query("SELECT * FROM offline_command_queue ORDER BY createdAtMs DESC LIMIT 50")
    fun observeAll(): Flow<List<OfflineCommandEntity>>

    @Query("SELECT COUNT(*) FROM offline_command_queue WHERE status IN ('PENDING', 'NEEDS_REAPPROVAL')")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM offline_command_queue WHERE status IN ('PENDING', 'NEEDS_REAPPROVAL')")
    suspend fun countActivePending(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(entity: OfflineCommandEntity): Long

    /** يُستدعى عند كل إقلاع للتطبيق لمنع إعادة تنفيذ أي أمر MUTATING تلقائيًا بعد الإغلاق */
    @Query(
        """
        UPDATE offline_command_queue
        SET status = 'NEEDS_REAPPROVAL', approvalToken = NULL, updatedAtMs = :nowMs
        WHERE riskLevel = 'MUTATING' AND status = 'PENDING'
        """
    )
    suspend fun parkMutatingForReapproval(nowMs: Long): Int

    @Query(
        """
        UPDATE offline_command_queue
        SET status = :status, approvalToken = :approvalToken, attempts = :attempts,
            lastError = :lastError, updatedAtMs = :nowMs
        WHERE id = :id
        """
    )
    suspend fun updateState(
        id: String,
        status: String,
        approvalToken: String?,
        attempts: Int,
        lastError: String,
        nowMs: Long
    )

    @Query("UPDATE offline_command_queue SET status = 'CANCELLED', approvalToken = NULL, updatedAtMs = :nowMs WHERE id = :id")
    suspend fun cancel(id: String, nowMs: Long)

    @Query("DELETE FROM offline_command_queue WHERE status IN ('SENT', 'CANCELLED') AND updatedAtMs < :olderThanMs")
    suspend fun pruneOld(olderThanMs: Long)

    @Query("DELETE FROM offline_command_queue")
    suspend fun clearAll()
}

object OfflineQueueMigration {
    /**
     * يبني Migration من أي إصدار حالي في MusaDatabase إلى الإصدار التالي دون فقد أي صف.
     * مرّر (currentVersion, currentVersion + 1) — هنا (3, 4): MusaDatabase الحقيقية v3.
     */
    fun createMigration(fromVersion: Int, toVersion: Int): Migration = object : Migration(fromVersion, toVersion) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `offline_command_queue` (
                    `id` TEXT NOT NULL,
                    `hostId` TEXT NOT NULL,
                    `sessionId` TEXT NOT NULL,
                    `commandType` TEXT NOT NULL,
                    `payloadJson` TEXT NOT NULL,
                    `idempotencyKey` TEXT NOT NULL,
                    `riskLevel` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `approvalToken` TEXT,
                    `attempts` INTEGER NOT NULL,
                    `lastError` TEXT NOT NULL,
                    `createdAtMs` INTEGER NOT NULL,
                    `updatedAtMs` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_offline_command_queue_hostId_status_createdAtMs` ON `offline_command_queue` (`hostId`, `status`, `createdAtMs`)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_offline_command_queue_idempotencyKey` ON `offline_command_queue` (`idempotencyKey`)"
            )
        }
    }
}
/** Concrete v3 -> v4 migration registered in AgentLedger (f3). */
val MIGRATION_3_4: Migration = OfflineQueueMigration.createMigration(3, 4)
