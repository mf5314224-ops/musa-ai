package com.musa.ai.debate

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// ============================================================================
// C-002 — DebatePersistence: resume point + debate log + scheduling
// ----------------------------------------------------------------------------
// Number:       C-002
// Title:        DebatePersistence — Room resume point, debate log, WorkManager
//               scheduling, Foreground Service wiring
// Path:         app/src/main/java/com/musa/ai/debate/DebatePersistence.kt
// Problem:      The debate loop (C-001) must survive process death and
//               reboot: the exact resume point (current item, round inside
//               the item, total rounds, last error) and the full debate log
//               must be durable, and the loop must be re-armed automatically
//               after death and after reboot — without touching any existing
//               file or table.
// Dependencies: Room 2.8.5 (already in the app), androidx.core (already in
//               the app via core-ktx 1.13.1, for NotificationCompat),
//               kotlinx-coroutines-android 1.8.1 (already in the app).
//               ⚠️ REQUIRED ADDITION — WorkManager (NOT on the classpath
//               today): androidx.work:work-runtime-ktx — version ⚠️ TO
//               VERIFY against AGP 8.11.1 / Kotlin 2.4.0 before adding
//               (the 2.9.x / 2.10.x line is the candidate; the exact
//               version was NOT verified in this task — check the AndroidX
//               release notes first). THIS FILE WILL NOT COMPILE until that
//               dependency is added — that is intentional and flagged here,
//               not hidden. The foreground-service manifest entries below
//               are likewise integration steps, not edits made here.
// Round 2 revision (2026-12-06): the DEFAULT log view is now the
// human-readable log (C-007) via exportHumanReadableLog(); exportLogJson()
// stays as an ADVANCED export only — the owner is never asked to read
// JSON to know what Musa did. The foreground notification is low
// importance and is NOT the cost alert: the in-app cost alert state
// lives in DebateCostTracker (C-005) and is shown prominently by
// DebateStopCostScreen (C-006). Resume-point status strings now also
// include BATCH_COMPLETE. No Room schema change in this round, so the
// database version stays v1 and no migration is needed. The separate-DB
// vs MusaDatabase v4 question is CLOSED by Gemini's Round 1 verdict
// (2026-12-06): the separate musa_debate.db is KEPT and the v4 merge
// is deferred entirely — see the design doc §5.
// Gemini Round 1 fixes (2026-12-06, second Round 2 pass, flaw 6):
// (a) Android 14 caps FOREGROUND_SERVICE_TYPE_DATA_SYNC at 6 hours per
// 24 hours — it CANNOT run an "infinite 24/7" loop in one uninterrupted
// foreground run, and this file no longer pretends otherwise. The loop
// now runs in bounded foreground windows of at most 5 hours (1 hour of
// margin under the cap); when a window ends, the service pauses the
// loop, saves a PAUSED resume point marked with
// WINDOW_EXHAUSTED_MARKER, and stops itself, and DebateWorker only
// re-arms it after a 19-hour cooldown (5h run + 19h rest = one 24h
// window). "Infinite" describes the task queue — it never empties —
// not a single uninterrupted foreground run, and the notification says
// so. (b) DebateStore is now a process singleton (getInstance): the
// worker no longer builds a new RoomDatabase every 15 minutes without
// closing it. (c) Starting the foreground service from the worker
// catches ForegroundServiceStartNotAllowedException (Android 12+
// background-start restriction; MagicOS is hostile to the battery
// exemption) and records a "worker-rearm-failed" log entry instead of
// crashing the worker — the failure is visible, not silent. (d) The
// notification is now updated live from the orchestrator's round
// counter instead of showing 0 forever. The separate-DB question is
// CLOSED by Gemini's verdict (see the design doc §5): the separate
// musa_debate.db is KEPT and the v4 merge is deferred entirely.
//                 <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
//                 <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
//                 <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
//                 <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
//                 <service android:name=".debate.DebateForegroundService"
//                     android:foregroundServiceType="dataSync" android:exported="false" />
//                 <receiver android:name=".debate.DebateBootReceiver"
//                     android:exported="true">
//                     <intent-filter>
//                         <action android:name="android.intent.action.BOOT_COMPLETED" />
//                     </intent-filter>
//                 </receiver>
//               3) Construct DebateStore once (e.g. in MusaApplication, next
//               to agentLedger) and pass it to DebateOrchestrator.
//               4) Call DebateScheduler.enqueueKeepAlive(context) once at
//               app start; call DebateForegroundService.start(context) when
//               the owner starts the debate. 5) On Android 13+, request
//               POST_NOTIFICATIONS at runtime before starting the service.
//               6) The v4 merge is deferred ENTIRELY (Gemini Round 1):
//               it needs the v1→v3 migration path fixed AND a
//               MigrationTest proving the merge preserves user data
//               first — see the design doc §5. No merge work starts
//               before both exist.
// Test:         Unit test (Robolectric, already in the app): save a resume
//               point, kill and reopen the DB, assert the same point loads;
//               append 3 log entries, assert exportLogJson() contains all
//               three with gemini/chatgpt/musa positions; assert
//               DebateScheduler enqueues exactly one periodic work item
//               (WorkManager TestDriver). On-device: force-stop the app
//               mid-round, reopen, assert the loop resumes from the saved
//               item/round, not from the start.
// Security / performance note: The debate DB holds debate text and cost
//               figures only — no API keys, no user messages, no PII. It
//               lives in the app's private storage. Writes are one small
//               Room row per round plus one log row; the log is pruned by
//               clearLogBefore() so the file stays small. Export is a
//               plain JSON string the owner can share; it never leaves the
//               device by itself.
// Impact (numbers): resume-point write < 5 ms (one Room upsert); log
//               append < 5 ms; WorkManager keep-alive interval 15 min
//               (the Android minimum for periodic work — the loop itself
//               runs in the foreground service, the worker only re-arms
//               it); reboot recovery = one BOOT_COMPLETED broadcast +
//               one enqueue, no owner action.
// ============================================================================

/** Durable resume point: exactly one row (id = 1), upserted after every round. */
data class DebateResumePoint(
    val currentItemId: String?,
    val currentItemTitle: String?,
    val roundInItem: Int,
    val totalRoundsCompleted: Long,
    val status: String, // RUNNING | PAUSED | STOPPED
    val updatedAtMs: Long,
    val lastError: String?
)

/** One durable debate-log entry. All three council positions are kept. */
data class DebateLogEntry(
    val id: Long = 0L,
    val timestampMs: Long,
    val itemId: String,
    val round: Int,
    val stage: String,
    val summary: String,
    val geminiPosition: String?,
    val chatGptPosition: String?,
    val musaPosition: String?,
    val costUsd: Double?,
    val detailJson: String?
)

@Entity(tableName = "debate_resume")
data class DebateResumeEntity(
    @PrimaryKey val id: Int = 1,
    val currentItemId: String?,
    val currentItemTitle: String?,
    val roundInItem: Int,
    val totalRoundsCompleted: Long,
    val status: String,
    val updatedAtMs: Long,
    val lastError: String?
)

@Entity(tableName = "debate_log")
data class DebateLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long,
    val itemId: String,
    val round: Int,
    val stage: String,
    val summary: String,
    val geminiPosition: String?,
    val chatGptPosition: String?,
    val musaPosition: String?,
    val costUsd: Double?,
    val detailJson: String?
)

@Dao
interface DebateDao {
    @Insert
    suspend fun insertLog(entry: DebateLogEntity): Long

    @Query("SELECT * FROM debate_log WHERE itemId = :itemId ORDER BY timestampMs ASC")
    suspend fun getLogForItem(itemId: String): List<DebateLogEntity>

    @Query("SELECT * FROM debate_log ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentLog(limit: Int): List<DebateLogEntity>

    @Query("SELECT * FROM debate_log ORDER BY timestampMs ASC")
    suspend fun getAllLog(): List<DebateLogEntity>

    @Query("SELECT SUM(costUsd) FROM debate_log WHERE costUsd IS NOT NULL")
    suspend fun getTotalKnownCostUsd(): Double?

    /**
     * Counts finished rounds whose cost is unknown (Gemini Round 1
     * flaw 5): round-complete rows with a null cost. The cost guard
     * and the cost tracker restore their unknown-call counters from
     * this on start, so a restart cannot hide unknown spend.
     */
    @Query("SELECT COUNT(*) FROM debate_log WHERE stage = 'round-complete' AND costUsd IS NULL")
    suspend fun countUnknownCostRounds(): Int

    @Query("DELETE FROM debate_log WHERE timestampMs < :beforeMs")
    suspend fun deleteLogBefore(beforeMs: Long): Int

    @Query("SELECT * FROM debate_resume WHERE id = 1 LIMIT 1")
    suspend fun getResumePoint(): DebateResumeEntity?

    @Insert
    suspend fun insertResumePoint(point: DebateResumeEntity)

    @Query(
        "UPDATE debate_resume SET currentItemId = :itemId, currentItemTitle = :title, " +
            "roundInItem = :roundInItem, totalRoundsCompleted = :totalRounds, status = :status, " +
            "updatedAtMs = :updatedAtMs, lastError = :lastError WHERE id = 1"
    )
    suspend fun updateResumePoint(
        itemId: String?,
        title: String?,
        roundInItem: Int,
        totalRounds: Long,
        status: String,
        updatedAtMs: Long,
        lastError: String?
    ): Int
}

@Database(
    entities = [DebateResumeEntity::class, DebateLogEntity::class],
    version = 1,
    exportSchema = true
)
abstract class MusaDebateDatabase : RoomDatabase() {
    abstract fun debateDao(): DebateDao
}

/**
 * Application-scoped wrapper around the SEPARATE debate database file
 * ("musa_debate.db"). Separate file on purpose: no existing file is edited
 * and MusaDatabase v3 is untouched. The v4 merge is deferred ENTIRELY
 * (Gemini Round 1): it needs the v1→v3 migration path fixed AND a
 * MigrationTest proving the merge preserves user data first — see the
 * design doc §5. No merge work starts before both exist.
 */
class DebateStore(context: Context) {

    private val db: MusaDebateDatabase = Room.databaseBuilder(
        context.applicationContext,
        MusaDebateDatabase::class.java,
        "musa_debate.db"
    ).build()

    private val dao: DebateDao = db.debateDao()

    companion object {
        /**
         * Process singleton (Gemini Round 1 flaw 6b). The old code built
         * a new DebateStore — and therefore a new RoomDatabase — on
         * every DebateWorker tick (every 15 minutes) and never closed
         * it, leaking database connections. Production code MUST use
         * getInstance(); the public constructor stays for tests only.
         * The worker never closes the singleton: it lives for the life
         * of the process and is shared by the app, the service and the
         * worker. Tests close it with [closeInstance].
         */
        @Volatile
        private var instance: DebateStore? = null

        fun getInstance(context: Context): DebateStore =
            instance ?: synchronized(this) {
                instance ?: DebateStore(context.applicationContext).also { instance = it }
            }

        /** Tests only: closes the singleton so a fresh instance can be built. */
        fun closeInstance() {
            synchronized(this) {
                try {
                    instance?.close()
                } catch (_: Exception) {
                }
                instance = null
            }
        }
    }

    /** Closes the underlying RoomDatabase. Call only via [closeInstance] (tests) — never from the worker. */
    fun close() {
        db.close()
    }

    /** Upserts the single resume row (id = 1). Called after EVERY round. */
    suspend fun saveResumePoint(point: DebateResumePoint) {
        val updated = dao.updateResumePoint(
            itemId = point.currentItemId,
            title = point.currentItemTitle,
            roundInItem = point.roundInItem,
            totalRounds = point.totalRoundsCompleted,
            status = point.status,
            updatedAtMs = point.updatedAtMs,
            lastError = point.lastError
        )
        if (updated == 0) {
            dao.insertResumePoint(
                DebateResumeEntity(
                    currentItemId = point.currentItemId,
                    currentItemTitle = point.currentItemTitle,
                    roundInItem = point.roundInItem,
                    totalRoundsCompleted = point.totalRoundsCompleted,
                    status = point.status,
                    updatedAtMs = point.updatedAtMs,
                    lastError = point.lastError
                )
            )
        }
    }

    /** Loads the resume point, or null when the debate never ran. */
    suspend fun loadResumePoint(): DebateResumePoint? {
        val row = dao.getResumePoint() ?: return null
        return DebateResumePoint(
            currentItemId = row.currentItemId,
            currentItemTitle = row.currentItemTitle,
            roundInItem = row.roundInItem,
            totalRoundsCompleted = row.totalRoundsCompleted,
            status = row.status,
            updatedAtMs = row.updatedAtMs,
            lastError = row.lastError
        )
    }

    /** Appends one log entry and returns its row id. */
    suspend fun appendLog(entry: DebateLogEntry): Long {
        return dao.insertLog(
            DebateLogEntity(
                timestampMs = entry.timestampMs,
                itemId = entry.itemId,
                round = entry.round,
                stage = entry.stage,
                summary = entry.summary,
                geminiPosition = entry.geminiPosition,
                chatGptPosition = entry.chatGptPosition,
                musaPosition = entry.musaPosition,
                costUsd = entry.costUsd,
                detailJson = entry.detailJson
            )
        )
    }

    suspend fun getLogForItem(itemId: String): List<DebateLogEntry> =
        dao.getLogForItem(itemId).map { it.toEntry() }

    suspend fun getRecentLog(limit: Int): List<DebateLogEntry> =
        dao.getRecentLog(limit).map { it.toEntry() }

    /** Total of all KNOWN costs; null costs (server omitted usage) are excluded, never guessed. */
    suspend fun getTotalKnownCostUsd(): Double? = dao.getTotalKnownCostUsd()

    /** Finished rounds whose cost is unknown (round-complete rows with a null cost). Used to restore the unknown-call counters on start. */
    suspend fun countUnknownCostRounds(): Int = dao.countUnknownCostRounds()

    /** Prunes log rows older than [beforeMs]; returns rows deleted. */
    suspend fun clearLogBefore(beforeMs: Long): Int = dao.deleteLogBefore(beforeMs)

    /** Exports the whole debate log as one JSON string (owner can save/share it). ADVANCED export only — the default view is [exportHumanReadableLog]. */
    suspend fun exportLogJson(): String = withContext(Dispatchers.IO) {
        val rows = dao.getAllLog()
        val array = JSONArray()
        for (row in rows) {
            val obj = JSONObject().apply {
                put("id", row.id)
                put("timestampMs", row.timestampMs)
                put("itemId", row.itemId)
                put("round", row.round)
                put("stage", row.stage)
                put("summary", row.summary)
                if (row.geminiPosition != null) put("geminiPosition", row.geminiPosition)
                if (row.chatGptPosition != null) put("chatGptPosition", row.chatGptPosition)
                if (row.musaPosition != null) put("musaPosition", row.musaPosition)
                if (row.costUsd != null) put("costUsd", row.costUsd)
                if (row.detailJson != null) put("detail", JSONObject(row.detailJson))
            }
            array.put(obj)
        }
        JSONObject().apply {
            put("exportedAtMs", System.currentTimeMillis())
            put("entryCount", rows.size)
            put("entries", array)
        }.toString(2)
    }

    /**
     * DEFAULT log export (C-007): every entry rendered as a human-readable
     * item answering what the problem was, what Musa proposed, what Gemini
     * objected to, whether ChatGPT agreed, the final decision, whether
     * files changed, whether tests passed, how much was spent, and what is
     * still unknown — with a per-item status. The owner reads this text;
     * JSON ([exportLogJson]) is the advanced export only.
     */
    suspend fun exportHumanReadableLog(): String = withContext(Dispatchers.IO) {
        val rows = dao.getAllLog()
        val items = rows.map { HumanReadableDebateLog.fromEntry(it.toEntry()) }
        HumanReadableDebateLog.renderAll(items)
    }

    private fun DebateLogEntity.toEntry(): DebateLogEntry = DebateLogEntry(
        id = id,
        timestampMs = timestampMs,
        itemId = itemId,
        round = round,
        stage = stage,
        summary = summary,
        geminiPosition = geminiPosition,
        chatGptPosition = chatGptPosition,
        musaPosition = musaPosition,
        costUsd = costUsd,
        detailJson = detailJson
    )
}

/**
 * Static holder so the foreground service and the WorkManager worker can
 * reach the single DebateOrchestrator instance without the orchestrator
 * living in a static field itself. The Application (or the service's
 * onCreate) registers the provider once.
 */
object DebateServiceLocator {
    /** Returns the live orchestrator, or null when it was never registered. */
    var orchestratorProvider: (() -> DebateOrchestrator)? = null
}

/**
 * ⚠️ REQUIRES the WorkManager dependency (see the C-002 header — this file
 * does not compile until androidx.work:work-runtime-ktx is added).
 * Keep-alive worker: runs at most every 15 minutes (Android's minimum for
 * periodic work). It does NOT run debate rounds itself — it re-arms the
 * loop: if the saved resume point says RUNNING and no orchestrator is
 * currently running, it starts the foreground service, which starts the
 * loop from the saved resume point.
 *
 * Gemini Round 1 fixes (flaw 6): the store is the process singleton
 * (DebateStore.getInstance) — no new RoomDatabase per tick, no leak.
 * The worker honours the Android 14 dataSync 6h/24h cap: a resume point
 * left PAUSED by a finished foreground window (lastError carries
 * WINDOW_EXHAUSTED_MARKER) is only re-armed after the cooldown for the
 * active window config (23h after the 1h smoke default since C-040,
 * 19h after the 5h production window); re-arming earlier would just
 * burn the remaining budget and get the service stopped by the system.
 * A PAUSED point for any other reason (e.g. an owner pause) is never
 * re-armed — only RUNNING points are, plus window-paused points whose
 * cooldown expired. Starting the foreground service from the background
 * can throw ForegroundServiceStartNotAllowedException on Android 12+
 * unless the app is exempted from battery optimization (and MagicOS is
 * hostile to that exemption): the failure is caught and recorded as a
 * "worker-rearm-failed" log entry with the remedy, and the worker
 * returns success instead of retrying a call that will fail the same
 * way every 15 minutes.
 */
class DebateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = DebateStore.getInstance(applicationContext)
        val resume = store.loadResumePoint()
        if (resume == null) {
            return Result.success()
        }
        // C-035: the cooldown follows the configured window
        // (DebateForegroundService.windowConfig — 23h for the 1h smoke
        // default since C-040, 19h for the 5h production window), so a
        // test window is not re-armed on the production cooldown.
        var rearmDelay: RearmDelayRecorder.RearmDelay? = null
        if (resume.status == "PAUSED" &&
            resume.lastError?.startsWith(DebateForegroundService.WINDOW_EXHAUSTED_MARKER) == true
        ) {
            // Foreground window ended (Android 14 dataSync cap): re-arm
            // only after the cooldown, when the 24h window has reset.
            val cooldownMs = DebateForegroundService.windowConfig.cooldownMs
            if (System.currentTimeMillis() - resume.updatedAtMs < cooldownMs) {
                return Result.success()
            }
            // C-035: the scheduled re-arm was window-end + cooldown.
            // WorkManager is not a precise alarm, so the gap between
            // scheduled and actual is recorded as a measurement
            // (RearmDelayRecorder), never treated as a failure.
            val scheduledAtMs = RearmDelayRecorder.scheduledRearmAtMs(
                resume.updatedAtMs, cooldownMs
            )
            rearmDelay = RearmDelayRecorder.record(
                scheduledAtMs, System.currentTimeMillis()
            )
        } else if (resume.status != "RUNNING") {
            return Result.success()
        }
        val orchestrator = DebateServiceLocator.orchestratorProvider?.invoke()
        if (orchestrator != null && orchestrator.status.value == DebateStatus.RUNNING) {
            return Result.success()
        }
        // C-035: a window re-arm carries its measured WorkManager delay
        // in the log entry (scheduled vs actual, in minutes); an ordinary
        // RUNNING re-arm has no scheduled time, so it keeps the plain entry.
        val delay = rearmDelay
        val rearmEntry = if (delay != null) {
            RearmDelayRecorder.logEntry(
                itemId = resume.currentItemId ?: "none",
                round = resume.roundInItem,
                delay = delay,
                nowMs = System.currentTimeMillis()
            )
        } else {
            DebateLogEntry(
                timestampMs = System.currentTimeMillis(),
                itemId = resume.currentItemId ?: "none",
                round = resume.roundInItem,
                stage = "worker-rearm",
                summary = "WorkManager tick: resume point is ${resume.status}, re-arming the foreground service.",
                geminiPosition = null,
                chatGptPosition = null,
                musaPosition = null,
                costUsd = null,
                detailJson = null
            )
        }
        store.appendLog(rearmEntry)
        try {
            DebateForegroundService.start(applicationContext)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            store.appendLog(
                DebateLogEntry(
                    timestampMs = System.currentTimeMillis(),
                    itemId = resume.currentItemId ?: "none",
                    round = resume.roundInItem,
                    stage = "worker-rearm-failed",
                    summary = "WorkManager could not start the foreground service from the background " +
                        "(ForegroundServiceStartNotAllowedException, Android 12+). The app needs an " +
                        "explicit battery-optimization exemption to re-arm from the background; " +
                        "until the owner grants it, the loop restarts only when the app is opened. " +
                        "Error: ${e.message}",
                    geminiPosition = null,
                    chatGptPosition = null,
                    musaPosition = null,
                    costUsd = null,
                    detailJson = null
                )
            )
        } catch (e: Exception) {
            store.appendLog(
                DebateLogEntry(
                    timestampMs = System.currentTimeMillis(),
                    itemId = resume.currentItemId ?: "none",
                    round = resume.roundInItem,
                    stage = "worker-rearm-failed",
                    summary = "WorkManager could not start the foreground service: ${e.javaClass.simpleName}: ${e.message}",
                    geminiPosition = null,
                    chatGptPosition = null,
                    musaPosition = null,
                    costUsd = null,
                    detailJson = null
                )
            )
        }
        return Result.success()
    }
}

/** Enqueues the periodic keep-alive work (exactly once — KEEP policy). */
object DebateScheduler {
    const val KEEP_ALIVE_WORK_NAME = "musa-debate-keep-alive"

    fun enqueueKeepAlive(context: Context) {
        val request = PeriodicWorkRequestBuilder<DebateWorker>(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            KEEP_ALIVE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun cancelKeepAlive(context: Context) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork(KEEP_ALIVE_WORK_NAME)
    }
}

/**
 * Foreground service that hosts the debate loop so Android does not kill
 * it while the app is in the background. ⚠️ Requires the manifest entries
 * listed in the C-002 header (FOREGROUND_SERVICE + FOREGROUND_SERVICE_DATA_SYNC
 * permissions, the <service> entry with foregroundServiceType="dataSync").
 * On Android 13+ the POST_NOTIFICATIONS runtime permission must be granted
 * before start() is called. The notification is ongoing and non-dismissible
 * while the loop runs, and shows the live round counter.
 *
 * HONEST LIMIT — Android 14 dataSync cap (Gemini Round 1 flaw 6a): a
 * dataSync foreground service may run at most 6 hours in any 24-hour
 * period, after which the system stops it. There is NO uninterrupted
 * 24/7 foreground run. The loop therefore runs in bounded foreground
 * windows of at most [FOREGROUND_WINDOW_BUDGET_MS] (5 hours — 1 hour of
 * margin under the cap); C-040: the DEFAULT window is 1h (smoke) — 5h
 * is the maximum, picked explicitly in Settings only after the smoke
 * test passes. When a window ends, [endForegroundWindow]
 * pauses the loop, saves a PAUSED resume point marked with
 * [WINDOW_EXHAUSTED_MARKER], and stops the service, and DebateWorker
 * only re-arms it after [WINDOW_COOLDOWN_MS] (19 hours: 5h run + 19h
 * rest = one 24h window). "Infinite" describes the task queue — it
 * never empties — not a single uninterrupted foreground run, and the
 * notification says so. The 5-hour budget is per service start; the
 * system enforces the 6h/24h hard cap on top of it.
 *
 * C-035 — onTimeout verdict (verified, official docs): there is NO
 * system timeout callback for dataSync on this app's API level.
 * `Service.onTimeout(int, int)` is API 35+ only and the app targets
 * API 34, so it cannot be overridden here; `Service.onTimeout(int)`
 * exists in API 34 but fires only for shortService, never for
 * dataSync, so it is deliberately NOT overridden either. The watchdog
 * above is the only in-app stop path today. After a compileSdk +
 * targetSdk bump to 35, add exactly this override and nothing else:
 *     override fun onTimeout(startId: Int, fgsType: Int) {
 *         serviceScope.launch { endForegroundWindow() }
 *     }
 * (endForegroundWindow already pauses, saves the marked resume point,
 * logs the real item/round, and stops the service within the grace
 * period.) The pure core of that path is unit-tested in
 * ForegroundWindowTimeoutTest; see ForegroundWindowTimeout for the
 * full evidence and the C-035 device plan for what the system is
 * observed to do at the cap. onDestroy deliberately does NOT save a
 * resume point: a destroy can be transient (the worker re-arms from
 * the last per-round save), and only the watchdog / a future onTimeout
 * may write the WINDOW_EXHAUSTED_MARKER point.
 */
class DebateForegroundService : Service() {

    private var orchestrator: DebateOrchestrator? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var windowJob: Job? = null
    private var notificationJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        // C-040: restore the owner's saved window choice (Settings), so
        // a process restart does not silently fall back to the default
        // after a longer window was picked. Default is the 1h smoke.
        DebateWindowPreference.applyToService(this)
        createNotificationChannel()
        orchestrator = DebateServiceLocator.orchestratorProvider?.invoke()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification(rounds = 0L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        orchestrator?.start()
        startWindowWatchdog()
        startNotificationUpdater()
        return START_STICKY
    }

    override fun onDestroy() {
        windowJob?.cancel()
        notificationJob?.cancel()
        serviceScope.cancel()
        // Do NOT stop the orchestrator here on a transient destroy: the
        // WorkManager keep-alive re-arms the loop from the resume point.
        // Only an explicit owner stop ends the debate (see C-001).
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Ends the current foreground window when the budget elapses:
     * pauses the loop (it is NOT stopped — the owner did not ask for a
     * stop), saves a PAUSED resume point marked with
     * [WINDOW_EXHAUSTED_MARKER] so the worker knows to wait out the
     * cooldown, logs the window end, and stops the service. The
     * WorkManager keep-alive re-arms the loop after the cooldown.
     *
     * C-035 — the resume point and the log entry are built by the pure
     * [ForegroundWindowTimeout] builders and unit-tested there. The log
     * entry carries the REAL item and round from the just-saved resume
     * point (pre-C-035 code logged itemId "none" and round 0, which
     * made the device test's M5/M9 round comparison impossible); the
     * "none"/0 fallback applies only when no store is reachable at all.
     * This is the same path the system timeout callback will call after
     * the API-35 SDK bump — see the onTimeout note on the class.
     */
    private suspend fun endForegroundWindow() {
        val orch = orchestrator
        orch?.pause(PauseReason.FOREGROUND_WINDOW)
        orch?.saveResumePointNow(
            status = "PAUSED",
            lastError = ForegroundWindowTimeout.windowEndLastError(
                windowConfig.windowHours, windowConfig.cooldownHours
            )
        )
        val store = DebateIntegration.current()?.store
        val saved = store?.loadResumePoint()
        store?.appendLog(
            ForegroundWindowTimeout.windowEndLogEntry(
                itemId = saved?.currentItemId ?: "none",
                round = saved?.roundInItem ?: 0,
                windowHours = windowConfig.windowHours,
                cooldownHours = windowConfig.cooldownHours,
                nowMs = System.currentTimeMillis()
            )
        )
        stopSelf()
    }

    /** Starts the watchdog that ends the foreground window when the budget elapses. */
    private fun startWindowWatchdog() {
        windowJob?.cancel()
        windowJob = serviceScope.launch {
            delay(windowConfig.windowMs)
            endForegroundWindow()
        }
    }

    /**
     * Updates the notification live from the orchestrator's round
     * counter (Gemini Round 1 flaw 6d). The old code built the
     * notification once with rounds = 0 and never updated it.
     */
    private fun startNotificationUpdater() {
        notificationJob?.cancel()
        val orch = orchestrator ?: return
        notificationJob = serviceScope.launch {
            orch.roundCounter.collect { rounds ->
                val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                manager.notify(NOTIFICATION_ID, buildNotification(rounds))
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Musa debate loop",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows the Musa AI self-improvement debate loop while it runs."
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(rounds: Long): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Musa AI debate loop running")
            .setContentText(
                "Rounds completed: $rounds — foreground window max ${windowConfig.windowHours}h/day " +
                    "(Android 14 dataSync cap 6h/24h); the queue never empties, " +
                    "WorkManager re-arms the loop. Stop only from the app's stop button."
            )
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "musa_debate_loop"
        const val NOTIFICATION_ID = 4401

        /**
         * C-035 — the active window configuration. The Phase 0 smoke
         * test used to set [ForegroundWindowPolicy.DebateWindowConfig.TEST_1H]
         * before calling [start] so the first device run lasted one hour
         * instead of five.
         *
         * C-040 — the default IS now the 1h smoke window
         * ([ForegroundWindowPolicy.DebateWindowConfig.DEFAULT]): the
         * agreed decision in MERGE_R4_CRITIQUES.md is "الافتراضي في
         * DebateWindowConfig → 1h لا 5h". The owner picks a longer
         * window explicitly in Settings
         * ([DebateWindowPreference] / [DebateWindowDurationSection])
         * after the smoke test passes; a 5h window is never the default
         * before it is measured. This is a per-process setting restored
         * from SharedPreferences in [onCreate] — never changed while a
         * window is running, or the watchdog and the worker would
         * disagree about the cooldown.
         */
        var windowConfig: ForegroundWindowPolicy.DebateWindowConfig =
            ForegroundWindowPolicy.DebateWindowConfig.DEFAULT

        /**
         * Foreground window budget: 5 hours, leaving 1 hour of margin
         * under Android 14's 6h/24h dataSync cap. Per service start;
         * the system enforces the hard cap on top of this.
         */
        const val FOREGROUND_WINDOW_BUDGET_MS: Long = 5L * 60L * 60L * 1000L

        /**
         * Cooldown after a window ends: 19 hours. 5h run + 19h rest =
         * one 24h window, so the next window starts with a full budget.
         */
        const val WINDOW_COOLDOWN_MS: Long = 19L * 60L * 60L * 1000L

        /**
         * Marker written at the start of the resume point's lastError
         * when a window ends. DebateWorker recognises it and waits out
         * the cooldown before re-arming.
         */
        const val WINDOW_EXHAUSTED_MARKER: String = "FOREGROUND_WINDOW_EXHAUSTED"

        fun start(context: Context) {
            val intent = Intent(context, DebateForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DebateForegroundService::class.java))
        }
    }
}

/**
 * Re-arms the loop after reboot. ⚠️ Requires the RECEIVE_BOOT_COMPLETED
 * permission and the <receiver> entry listed in the C-002 header. The
 * receiver ONLY enqueues WorkManager work — it never starts the foreground
 * service directly, because starting a foreground service from a broadcast
 * receiver is restricted on Android 12+; the worker (DebateWorker) does
 * the re-arm once the system lets it run.
 */
class DebateBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        DebateScheduler.enqueueKeepAlive(context)
    }
}
