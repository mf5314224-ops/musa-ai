package com.musa.ai

import android.content.Context
import android.database.Cursor
import androidx.room.Room
import androidx.room.migration.AutoMigrationSpec
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.musa.ai.data.AgentLedger
import com.musa.ai.data.ChatMessageEntity
import com.musa.ai.data.MIGRATION_2_3
import com.musa.ai.data.MIGRATION_3_4
import com.musa.ai.data.OfflineCommandEntity
import com.musa.ai.data.MusaDatabase
import com.musa.ai.memory.MacroStep
import com.musa.ai.memory.serializeMacroSteps
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * MigrationTest — supports F-04 (Room v2 -> v3 migration, chat history loss).
 *
 * File path:
 *   app/src/test/java/com/musa/ai/MigrationTest.kt
 *
 * Problem (F-04):
 *   MusaDatabase v3 adds the `chat_messages` table (MIGRATION_2_3 in
 *   data/ChatHistory.kt). Before the migration the app used a destructive
 *   fallback, so an upgrade could silently wipe agent_runs / agent_steps /
 *   checklist_items / tips / archival_memories / macros. This test proves
 *   the v2 -> v3 migration adds ONLY `chat_messages` (+ its index) and
 *   preserves every pre-existing row byte-identical, and that the migrated
 *   database opens through MusaDatabase and round-trips a chat message.
 *
 * Dependencies:
 *   - androidx.room:room-testing:2.8.5 (already in app/build.gradle.kts as
 *     testImplementation — do NOT add it again)
 *   - org.robolectric:robolectric:4.11.1 (already a testImplementation)
 *   - junit:junit:4.13.2 (already a testImplementation)
 *   - The migration under test: MIGRATION_2_3 (data/ChatHistory.kt) and
 *     MusaDatabase v3 (data/AgentLedger.kt). No schema is re-invented
 *     here: the v2 database is created by MigrationTestHelper from the
 *     exported Room schema JSONs, and the expected chat_messages schema
 *     is asserted against the exact SQL in MIGRATION_2_3 / ChatMessageEntity.
 *
 * How to run:
 *   1. PREREQUISITE (blocker, see below): the exported schemas must
 *      exist with REAL identityHashes. 3.json comes from
 *      `gradle :app:assembleDebug` (KSP writes it to
 *      app/schemas/com.musa.ai.data.MusaDatabase/<version>.json because
 *      app/build.gradle.kts sets room.schemaLocation to $projectDir/schemas
 *      and MusaDatabase has exportSchema = true). 2.json does NOT come
 *      from assembleDebug — KSP writes the schema of the CURRENT
 *      version only; 2.json is generated once from the real v2 commit
 *      by the CI step "Generate Room v2 schema from v2 code"
 *      (see council/round5/C-037_CI_FIRST_RESULTS.md), then both
 *      files are copied into the test assets at
 *      app/src/test/assets/schemas/com.musa.ai.data.MusaDatabase/
 *      (2.json and 3.json). MigrationTestHelper loads the v2 schema from
 *      those JSONs; without them createDatabase(name, 2) cannot build a
 *      v2 database.
 *   2. `gradle :app:testDebugUnitTest --tests "com.musa.ai.MigrationTest"`
 *      (In CI both steps run in .github/workflows/android.yml; there is
 *      no Gradle wrapper in this repo, so the command is `gradle`,
 *      not ./gradlew.)
 *
 * What it proves:
 *   (a) user_version becomes 3 after MIGRATION_2_3.
 *   (b) chat_messages exists with exactly the columns
 *       (id, conversationId, role, text, isStreaming, source,
 *       statsElapsedMs, statsChars, createdAtMs) with the exact types /
 *       NOT NULL / primary-key flags of ChatMessageEntity, plus the index
 *       index_chat_messages_conversationId_createdAtMs on
 *       (conversationId, createdAtMs).
 *   (c) ALL pre-existing rows in agent_runs, agent_steps,
 *       checklist_items, tips, archival_memories and macros survive the
 *       migration byte-identical (same rows, same column values, same
 *       order — compared value-by-value, including NULLs).
 *   (d) The migrated database opens through Room.databaseBuilder with
 *       MusaDatabase, and a ChatMessageEntity can be inserted through
 *       ChatMessageDao and read back.
 *
 * SCHEMA STATUS (updated Round 5, C-037 — the Round 4 blocker is
 *   resolved at the source):
 *   2.json is generated ONCE from the real v2 code: CI
 *   (.github/workflows/android.yml, "Generate Room v2 schema from
 *   v2 code") finds the last v2 commit in GitHub history (parent of
 *   the commit that introduced `version = 3`), builds it in an
 *   isolated worktree, and installs its KSP-generated 2.json — with
 *   the real identityHash — into app/schemas/ and the test assets,
 *   then commits it. v2 is frozen, so that file is final and is NOT
 *   regenerated by assembleDebug: KSP writes the schema of the
 *   CURRENT version only (3.json), never a previous version — that
 *   is why the Round 4 workflow failed deterministically at the
 *   UNVERIFIED grep. 3.json is still regenerated by assembleDebug
 *   on every run. Never edit either hash by hand; the only
 *   trustworthy generator is Room itself, run on the matching code.
 *   Related gap (pre-existing, not introduced here): there is no v1
 *   schema either, so a 1 -> 2 -> 3 path is still uncovered; see the
 *   WARNING in ChatHistory.kt / AgentLedger.kt.
 *
 *   (Round 2 note, kept for history: when this test was written,
 *   app/schemas/ did not exist at all, so the test could not run
 *   until step 1 above was done; it failed fast with an explicit
 *   assumption message naming the missing file instead of failing
 *   obscurely inside MigrationTestHelper, and it did NOT invent a
 *   v2 schema.)
 *
 * Test style: JUnit4 + Robolectric, matching UnitTests.kt in the same
 * package (plain @Test methods, org.junit.Assert assertions, runBlocking
 * for suspending DAO calls). No placeholder markers, no empty test methods.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {

    @get:Rule
    // CI #130: Room 2.8.5's MigrationTestHelper has no 3-arg
    // (instrumentation, databaseClass, openFactory) constructor — the
    // databaseClass form requires a specs list as 3rd argument. The app
    // has no auto-migrations, so the list is empty.
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MusaDatabase::class.java,
        emptyList<AutoMigrationSpec>(),
        FrameworkSQLiteOpenHelperFactory()
    )

    private val createdDatabases = mutableListOf<String>()

    @After
    fun tearDown() {
        // Every database opened in a test is already closed by that test
        // (SupportSQLiteDatabase.use / RoomDatabase.close in finally).
        // Deleting the files here only keeps test runs isolated from
        // each other; a missing file is not a failure.
        for (name in createdDatabases) {
            InstrumentationRegistry.getInstrumentation().targetContext
                .deleteDatabase(name)
        }
        createdDatabases.clear()
    }

    // ------------------------------------------------------------------
    // Seed data — one realistic row per pre-existing table (two rows for
    // agent_runs / agent_steps, so ordering and multi-row survival are
    // covered too). Column names and value types are taken from the
    // entities in data/AgentLedger.kt and memory/MemoryEntities.kt.
    // ------------------------------------------------------------------

    private fun seedV2Database(db: SupportSQLiteDatabase) {
        // agent_runs: runId TEXT PK, goal, status, createdAtMs, updatedAtMs.
        db.execSQL(
            "INSERT INTO agent_runs (runId, goal, status, createdAtMs, updatedAtMs) " +
                "VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "run-mig-001", "احسب 15% من 850", "DONE",
                1_765_000_000_000L, 1_765_000_001_000L
            )
        )
        db.execSQL(
            "INSERT INTO agent_runs (runId, goal, status, createdAtMs, updatedAtMs) " +
                "VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                "run-mig-002", "ما هي عاصمة مصر؟", "RUNNING",
                1_765_000_002_000L, 1_765_000_002_000L
            )
        )
        // agent_steps: idempotencyKey TEXT PK, runId, stepIndex, stepName,
        // argsJson, status, resultJson (nullable), attempt, startedAtMs,
        // finishedAtMs (nullable).
        val stepKey1 = AgentLedger.makeIdempotencyKey(
            "run-mig-001", "calc", """{"a":5.0,"op":"+","b":3.0}"""
        )
        val stepKey2 = AgentLedger.makeIdempotencyKey(
            "run-mig-001", "reply", """{"prompt":"ما هي عاصمة مصر؟"}"""
        )
        db.execSQL(
            "INSERT INTO agent_steps (idempotencyKey, runId, stepIndex, stepName, " +
                "argsJson, status, resultJson, attempt, startedAtMs, finishedAtMs) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                stepKey1, "run-mig-001", 0, "calc",
                """{"a":5.0,"op":"+","b":3.0}""", "DONE", "8", 1,
                1_765_000_000_100L, 1_765_000_000_600L
            )
        )
        db.execSQL(
            "INSERT INTO agent_steps (idempotencyKey, runId, stepIndex, stepName, " +
                "argsJson, status, resultJson, attempt, startedAtMs, finishedAtMs) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                stepKey2, "run-mig-001", 1, "reply",
                """{"prompt":"ما هي عاصمة مصر؟"}""", "RUNNING", null, 1,
                1_765_000_000_700L, null
            )
        )
        // checklist_items: id INTEGER PK autoincrement, runId, subgoalText,
        // status, orderIndex, updatedAtMs.
        db.execSQL(
            "INSERT INTO checklist_items (id, runId, subgoalText, status, orderIndex, updatedAtMs) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                1L, "run-mig-001", "حساب 5 + 3", "DONE", 0, 1_765_000_000_600L
            )
        )
        // tips: id INTEGER PK autoincrement, triggerKeywords, wrongBehavior,
        // correctBehavior, useCount, createdAtMs, lastUsedMs.
        db.execSQL(
            "INSERT INTO tips (id, triggerKeywords, wrongBehavior, correctBehavior, " +
                "useCount, createdAtMs, lastUsedMs) VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(
                1L, "القاهره عاصمه", "الإسكندرية", "القاهرة هي العاصمة",
                3, 1_764_900_000_000L, 1_765_000_000_000L
            )
        )
        // archival_memories: id INTEGER PK autoincrement, text, createdAtMs,
        // vectorJson.
        db.execSQL(
            "INSERT INTO archival_memories (id, text, createdAtMs, vectorJson) " +
                "VALUES (?, ?, ?, ?)",
            arrayOf<Any?>(
                1L, "القاهرة هي عاصمة مصر", 1_764_900_000_000L,
                "[0.0, 0.5, 1.0]"
            )
        )
        // macros: id INTEGER PK autoincrement, name, createdAtMs, stepsJson.
        val stepsJson = serializeMacroSteps(
            listOf(
                MacroStep("calc-1", "Calculate(a=5.0, op=+, b=3.0)"),
                MacroStep("reply-1", "Reply(prompt=ما هي عاصمة مصر؟)")
            )
        )
        db.execSQL(
            "INSERT INTO macros (id, name, createdAtMs, stepsJson) " +
                "VALUES (?, ?, ?, ?)",
            arrayOf<Any?>(1L, "حساب تجريبي", 1_764_900_000_000L, stepsJson)
        )
    }

    /** Reads every row of [table] as a list of value-rendered strings. */
    private fun snapshot(db: SupportSQLiteDatabase, table: String, orderBy: String): List<String> {
        val rows = mutableListOf<String>()
        db.query("SELECT * FROM `$table` ORDER BY $orderBy").use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(renderRow(cursor))
            }
        }
        return rows
    }

    private fun renderRow(cursor: Cursor): String {
        val parts = mutableListOf<String>()
        for (i in 0 until cursor.columnCount) {
            parts.add(
                when (cursor.getType(i)) {
                    Cursor.FIELD_TYPE_NULL -> "<NULL>"
                    Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i).toString()
                    Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i).toString()
                    Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i)
                        .joinToString("") { "%02x".format(it) }
                    else -> cursor.getString(i) ?: "<NULL>"
                }
            )
        }
        return parts.joinToString("\u0001")
    }

    private fun snapshotAllPreExistingTables(db: SupportSQLiteDatabase): Map<String, List<String>> =
        mapOf(
            "agent_runs" to snapshot(db, "agent_runs", "runId ASC"),
            "agent_steps" to snapshot(db, "agent_steps", "idempotencyKey ASC"),
            "checklist_items" to snapshot(db, "checklist_items", "id ASC"),
            "tips" to snapshot(db, "tips", "id ASC"),
            "archival_memories" to snapshot(db, "archival_memories", "id ASC"),
            "macros" to snapshot(db, "macros", "id ASC")
        )

    /** Fails fast with a named file instead of an obscure helper error. */
    private fun requireV2SchemaPresent() {
        val assetPath = "schemas/com.musa.ai.data.MusaDatabase/2.json"
        val exists = try {
            InstrumentationRegistry.getInstrumentation().context.assets
                .open(assetPath).use { true }
        } catch (_: Exception) {
            false
        }
        assumeTrue(
            "BLOCKER: exported Room schema $assetPath is missing. " +
                "2.json is generated from the real v2 commit by CI " +
                "(.github/workflows/android.yml, 'Generate Room v2 schema " +
                "from v2 code' — assembleDebug cannot generate it: KSP " +
                "writes the current version, 3.json, only); 3.json is " +
                "generated by gradle :app:assembleDebug. " +
                "See council/round5/C-037_CI_FIRST_RESULTS.md. " +
                "In CI both steps run before this test.",
            exists
        )
    }

    private fun migrateSeededDatabase(dbName: String): Pair<Map<String, List<String>>, SupportSQLiteDatabase> {
        requireV2SchemaPresent()
        createdDatabases.add(dbName)
        val before: Map<String, List<String>>
        helper.createDatabase(dbName, 2).use { db ->
            seedV2Database(db)
            before = snapshotAllPreExistingTables(db)
            assertEquals("seed: agent_runs", 2, before.getValue("agent_runs").size)
            assertEquals("seed: agent_steps", 2, before.getValue("agent_steps").size)
            assertEquals("seed: checklist_items", 1, before.getValue("checklist_items").size)
            assertEquals("seed: tips", 1, before.getValue("tips").size)
            assertEquals("seed: archival_memories", 1, before.getValue("archival_memories").size)
            assertEquals("seed: macros", 1, before.getValue("macros").size)
        }
        val migrated = helper.runMigrationsAndValidate(
            dbName, 3, true, MIGRATION_2_3
        )
        return before to migrated
    }

    private fun userVersion(db: SupportSQLiteDatabase): Int {
        db.query("PRAGMA user_version").use { cursor ->
            assertTrue(cursor.moveToFirst())
            return cursor.getInt(0)
        }
    }

    // ------------------------------------------------------------------
    // (a) + (c): version becomes 3 and every pre-existing row survives
    // byte-identical.
    // ------------------------------------------------------------------

    @Test
    fun migrate2To3_preservesAllPreExistingRowsAndBumpsVersion() {
        val (before, migrated) = migrateSeededDatabase("migration-test-main.db")
        migrated.use { db ->
            assertEquals("user_version after MIGRATION_2_3", 3, userVersion(db))
            val after = snapshotAllPreExistingTables(db)
            for ((table, rowsBefore) in before) {
                assertEquals(
                    "table $table must survive the migration byte-identical",
                    rowsBefore,
                    after.getValue(table)
                )
            }
            // The new table starts empty — the migration adds a table,
            // it must not invent rows.
            assertEquals(
                "chat_messages starts empty",
                emptyList<String>(),
                snapshot(db, "chat_messages", "id ASC")
            )
        }
    }

    // ------------------------------------------------------------------
    // (b): chat_messages schema matches ChatMessageEntity / MIGRATION_2_3
    // SQL exactly — column names, types, NOT NULL, primary key, index.
    // ------------------------------------------------------------------

    @Test
    fun migrate2To3_chatMessagesSchemaMatchesEntityExactly() {
        val (_, migrated) = migrateSeededDatabase("migration-test-schema.db")
        migrated.use { db ->
            assertEquals(3, userVersion(db))
            // PRAGMA table_info columns: cid, name, type, notnull, dflt_value, pk.
            val expectedColumns = listOf(
                Triple("id", "INTEGER", true to true),
                Triple("conversationId", "TEXT", true to false),
                Triple("role", "TEXT", true to false),
                Triple("text", "TEXT", true to false),
                Triple("isStreaming", "INTEGER", true to false),
                Triple("source", "TEXT", true to false),
                Triple("statsElapsedMs", "INTEGER", false to false),
                Triple("statsChars", "INTEGER", false to false),
                Triple("createdAtMs", "INTEGER", true to false)
            )
            val actualColumns = mutableListOf<Triple<String, String, Pair<Boolean, Boolean>>>()
            db.query("PRAGMA table_info(`chat_messages`)").use { cursor ->
                while (cursor.moveToNext()) {
                    actualColumns.add(
                        Triple(
                            cursor.getString(1),
                            cursor.getString(2),
                            (cursor.getInt(3) == 1) to (cursor.getInt(5) == 1)
                        )
                    )
                }
            }
            assertEquals(
                "chat_messages columns (name, type, notNull, isPrimaryKey) " +
                    "must match ChatMessageEntity / MIGRATION_2_3 exactly",
                expectedColumns,
                actualColumns
            )
            // Index: name + columns, in order.
            val indexName = "index_chat_messages_conversationId_createdAtMs"
            var indexFound = false
            db.query("PRAGMA index_list(`chat_messages`)").use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == indexName) indexFound = true
                }
            }
            assertTrue("index $indexName must exist", indexFound)
            val indexColumns = mutableListOf<String>()
            db.query("PRAGMA index_info(`$indexName`)").use { cursor ->
                while (cursor.moveToNext()) {
                    indexColumns.add(cursor.getString(2))
                }
            }
            assertEquals(
                "index $indexName must cover (conversationId, createdAtMs) in order",
                listOf("conversationId", "createdAtMs"),
                indexColumns
            )
        }
    }

    // ------------------------------------------------------------------
    // (d): the migrated database opens through MusaDatabase and a chat
    // message round-trips through ChatMessageDao.
    // ------------------------------------------------------------------

    @Test
    fun migrate2To3_migratedDatabaseOpensThroughMusaDatabaseAndRoundTripsChatMessage() =
        runBlocking {
            val (before, migrated) = migrateSeededDatabase("migration-test-reopen.db")
            migrated.use { db ->
                assertEquals(3, userVersion(db))
                assertEquals(
                    "pre-existing rows must still be intact before reopening",
                    before.getValue("agent_runs"),
                    snapshot(db, "agent_runs", "runId ASC")
                )
            }
            val context: Context = InstrumentationRegistry.getInstrumentation()
                .targetContext.applicationContext
            val roomDb = Room.databaseBuilder(context, MusaDatabase::class.java, "migration-test-reopen.db")
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                .build()
            try {
                val dao = roomDb.chatMessageDao()
                val message = ChatMessageEntity(
                    id = 1L,
                    conversationId = "conv-mig-001",
                    role = "USER",
                    text = "احسب 15% من 850",
                    isStreaming = false,
                    source = "ON_DEVICE",
                    statsElapsedMs = null,
                    statsChars = null,
                    createdAtMs = 1_765_000_010_000L
                )
                dao.upsert(message)
                val assistant = ChatMessageEntity(
                    id = 2L,
                    conversationId = "conv-mig-001",
                    role = "MODEL",
                    text = "15% من 850 = 127.5",
                    isStreaming = false,
                    source = "ON_DEVICE",
                    statsElapsedMs = 1240L,
                    statsChars = 18,
                    createdAtMs = 1_765_000_011_240L
                )
                dao.upsert(assistant)
                assertEquals("highest stored message id", 2L, dao.getMaxId())
                assertEquals(
                    "conversation ids after round-trip",
                    listOf("conv-mig-001"),
                    dao.getConversationIds()
                )
                // The pre-existing ledger rows are still there after the
                // Room reopen — the migration did not lose them.
                val runs = roomDb.agentLedgerDao().getAllRuns()
                assertEquals(2, runs.size)
                assertTrue(runs.any { it.runId == "run-mig-001" && it.status == "DONE" })
                assertTrue(runs.any { it.runId == "run-mig-002" && it.status == "RUNNING" })
                val steps = roomDb.agentLedgerDao().getStepsForRun("run-mig-001")
                assertEquals(2, steps.size)
                assertNotNull(steps.firstOrNull { it.status == "DONE" && it.resultJson == "8" })
                assertNotNull(steps.firstOrNull { it.status == "RUNNING" && it.resultJson == null })
                assertFalse(dao.getConversationIds().isEmpty())
            } finally {
                roomDb.close()
            }
        }

    // ------------------------------------------------------------------
    // Gemini gap-closure f1: v3 -> v4 adds ONLY offline_command_queue.
    // Needs 3.json AND 4.json in test assets (CI: assembleDebug writes
    // 4.json; the schema-install step must copy 4.json alongside 2/3).
    // ------------------------------------------------------------------

    private fun requireV3V4SchemasPresent() {
        for (v in listOf(3, 4)) {
            val assetPath = "schemas/com.musa.ai.data.MusaDatabase/$v.json"
            val exists = try {
                InstrumentationRegistry.getInstrumentation().context.assets
                    .open(assetPath).use { true }
            } catch (_: Exception) {
                false
            }
            assumeTrue(
                "BLOCKER: exported Room schema $assetPath is missing. " +
                    "4.json is generated by gradle :app:assembleDebug (KSP, " +
                    "current version only) and must be copied into " +
                    "app/src/test/assets/schemas/com.musa.ai.data.MusaDatabase/ " +
                    "by the CI schema-install step, next to 2.json/3.json.",
                exists
            )
        }
    }

    @Test
    fun migrate3To4_addsOfflineQueueAndPreservesRows() {
        requireV3V4SchemasPresent()
        val dbName = "migration-test-3to4.db"
        createdDatabases.add(dbName)
        helper.createDatabase(dbName, 3).use { db ->
            db.execSQL(
                "INSERT INTO agent_runs (runId, goal, status, createdAtMs, updatedAtMs) " +
                    "VALUES (?, ?, ?, ?, ?)",
                arrayOf<Any?>("run-mig-3to4", "هدف", "DONE", 1L, 2L)
            )
            db.execSQL(
                "INSERT INTO chat_messages (id, conversationId, role, text, " +
                    "isStreaming, source, statsElapsedMs, statsChars, createdAtMs) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(1L, "conv-3to4", "USER", "سلام", 0, "ON_DEVICE", null, null, 3L)
            )
        }
        helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4).use { db ->
            assertEquals(4, userVersion(db))
            assertEquals(1, snapshot(db, "agent_runs", "runId ASC").size)
            assertEquals(1, snapshot(db, "chat_messages", "id ASC").size)
            assertEquals(
                emptyList<String>(),
                snapshot(db, "offline_command_queue", "id ASC")
            )
            // Unique idempotency index exists.
            var uniqueFound = false
            db.query("PRAGMA index_list(`offline_command_queue`)").use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) ==
                        "index_offline_command_queue_idempotencyKey" &&
                        cursor.getInt(2) == 1
                    ) uniqueFound = true
                }
            }
            assertTrue("unique idempotencyKey index must exist", uniqueFound)
        }
    }

    @Test
    fun migrate3To4_offlineDaoDedupesAndParksMutating() = runBlocking {
        requireV3V4SchemasPresent()
        val dbName = "migration-test-3to4-dao.db"
        createdDatabases.add(dbName)
        helper.createDatabase(dbName, 3).close()
        helper.runMigrationsAndValidate(dbName, 4, true, MIGRATION_3_4).close()
        val context: Context = InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext
        val roomDb = Room.databaseBuilder(context, MusaDatabase::class.java, dbName)
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
            .build()
        try {
            val dao = roomDb.offlineCommandDao()
            val mutating = OfflineCommandEntity(
                id = "cmd-1", hostId = "host-1", sessionId = "s-1",
                commandType = "tap", payloadJson = "{}",
                idempotencyKey = "key-1", riskLevel = "MUTATING",
                status = "PENDING", approvalToken = "tok",
                attempts = 0, lastError = "",
                createdAtMs = 10L, updatedAtMs = 10L
            )
            assertTrue(dao.enqueue(mutating) != -1L)
            // Same idempotency key: IGNORE -> -1, still one row.
            assertEquals(-1L, dao.enqueue(mutating.copy(id = "cmd-2")))
            assertEquals(1, dao.countActivePending())
            // App-launch sanitize parks MUTATING for reapproval.
            assertEquals(1, dao.parkMutatingForReapproval(20L))
            val parked = dao.getById("cmd-1")
            assertEquals("NEEDS_REAPPROVAL", parked?.status)
            assertEquals(null, parked?.approvalToken)
            // Parked mutating is never auto-replayable.
            assertTrue(dao.getAutoReplayableReadOnly("host-1").isEmpty())
        } finally {
            roomDb.close()
        }
    }
}
