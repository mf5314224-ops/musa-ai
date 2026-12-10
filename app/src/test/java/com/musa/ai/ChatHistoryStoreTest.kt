package com.musa.ai

import com.musa.ai.data.ChatHistoryStore
import com.musa.ai.data.ChatMessageDao
import com.musa.ai.data.ChatMessageEntity
import com.musa.ai.data.ConversationTitleRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * TEST_PLAN §3-د / §2-ح — chat history: save / restore messages and
 * interrupted-streaming messages.
 *
 * Tests the real store: [ChatHistoryStore] (data/ChatHistory.kt) over
 * the real [ChatMessageDao] interface, with an in-memory fake whose
 * methods mirror the DAO's SQL contracts (upsert-by-id, ordered
 * observe, interrupted-marking only on MODEL rows). Restore-after-
 * reopen against a real Room database is already covered by
 * MigrationTest (§2-ح row 1); this file covers the store logic itself.
 *
 * Runs under Robolectric (like ModelManagerResumeTest) because the
 * store calls android.util.Log.w when a completed assistant message
 * is blank (the P0 blank-completion guard) — plain-JVM unit tests
 * have no android.util.Log implementation.
 */
@RunWith(RobolectricTestRunner::class)
class ChatHistoryStoreTest {

    /** Shown instead of an empty bubble (FALLBACK_EMPTY_TEXT in ChatHistory.kt). */
    private val fallbackText = "لم يصل رد واضح. جرّب إعادة المحاولة."

    /**
     * In-memory ChatMessageDao. Each method mirrors the @Query in
     * ChatHistory.kt: upsert replaces by id, observe is ordered by
     * (createdAtMs, id), markInterruptedMessages touches MODEL rows
     * left streaming only and substitutes the fallback for blank text.
     */
    private class FakeChatMessageDao : ChatMessageDao {
        private val rows = LinkedHashMap<Long, ChatMessageEntity>()
        private val flow = MutableStateFlow<List<ChatMessageEntity>>(emptyList())

        private fun publish() {
            flow.value = rows.values.toList()
        }

        override suspend fun upsert(message: ChatMessageEntity) {
            rows[message.id] = message
            publish()
        }

        override fun observeMessages(conversationId: String): Flow<List<ChatMessageEntity>> =
            flow.map { all ->
                all.filter { it.conversationId == conversationId }
                    .sortedWith(compareBy({ it.createdAtMs }, { it.id }))
            }

        override suspend fun getMaxId(): Long? = rows.keys.maxOrNull()

        override suspend fun markInterruptedMessages(fallback: String): Int {
            var changed = 0
            for ((id, row) in rows) {
                if (row.isStreaming && row.role == "MODEL") {
                    rows[id] = row.copy(
                        isStreaming = false,
                        text = if (row.text.isBlank()) fallback else row.text
                    )
                    changed++
                }
            }
            if (changed > 0) publish()
            return changed
        }

        override suspend fun getConversationIds(): List<String> =
            rows.values.groupBy { it.conversationId }
                .entries.sortedByDescending { (_, rs) -> rs.maxOf { it.createdAtMs } }
                .map { it.key }

        override suspend fun getConversationTitles(): List<ConversationTitleRow> =
            rows.values.filter { it.role == "USER" }
                .groupBy { it.conversationId }
                .values.map { rs ->
                    val first = rs.minBy { it.id }
                    ConversationTitleRow(first.conversationId, first.text)
                }

        override suspend fun updateText(id: Long, text: String): Int {
            val row = rows[id] ?: return 0
            rows[id] = row.copy(text = text)
            publish()
            return 1
        }

        override suspend fun complete(
            id: Long,
            text: String,
            statsElapsedMs: Long?,
            statsChars: Int?
        ): Int {
            val row = rows[id] ?: return 0
            rows[id] = row.copy(
                text = text,
                isStreaming = false,
                statsElapsedMs = statsElapsedMs,
                statsChars = statsChars
            )
            publish()
            return 1
        }
    }

    private fun store(dao: ChatMessageDao = FakeChatMessageDao()): ChatHistoryStore =
        ChatHistoryStore(dao)

    private suspend fun messages(store: ChatHistoryStore, conv: String) =
        store.observeMessages(conv).first()

    // ---- Save / restore ----

    @Test
    fun saveUserMessage_thenRestoreReturnsIt() = runBlocking {
        val history = store()
        history.saveUserMessage(1L, "conv-1", "احسب 15% من 850", "ON_DEVICE", 1000L)
        val restored = messages(history, "conv-1")
        assertEquals(1, restored.size)
        assertEquals("USER", restored[0].role)
        assertEquals("احسب 15% من 850", restored[0].text)
        assertFalse(restored[0].isStreaming)
        assertEquals("ON_DEVICE", restored[0].source)
        assertNull(restored[0].statsElapsedMs)
    }

    @Test
    fun saveAndRestore_fullTurnInOrderWithStats() = runBlocking {
        val history = store()
        history.saveUserMessage(1L, "conv-1", "ما هي عاصمة مصر؟", "ON_DEVICE", 1000L)
        history.startAssistantMessage(2L, "conv-1", "ON_DEVICE", 1100L)
        history.updateAssistantContent(2L, "القاهرة هي عاصمة مصر.")
        history.completeAssistantMessage(2L, "القاهرة هي عاصمة مصر.", 1240L, 18)
        val restored = messages(history, "conv-1")
        assertEquals(2, restored.size)
        assertEquals("USER", restored[0].role)
        assertEquals("MODEL", restored[1].role)
        assertEquals("القاهرة هي عاصمة مصر.", restored[1].text)
        assertFalse(restored[1].isStreaming)
        assertEquals(1240L, restored[1].statsElapsedMs)
        assertEquals(18, restored[1].statsChars)
    }

    @Test
    fun restore_isScopedToOneConversation() = runBlocking {
        val history = store()
        history.saveUserMessage(1L, "conv-1", "رسالة أولى", "ON_DEVICE", 1000L)
        history.saveUserMessage(2L, "conv-2", "رسالة ثانية", "CLOUD", 2000L)
        assertEquals(1, messages(history, "conv-1").size)
        assertEquals("رسالة أولى", messages(history, "conv-1")[0].text)
        assertEquals(1, messages(history, "conv-2").size)
        assertEquals("CLOUD", messages(history, "conv-2")[0].source)
        assertTrue(messages(history, "conv-unknown").isEmpty())
    }

    @Test
    fun saveAssistantCompleted_insertsFinishedRowInOneWrite() = runBlocking {
        val history = store()
        // Cloud replies never stream: one finished write, no streaming row.
        history.saveAssistantCompleted(1L, "conv-1", "رد سحابي كامل.", "CLOUD", 1000L)
        val restored = messages(history, "conv-1")
        assertEquals(1, restored.size)
        assertEquals("MODEL", restored[0].role)
        assertFalse(restored[0].isStreaming)
        assertEquals("CLOUD", restored[0].source)
    }

    @Test
    fun upsert_sameIdReplacesRow() = runBlocking {
        val history = store()
        history.saveUserMessage(1L, "conv-1", "نص قديم", "ON_DEVICE", 1000L)
        history.saveUserMessage(1L, "conv-1", "نص جديد", "ON_DEVICE", 1000L)
        val restored = messages(history, "conv-1")
        assertEquals(1, restored.size)
        assertEquals("نص جديد", restored[0].text)
    }

    @Test
    fun getMaxId_seedsViewModelCounter() = runBlocking {
        val history = store()
        assertNull(history.getMaxId())
        history.saveUserMessage(5L, "conv-1", "أ", "ON_DEVICE", 1000L)
        history.saveUserMessage(9L, "conv-1", "ب", "ON_DEVICE", 2000L)
        assertEquals(9L, history.getMaxId())
    }

    @Test
    fun getConversationIds_newestFirst() = runBlocking {
        val history = store()
        history.saveUserMessage(1L, "conv-old", "قديمة", "ON_DEVICE", 1000L)
        history.saveUserMessage(2L, "conv-new", "حديثة", "ON_DEVICE", 5000L)
        history.saveUserMessage(3L, "conv-old", "قديمة مجدداً", "ON_DEVICE", 3000L)
        assertEquals(listOf("conv-new", "conv-old"), history.getConversationIds())
    }

    // ---- Streaming lifecycle ----

    @Test
    fun startAssistantMessage_createsEmptyStreamingRow() = runBlocking {
        val history = store()
        history.startAssistantMessage(1L, "conv-1", "ON_DEVICE", 1000L)
        val restored = messages(history, "conv-1")
        assertEquals(1, restored.size)
        assertEquals("", restored[0].text)
        assertTrue(restored[0].isStreaming)
        assertEquals("MODEL", restored[0].role)
    }

    @Test
    fun updateAssistantContent_keepsRowStreaming() = runBlocking {
        val history = store()
        history.startAssistantMessage(1L, "conv-1", "ON_DEVICE", 1000L)
        history.updateAssistantContent(1L, "القاهرة")
        history.updateAssistantContent(1L, "القاهرة هي عاصمة مصر.")
        val restored = messages(history, "conv-1")
        assertEquals("القاهرة هي عاصمة مصر.", restored[0].text)
        assertTrue(restored[0].isStreaming)
        assertNull(restored[0].statsElapsedMs)
    }

    // ---- Interrupted streaming (§2-ح row 3) ----

    @Test
    fun markInterrupted_streamingRowWithPartialText_isKeptFinished() = runBlocking {
        val history = store()
        history.saveUserMessage(1L, "conv-1", "سؤال", "ON_DEVICE", 1000L)
        history.startAssistantMessage(2L, "conv-1", "ON_DEVICE", 1100L)
        history.updateAssistantContent(2L, "إجابة متقطعة")
        history.markInterruptedMessages()
        val restored = messages(history, "conv-1")
        assertEquals("إجابة متقطعة", restored[1].text)
        assertFalse(restored[1].isStreaming)
        assertEquals("سؤال", restored[0].text)
    }

    @Test
    fun markInterrupted_blankStreamingRow_getsFallbackText() = runBlocking {
        val history = store()
        history.startAssistantMessage(1L, "conv-1", "ON_DEVICE", 1000L)
        history.markInterruptedMessages()
        val restored = messages(history, "conv-1")
        assertEquals(fallbackText, restored[0].text)
        assertFalse(restored[0].isStreaming)
    }

    @Test
    fun markInterrupted_doesNotTouchCompletedRows() = runBlocking {
        val history = store()
        history.saveAssistantCompleted(1L, "conv-1", "رد مكتمل.", "ON_DEVICE", 1000L)
        history.markInterruptedMessages()
        val restored = messages(history, "conv-1")
        assertEquals("رد مكتمل.", restored[0].text)
        assertFalse(restored[0].isStreaming)
    }

    // ---- P0: a completed assistant message is never blank ----

    @Test
    fun completeAssistantMessage_blankText_getsFallbackText() = runBlocking {
        val history = store()
        history.startAssistantMessage(1L, "conv-1", "ON_DEVICE", 1000L)
        history.completeAssistantMessage(1L, "   ", 500L, 0)
        val restored = messages(history, "conv-1")
        assertEquals(fallbackText, restored[0].text)
        assertFalse(restored[0].isStreaming)
        assertEquals(500L, restored[0].statsElapsedMs)
    }

    @Test
    fun saveAssistantCompleted_blankText_getsFallbackText() = runBlocking {
        val history = store()
        history.saveAssistantCompleted(1L, "conv-1", "", "CLOUD", 1000L)
        assertEquals(fallbackText, messages(history, "conv-1")[0].text)
    }

    @Test
    fun failAssistantMessage_keepsErrorTextAndMarksFinished() = runBlocking {
        val history = store()
        history.startAssistantMessage(1L, "conv-1", "ON_DEVICE", 1000L)
        history.failAssistantMessage(1L, "تعذّر توليد الرد.")
        val restored = messages(history, "conv-1")
        assertEquals("تعذّر توليد الرد.", restored[0].text)
        assertFalse(restored[0].isStreaming)
        assertNull(restored[0].statsElapsedMs)
    }

    @Test
    fun failAssistantMessage_blankText_getsFallbackText() = runBlocking {
        val history = store()
        history.startAssistantMessage(1L, "conv-1", "ON_DEVICE", 1000L)
        history.failAssistantMessage(1L, "")
        assertEquals(fallbackText, messages(history, "conv-1")[0].text)
    }
}
