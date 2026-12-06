package com.musa.ai.memory

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Phase 2.1 — Room entities + DAOs for the three-tier memory and macros.
 *
 * Registered in MusaDatabase (version 2, now 3); since v3 the database
 * uses a proper Migration (MIGRATION_2_3) and NO destructive-migration
 * fallback — an upgrade with no migration path fails loudly instead of
 * dropping and recreating the tables.
 *
 * Room 2.8.5 rule (learned in Phase 2.0): @Query UPDATE/DELETE methods
 * must return Int, never Unit.
 */

// ---- Tier 1: working checklist (short-term task state) ----

@Entity(tableName = "checklist_items")
data class ChecklistItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: String,
    val subgoalText: String,
    /** PENDING | IN_PROGRESS | DONE | FAILED */
    val status: String,
    val orderIndex: Int,
    val updatedAtMs: Long
)

@Dao
interface ChecklistDao {

    @Insert
    suspend fun insert(item: ChecklistItemEntity): Long

    @Query("SELECT * FROM checklist_items WHERE runId = :runId ORDER BY orderIndex ASC")
    suspend fun getForRun(runId: String): List<ChecklistItemEntity>

    @Query("SELECT * FROM checklist_items ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<ChecklistItemEntity>

    @Query("DELETE FROM checklist_items WHERE runId = :runId")
    suspend fun deleteForRun(runId: String): Int

    @Query("UPDATE checklist_items SET status = :status, updatedAtMs = :updatedAtMs WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, updatedAtMs: Long): Int
}

// ---- Tier 2: tips / shortcuts (learned corrections) ----

@Entity(tableName = "tips")
data class TipEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Space-separated normalized keywords that trigger this tip. */
    val triggerKeywords: String,
    /** What the model did wrong (truncated). */
    val wrongBehavior: String,
    /** What it should do instead — this is what gets fed to the Planner. */
    val correctBehavior: String,
    val useCount: Int = 0,
    val createdAtMs: Long,
    val lastUsedMs: Long
)

@Dao
interface TipDao {

    @Insert
    suspend fun insert(tip: TipEntity): Long

    @Query("SELECT * FROM tips ORDER BY useCount DESC, lastUsedMs DESC")
    suspend fun getAll(): List<TipEntity>

    /** Idempotency: the same trigger + correction must not be stored twice. */
    @Query("SELECT * FROM tips WHERE triggerKeywords = :trigger AND correctBehavior = :correct LIMIT 1")
    suspend fun findDuplicate(trigger: String, correct: String): TipEntity?

    @Query("UPDATE tips SET useCount = :useCount, lastUsedMs = :lastUsedMs WHERE id = :id")
    suspend fun updateUse(id: Long, useCount: Int, lastUsedMs: Long): Int

    @Query("DELETE FROM tips WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}

// ---- Tier 3: archival vector memory (long-term recall) ----

@Entity(tableName = "archival_memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAtMs: Long,
    /** 128-dim hashed bag-of-words vector, comma-separated floats. */
    val vectorJson: String
)

@Dao
interface MemoryDao {

    @Insert
    suspend fun insert(memory: MemoryEntity): Long

    @Query("SELECT * FROM archival_memories ORDER BY createdAtMs DESC")
    suspend fun getAll(): List<MemoryEntity>

    @Query("SELECT COUNT(*) FROM archival_memories")
    suspend fun count(): Int

    @Query("DELETE FROM archival_memories WHERE createdAtMs < :beforeMs")
    suspend fun deleteOlderThan(beforeMs: Long): Int

    @Query("DELETE FROM archival_memories WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>): Int

    @Query("DELETE FROM archival_memories WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}

// ---- Macros: recorded runs, replayable through the Operator ----

@Entity(tableName = "macros")
data class MacroEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAtMs: Long,
    /**
     * Recorded steps, one per line: base64url(stepName) + ":" +
     * base64url(argsJson). Base64 keeps colons/newlines/quotes inside
     * the fields from breaking the format.
     */
    val stepsJson: String
)

@Dao
interface MacroDao {

    @Insert
    suspend fun insert(macro: MacroEntity): Long

    @Query("SELECT * FROM macros ORDER BY createdAtMs DESC")
    suspend fun getAll(): List<MacroEntity>

    @Query("SELECT * FROM macros WHERE id = :macroId LIMIT 1")
    suspend fun getById(macroId: Long): MacroEntity?

    @Query("DELETE FROM macros WHERE id = :id")
    suspend fun deleteById(id: Long): Int
}
