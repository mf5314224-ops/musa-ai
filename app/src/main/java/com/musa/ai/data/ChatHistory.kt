package com.musa.ai.data

import android.util.Log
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

/**
 * Fix 1 — durable conversation persistence (2026-12-06).
 *
 * Chat messages live in their OWN table, `chat_messages`, separate from
 * AgentLedger: the ledger tracks agent steps (heavy technical data —
 * idempotency keys, args JSON, attempts), while this table is the plain
 * conversation log the user sees. One row per message.
 *
 * Schema (Correction C — ChatGPT's exact v2 → v3 schema, 2026-12-06):
 * id is the UI ChatMessage id (ViewModel-assigned, NOT autoGenerate —
 * the ViewModel seeds its counter from [ChatMessageDao.getMaxId] at
 * launch, so ids can never collide after a restart; see Correction D).
 * `conversationId` groups one conversation; `source` is "ON_DEVICE" or
 * "CLOUD"; `isStreaming` marks a row whose generation was still running
 * (an app kill leaves it 1 — [ChatMessageDao.markInterruptedMessages]
 * clears it on the next launch and the UI shows the message as
 * incomplete, never silently dropped). `statsElapsedMs` / `statsChars`
 * are the generation stats, so a restored message keeps its stats line.
 * There is deliberately NO status / thinkingContent / modelId /
 * ledgerRunId column: thinking text is never persisted (Fix 9 rule —
 * no raw thinking text is logged), and the agent-run link lives only in
 * the message text itself.
 *
 * Persistence cadence (Refinement 3): the user message is saved
 * immediately; the assistant row is created with isStreaming = 1 before
 * streaming starts, its text updated at most every ~400 ms while
 * streaming, and marked isStreaming = 0 with stats at the end.
 *
 * Migration (Correction 2 + Verdict 3): v2 → v3 is a PROPER Room
 * Migration that only adds this table (+ index) and preserves every
 * existing row. The destructive-migration fallback is REMOVED — a
 * version jump with no migration path now fails loudly instead of
 * wiping memory/proof data. WARNING: this covers v2 → v3 only; if a v1
 * schema exists on any device, a 1 → 2 → 3 path is needed and is NOT
 * covered here (no v1 device is known — build52 shipped v2).
 */

/**
 * ChatGPT's exact entity (Correction C). The [MIGRATION_2_3] SQL below
 * must match this declaration EXACTLY (column names, types, constraints,
 * primary key, index) — Room validates the migration against it.
 */
@Entity(
    tableName = "chat_messages",
    indices = [Index(value = ["conversationId", "createdAtMs"])]
)
data class ChatMessageEntity(
    @PrimaryKey val id: Long,
    val conversationId: String,
    /** "USER" | "MODEL" */
    val role: String,
    val text: String,
    /** True while the reply is still streaming; cleared on completion. */
    val isStreaming: Boolean,
    /** "ON_DEVICE" | "CLOUD" — the channel that produced this message. */
    val source: String,
    /** Generation time (ms), once the reply completes; null before that. */
    val statsElapsedMs: Long?,
    /** Generated length (chars), once the reply completes; null before that. */
    val statsChars: Int?,
    val createdAtMs: Long
)

@Dao
interface ChatMessageDao {

    /** Upsert: one row per message id (re-insert replaces the old row). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: ChatMessageEntity)

    @Query(
        "SELECT * FROM chat_messages WHERE conversationId = :conversationId " +
            "ORDER BY createdAtMs ASC, id ASC"
    )
    fun observeMessages(conversationId: String): Flow<List<ChatMessageEntity>>

    /** Highest message id ever stored — seeds the ViewModel's id counter. */
    @Query("SELECT MAX(id) FROM chat_messages")
    suspend fun getMaxId(): Long?

    /** Rows left streaming by an app kill are no longer streaming. A row
     * whose text is still blank gets the failure notice instead of
     * staying a bare-empty completed row (build61 Python attempt). */
    @Query(
        "UPDATE chat_messages SET isStreaming = 0, " +
            "text = CASE WHEN TRIM(text) = '' THEN :fallback ELSE text END " +
            "WHERE isStreaming = 1 AND role = 'MODEL'"
    )
    suspend fun markInterruptedMessages(fallback: String): Int

    /** Conversation ids, newest first — drives restore + the drawer history. */
    @Query(
        "SELECT conversationId FROM chat_messages GROUP BY conversationId " +
            "ORDER BY MAX(createdAtMs) DESC"
    )
    suspend fun getConversationIds(): List<String>

    /** First user message per conversation — drawer titles. */
    @Query(
        "SELECT conversationId, text FROM chat_messages WHERE role = 'USER' " +
            "AND id IN (SELECT MIN(id) FROM chat_messages WHERE role = 'USER' GROUP BY conversationId)"
    )
    suspend fun getConversationTitles(): List<ConversationTitleRow>

    /** Throttled mid-stream text update (isStreaming stays 1). */
    @Query("UPDATE chat_messages SET text = :text WHERE id = :id")
    suspend fun updateText(id: Long, text: String): Int

    /** Final write: text + stats, streaming cleared. */
    @Query(
        "UPDATE chat_messages SET text = :text, isStreaming = 0, " +
            "statsElapsedMs = :statsElapsedMs, statsChars = :statsChars WHERE id = :id"
    )
    suspend fun complete(
        id: Long,
        text: String,
        statsElapsedMs: Long?,
        statsChars: Int?
    ): Int
}

/**
 * v2 → v3: add the chat_messages table (+ index). Existing data is
 * untouched. The SQL must match [ChatMessageEntity] EXACTLY — Room
 * stores Booleans as INTEGER NOT NULL, nullable Long/Int as INTEGER.
 */
data class ConversationTitleRow(val conversationId: String, val text: String)

val MIGRATION_2_3: Migration = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `chat_messages` (" +
                "`id` INTEGER NOT NULL, " +
                "`conversationId` TEXT NOT NULL, " +
                "`role` TEXT NOT NULL, " +
                "`text` TEXT NOT NULL, " +
                "`isStreaming` INTEGER NOT NULL, " +
                "`source` TEXT NOT NULL, " +
                "`statsElapsedMs` INTEGER, " +
                "`statsChars` INTEGER, " +
                "`createdAtMs` INTEGER NOT NULL, " +
                "PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS " +
                "`index_chat_messages_conversationId_createdAtMs` " +
                "ON `chat_messages` (`conversationId`, `createdAtMs`)"
        )
    }
}

/** Shown instead of an empty bubble when a generation produced no visible text. */
private const val FALLBACK_EMPTY_TEXT = "لم يصل رد واضح. جرّب إعادة المحاولة."

/** Thin store over [ChatMessageDao]; all calls are suspending and best-effort safe. */
class ChatHistoryStore(private val dao: ChatMessageDao) {

    constructor(ledger: AgentLedger) : this(ledger.chatMessageDao())

    /**
     * P0 fix (build61) — no path may persist an empty assistant message
     * as completed. Blank final text means the generation produced
     * nothing visible; the row shows the failure notice instead.
     * (Mid-stream updates are NOT guarded — blank is normal while the
     * parser is still buffering the head of the stream.)
     */
    private fun safeCompletedText(text: String): String {
        if (text.isNotBlank()) return text
        Log.w("MusaChat", "P0: blank assistant text replaced with fallback on completion")
        return FALLBACK_EMPTY_TEXT
    }

    /** The user message is saved immediately, as a finished row. */
    suspend fun saveUserMessage(
        id: Long,
        conversationId: String,
        text: String,
        source: String,
        timestamp: Long = System.currentTimeMillis()
    ) {
        dao.upsert(
            ChatMessageEntity(
                id = id,
                conversationId = conversationId,
                role = "USER",
                text = text,
                isStreaming = false,
                source = source,
                statsElapsedMs = null,
                statsChars = null,
                createdAtMs = timestamp
            )
        )
    }

    /** Created with isStreaming = 1 before streaming starts (text fills in later). */
    suspend fun startAssistantMessage(
        id: Long,
        conversationId: String,
        source: String,
        timestamp: Long = System.currentTimeMillis()
    ) {
        dao.upsert(
            ChatMessageEntity(
                id = id,
                conversationId = conversationId,
                role = "MODEL",
                text = "",
                isStreaming = true,
                source = source,
                statsElapsedMs = null,
                statsChars = null,
                createdAtMs = timestamp
            )
        )
    }

    /** Throttled mid-stream text update (status stays streaming). */
    suspend fun updateAssistantContent(id: Long, text: String) {
        dao.updateText(id, text)
    }

    /** Final write: text + stats, streaming cleared. */
    suspend fun completeAssistantMessage(
        id: Long,
        text: String,
        statsElapsedMs: Long? = null,
        statsChars: Int? = null
    ) {
        // P0 fix — a completed assistant row must NEVER be blank.
        dao.complete(id, safeCompletedText(text), statsElapsedMs, statsChars)
    }

    /** Insert an already-finished assistant message in one write (no streaming row first). */
    suspend fun saveAssistantCompleted(
        id: Long,
        conversationId: String,
        text: String,
        source: String,
        timestamp: Long = System.currentTimeMillis()
    ) {
        dao.upsert(
            ChatMessageEntity(
                id = id,
                conversationId = conversationId,
                role = "MODEL",
                // P0 fix — a completed assistant row must NEVER be blank.
                text = safeCompletedText(text),
                isStreaming = false,
                source = source,
                statsElapsedMs = null,
                statsChars = null,
                createdAtMs = timestamp
            )
        )
    }

    /** A failed generation keeps its error text, marked finished (not streaming). */
    suspend fun failAssistantMessage(id: Long, text: String) {
        // P0 fix — a completed assistant row must NEVER be blank.
        dao.complete(id, safeCompletedText(text), null, null)
    }

    /** Live conversation stream; the ViewModel loads it once at init. */
    fun observeMessages(conversationId: String): Flow<List<ChatMessageEntity>> =
        dao.observeMessages(conversationId)

    /** Highest message id ever stored — seeds the ViewModel's id counter (Correction D). */
    suspend fun getMaxId(): Long? = dao.getMaxId()

    /** Conversation ids, newest first — drives restore + the drawer history. */
    suspend fun getConversationIds(): List<String> = dao.getConversationIds()

    /** Drawer titles: first user message, trimmed to one short line. */
    suspend fun getConversationTitles(): Map<String, String> =
        dao.getConversationTitles().associate {
            it.conversationId to it.text.replace(Regex("\\s+"), " ").trim().take(48)
        }

    /** Mark rows left streaming by an app kill as finished (shown as incomplete). */
    suspend fun markInterruptedMessages() {
        dao.markInterruptedMessages(FALLBACK_EMPTY_TEXT)
    }
}
