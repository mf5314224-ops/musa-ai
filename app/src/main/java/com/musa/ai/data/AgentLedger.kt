package com.musa.ai.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import java.security.MessageDigest
import java.util.UUID

/**
 * Durable execution ledger (LangGraph durability patterns, hand-built in
 * Kotlin — no Kotlin-native LangGraph exists).
 *
 * Rules enforced here:
 *  1. Checkpoint after EVERY step, not just at the end.
 *  2. Every side-effecting step gets a deterministic idempotency key
 *     `runId:stepName:argsHash` (SHA-256, first 16 hex chars — the same
 *     16-char convention as the phone-side reliability core).
 *  3. The intent is recorded BEFORE the call, the result AFTER it, so a
 *     resumed run skips completed steps instead of repeating them.
 *  4. Retries without idempotency = duplicated side effects — the ledger
 *     is what makes retries safe.
 */

@Entity(tableName = "agent_runs")
data class AgentRunEntity(
    @PrimaryKey val runId: String,
    val goal: String,
    val status: String, // RUNNING | DONE | FAILED
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "agent_steps")
data class AgentStepEntity(
    /** Idempotency key — the primary key, so a duplicate intent is ignored. */
    @PrimaryKey val idempotencyKey: String,
    val runId: String,
    val stepIndex: Int,
    val stepName: String,
    val argsJson: String,
    val status: String, // RUNNING | DONE | FAILED
    val resultJson: String?,
    val attempt: Int,
    val startedAtMs: Long,
    val finishedAtMs: Long?
)

@Dao
interface AgentLedgerDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRun(run: AgentRunEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertStep(step: AgentStepEntity): Long

    @Query("SELECT * FROM agent_steps WHERE idempotencyKey = :key LIMIT 1")
    suspend fun getStepByKey(key: String): AgentStepEntity?

    @Query("SELECT * FROM agent_steps WHERE runId = :runId ORDER BY stepIndex ASC")
    suspend fun getStepsForRun(runId: String): List<AgentStepEntity>

    @Query("SELECT idempotencyKey FROM agent_steps WHERE runId = :runId AND status = 'DONE'")
    suspend fun getDoneStepKeys(runId: String): List<String>

    @Query("UPDATE agent_steps SET status = :status, resultJson = :result, finishedAtMs = :finishedAtMs WHERE idempotencyKey = :key")
    suspend fun updateStepResult(key: String, status: String, result: String, finishedAtMs: Long): Int

    @Query("UPDATE agent_runs SET status = :status, updatedAtMs = :updatedAtMs WHERE runId = :runId")
    suspend fun updateRunStatus(runId: String, status: String, updatedAtMs: Long): Int

    @Query("SELECT * FROM agent_runs WHERE runId = :runId LIMIT 1")
    suspend fun getRun(runId: String): AgentRunEntity?

    @Query("SELECT * FROM agent_runs WHERE status = 'RUNNING' ORDER BY createdAtMs DESC")
    suspend fun getIncompleteRuns(): List<AgentRunEntity>

    @Query("DELETE FROM agent_steps WHERE runId IN (SELECT runId FROM agent_runs WHERE createdAtMs < :beforeMs)")
    suspend fun deleteStepsBefore(beforeMs: Long): Int

    @Query("DELETE FROM agent_runs WHERE createdAtMs < :beforeMs")
    suspend fun deleteRunsBefore(beforeMs: Long): Int
}

@Database(
    entities = [AgentRunEntity::class, AgentStepEntity::class],
    version = 1,
    exportSchema = false
)
abstract class MusaDatabase : RoomDatabase() {
    abstract fun agentLedgerDao(): AgentLedgerDao
}

/** Result of recording an intent: the key, and whether it was already done. */
data class IntentRecord(val key: String, val alreadyDone: Boolean)

/**
 * Application-scoped wrapper around the Room ledger. All functions are
 * suspending and safe to call from any coroutine scope.
 */
class AgentLedger(context: Context) {

    private val db: MusaDatabase = Room.databaseBuilder(
        context.applicationContext,
        MusaDatabase::class.java,
        "musa_agent.db"
    )
        // v2.0: the ledger is operational state, not user content — a
        // destructive migration on schema change is acceptable for now.
        .fallbackToDestructiveMigration()
        .build()

    private val dao: AgentLedgerDao = db.agentLedgerDao()

    /** Start a run and return its id. */
    suspend fun beginRun(goal: String): String {
        val runId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        dao.insertRun(
            AgentRunEntity(
                runId = runId,
                goal = goal,
                status = "RUNNING",
                createdAtMs = now,
                updatedAtMs = now
            )
        )
        return runId
    }

    /**
     * Record the intent BEFORE executing the step. When the same
     * idempotency key already exists with status DONE, [IntentRecord.alreadyDone]
     * is true and the caller must skip the step.
     */
    suspend fun recordIntent(
        runId: String,
        stepIndex: Int,
        stepName: String,
        argsJson: String
    ): IntentRecord {
        val key = makeIdempotencyKey(runId, stepName, argsJson)
        val existing = dao.getStepByKey(key)
        if (existing != null && existing.status == "DONE") {
            return IntentRecord(key, alreadyDone = true)
        }
        dao.insertStep(
            AgentStepEntity(
                idempotencyKey = key,
                runId = runId,
                stepIndex = stepIndex,
                stepName = stepName,
                argsJson = argsJson,
                status = "RUNNING",
                resultJson = null,
                attempt = (existing?.attempt ?: 0) + 1,
                startedAtMs = System.currentTimeMillis(),
                finishedAtMs = null
            )
        )
        return IntentRecord(key, alreadyDone = false)
    }

    /** Record the result AFTER a successful step. */
    suspend fun recordResult(key: String, resultJson: String) {
        dao.updateStepResult(key, "DONE", resultJson, System.currentTimeMillis())
    }

    /** Record a failed step (kept for the audit trail, never retried blindly). */
    suspend fun recordFailure(key: String, error: String) {
        dao.updateStepResult(key, "FAILED", error, System.currentTimeMillis())
    }

    /** Idempotency keys of completed steps in a run — used on resume. */
    suspend fun completedStepKeys(runId: String): Set<String> =
        dao.getDoneStepKeys(runId).toSet()

    suspend fun getStepsForRun(runId: String): List<AgentStepEntity> = dao.getStepsForRun(runId)

    suspend fun getIncompleteRuns(): List<AgentRunEntity> = dao.getIncompleteRuns()

    suspend fun updateRunStatus(runId: String, status: String) {
        dao.updateRunStatus(runId, status, System.currentTimeMillis())
    }

    /** Drop ledger rows older than [olderThanMs] (housekeeping, keeps the DB small). */
    suspend fun pruneOlderThan(olderThanMs: Long) {
        dao.deleteStepsBefore(olderThanMs)
        dao.deleteRunsBefore(olderThanMs)
    }

    companion object {
        /**
         * Deterministic idempotency key: SHA-256 of "runId|stepName|argsJson",
         * first 16 hex chars — the same convention as the phone-side
         * reliability core (`muse_reliability.py`).
         */
        fun makeIdempotencyKey(runId: String, stepName: String, argsJson: String): String {
            val canonical = "$runId|$stepName|$argsJson"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(16)
        }
    }
}
