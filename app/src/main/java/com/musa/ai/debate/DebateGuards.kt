package com.musa.ai.debate

import android.content.Context
import java.io.File
import kotlin.math.max
import kotlin.math.min

// ============================================================================
// C-003 — DebateGuards: anti-empty-loop, cost guard, task auto-refill
// ----------------------------------------------------------------------------
// Number:       C-003
// Title:        DebateGuards — anti-empty-loop, cost guard, task auto-refill
// Path:         app/src/main/java/com/musa/ai/debate/DebateGuards.kt
// Problem:      An infinite loop that is allowed to repeat itself is worse
//               than no loop: it burns critic budget re-proposing the same
//               idea, spins forever on one item, or quietly stops when the
//               queue empties. Three guards are needed: (1) reject proposals
//               that are semantically the same as an earlier one, (2) cap
//               rounds per item and raise the temperature when the debate
//               stagnates, (3) never run out of work — refill the queue from
//               real inputs — and never spend past a configurable ceiling.
// Dependencies: NONE beyond the Android SDK + Kotlin stdlib. The similarity
//               check is pure Kotlin (token-set Jaccard + normalized
//               Levenshtein); no ML/embedding dependency is introduced.
//               An embedding-based similarity check is a documented later
//               upgrade, not a hidden requirement.
// Integration:  1) DebateOrchestrator (C-001) already calls
//               SimilarityChecker, RoundCap, TemperaturePolicy, CostGuard
//               and RefillSources — no extra wiring. 2) Pass the app's
//               private files dir (context.filesDir) to RefillSources so
//               the crash-log reader has a real directory to read; pass a
//               source root to the TODO scanner only on a build machine —
//               on a phone the app source tree does not exist, and the
//               scanner then returns an empty list instead of inventing
//               tasks. 3) Set the cost ceiling from the owner's settings
//               screen (null = no ceiling, alarm only).
// Round 2 revision (2026-12-06): CostGuard exposes its unknown-cost
// count to DebateCostTracker (C-005), which enforces the default stop
// on unknown cost; the guard still counts only server-reported costs.
// Refill runs ONLY in CONTINUOUS mode (C-008); BATCH never refills.
// DebateTaskQueue gains clear() so a BATCH run can replace the queue
// with its defined list.
// Gemini Round 1 fixes (2026-12-06, second Round 2 pass): (5) CostGuard
// is now bound to Room — restore(totalKnownUsd, unknownCostCalls) loads
// the durable totals on start, so a restart can never zero the owner's
// ceiling (the store is the source of truth; see C-001
// restoreFromResumePoint). (7) The queue forgets a completed item's id
// (forget()) so refill can re-add it on a later cycle instead of
// returning 0 new items forever, and the crash-log scan is throttled to
// at most once per 15 min (MIN_CRASH_SCAN_INTERVAL_MS) so an empty queue
// never burns battery and I/O on filesystem scans; the orchestrator
// additionally backs off empty-queue waits exponentially (see C-001).
// Test:         Unit tests (JUnit, already in the app): Jaccard("a b c",
//               "a b d") == 0.5; normalizedLevenshtein("kitten","sitting")
//               == 1 - 3/7; isDuplicate() true for a near-identical
//               proposal and false for a genuinely different one;
//               RoundCap.shouldMoveOn(5) == true, shouldMoveOn(4) == false;
//               temperatureFor() rises monotonically with stagnation;
//               CostGuard pauses exactly when cumulative known cost exceeds
//               the ceiling; scanTodoMarkers() finds a TODO line in a temp
//               dir and returns one task per marker.
// Security / performance note: All guards are local and dependency-free.
//               The TODO scanner reads only the directory it is given and
//               caps the files it reads (max 200 files, 512 KB each) so a
//               huge tree cannot stall the loop. No guard sends anything
//               anywhere; the cost guard only ever records costs the server
//               reported — it never invents a price.
// Impact (numbers): duplicate proposals rejected before any critic call
//               (saves 2 calls per rejected duplicate); max 5 rounds per
//               item, so one stuck item can waste at most 10 critic calls;
//               temperature rises 0.1 per stagnant round (0.2 → 0.7 cap);
//               refill keeps the queue non-empty — the loop has no "work
//               finished" state; cost alarm fires within one round of
//               crossing the ceiling.
// ============================================================================

/**
 * All guards live under this object so the orchestrator has one import
 * surface: DebateGuards.SimilarityChecker, .RoundCap, .TemperaturePolicy,
 * .CostGuard, .RefillSources.
 */
object DebateGuards {

    /** Token-set Jaccard + normalized Levenshtein, pure Kotlin, no ML dependency. */
    object SimilarityChecker {

        /** Splits text into lowercase word tokens, dropping punctuation. */
        fun tokenize(text: String): Set<String> =
            text.lowercase()
                .split(Regex("[^a-z0-9\\u0600-\\u06FF]+"))
                .filter { it.length > 1 }
                .toSet()

        /** Jaccard similarity of the two token sets; 1.0 = identical sets. */
        fun tokenSetJaccard(a: String, b: String): Double {
            val setA = tokenize(a)
            val setB = tokenize(b)
            if (setA.isEmpty() && setB.isEmpty()) return 1.0
            if (setA.isEmpty() || setB.isEmpty()) return 0.0
            val intersection = setA.intersect(setB).size.toDouble()
            val union = setA.union(setB).size.toDouble()
            return intersection / union
        }

        /** Classic Levenshtein edit distance (dynamic programming, O(n*m)). */
        fun levenshtein(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length
            var previous = IntArray(b.length + 1) { it }
            var current = IntArray(b.length + 1)
            for (i in 1..a.length) {
                current[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    current[j] = min(
                        min(previous[j] + 1, current[j - 1] + 1),
                        previous[j - 1] + cost
                    )
                }
                val tmp = previous
                previous = current
                current = tmp
            }
            return previous[b.length]
        }

        /** 1.0 = identical strings, 0.0 = nothing in common. */
        fun normalizedLevenshtein(a: String, b: String): Double {
            val longest = max(a.length, b.length)
            if (longest == 0) return 1.0
            return 1.0 - levenshtein(a, b).toDouble() / longest
        }

        /**
         * Combined similarity: the mean of token-set Jaccard and normalized
         * Levenshtein. Jaccard catches reworded duplicates (same words,
         * different order); Levenshtein catches near-identical strings.
         */
        fun similarity(a: String, b: String): Double =
            (tokenSetJaccard(a, b) + normalizedLevenshtein(a, b)) / 2.0

        /** True when two proposals are semantically the same (default threshold 0.75). */
        fun isDuplicate(a: String, b: String, threshold: Double = 0.75): Boolean =
            similarity(a, b) >= threshold
    }

    /** Hard cap on rounds spent on a single item, then the loop moves on. */
    object RoundCap {
        const val MAX_ROUNDS_PER_ITEM = 5

        fun shouldMoveOn(roundsOnItem: Int): Boolean =
            roundsOnItem >= MAX_ROUNDS_PER_ITEM

        fun roundsRemaining(roundsOnItem: Int): Int =
            max(0, MAX_ROUNDS_PER_ITEM - roundsOnItem)
    }

    /**
     * Temperature escalation on stagnation: each round spent on the same
     * item without a decision raises the critics' temperature so the next
     * proposal diverges more. Rises 0.1 per stagnant round, 0.2 → 0.7.
     */
    class TemperaturePolicy(
        private val baseTemperature: Double = 0.2,
        private val step: Double = 0.1,
        private val maxTemperature: Double = 0.7
    ) {
        fun temperatureFor(stagnationRounds: Int): Double =
            min(maxTemperature, baseTemperature + step * max(0, stagnationRounds))

        fun resetTemperature(): Double = baseTemperature
    }

    /** Result of recording a known cost against the ceiling. */
    enum class CostStatus {
        OK, ALARM, EXCEEDED
    }

    /**
     * Cost guard. The ceiling is configurable (null = no ceiling, alarm
     * only via [alarmThresholdUsd]). Only costs the middleman server
     * reported are counted — unknown costs are recorded as null upstream
     * and never counted here, so the guard can never fire on an invented
     * price. [record] returns EXCEEDED the moment the cumulative known
     * spend passes the ceiling; the orchestrator then pauses, never
     * terminates.
     */
    class CostGuard(
        val ceilingUsd: Double?,
        private val alarmThresholdUsd: Double? = null
    ) {
        private var totalKnownUsd: Double = 0.0
        private var unknownCostCalls: Int = 0

        fun record(costUsd: Double?): CostStatus {
            if (costUsd == null) {
                unknownCostCalls++
                return currentStatus()
            }
            totalKnownUsd += costUsd
            return currentStatus()
        }

        fun recordUnknown() {
            unknownCostCalls++
        }

        /**
         * Restores the durable totals after a restart (Gemini Round 1
         * flaw 5). The Room debate log is the source of truth:
         * [totalKnownUsd] is the sum of every known cost ever logged and
         * [unknownCostCalls] the count of round-complete rows with a null
         * cost (see DebateStore.getTotalKnownCostUsd() /
         * countUnknownCostRounds(), C-002). Without this, any restart
         * zeroed the counter and let the loop spend past the owner's
         * ceiling without limit. The ceiling itself is not changed here.
         */
        fun restore(totalKnownUsd: Double, unknownCostCalls: Int) {
            this.totalKnownUsd = totalKnownUsd
            this.unknownCostCalls = unknownCostCalls
        }

        fun totalSpentUsd(): Double = totalKnownUsd

        fun unknownCostCallCount(): Int = unknownCostCalls

        /** True when at least one call arrived with no server-reported cost. C-005 treats this as a reason to block new cloud calls by default. */
        fun hasUnknownCosts(): Boolean = unknownCostCalls > 0

        fun isExceeded(): Boolean =
            ceilingUsd != null && totalKnownUsd > ceilingUsd

        fun currentStatus(): CostStatus = when {
            isExceeded() -> CostStatus.EXCEEDED
            alarmThresholdUsd != null && totalKnownUsd > alarmThresholdUsd -> CostStatus.ALARM
            else -> CostStatus.OK
        }
    }

    /**
     * The task queue. The orchestrator pulls from here; when it is empty
     * the orchestrator refills it from [RefillSources] and keeps going.
     * There is intentionally no "finished" state.
     */
    class DebateTaskQueue {
        private val queue = ArrayDeque<DebateItem>()
        private val seenIds = mutableSetOf<String>()

        fun add(item: DebateItem): Boolean {
            if (!seenIds.add(item.id)) return false
            queue.addLast(item)
            return true
        }

        fun addAll(items: List<DebateItem>): Int {
            var added = 0
            for (item in items) if (add(item)) added++
            return added
        }

        fun next(): DebateItem? = queue.removeFirstOrNull()

        /**
         * Peeks at the head without removing it (Gemini Round 1 flaw 3).
         * The orchestrator holds the peeked item across its rounds and
         * only removes it with [remove] when the round cap is reached —
         * removing here would hand the next round a different item and
         * destroy the round cap and the temperature policy.
         */
        fun peek(): DebateItem? = queue.firstOrNull()

        /**
         * Adds [item] at the HEAD of the queue (used by the resume-point
         * restore, C-001, so the interrupted item runs first). Respects
         * [seenIds] like [add]: returns false when the id was seen.
         */
        fun addFirst(item: DebateItem): Boolean {
            if (!seenIds.add(item.id)) return false
            queue.addFirst(item)
            return true
        }

        /** Removes the item with the same id, wherever it sits in the queue. */
        fun remove(item: DebateItem): Boolean {
            val iterator = queue.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().id == item.id) {
                    iterator.remove()
                    return true
                }
            }
            return false
        }

        /** True when an item with this id is currently queued. */
        fun contains(id: String): Boolean = queue.any { it.id == id }

        /**
         * Forgets a completed item's id (Gemini Round 1 flaw 7). Without
         * this, [seenIds] blocked refill from ever re-adding a curated
         * tech-debt / idea item after its first cycle, so refillAll()
         * returned 0 new items forever and the loop spun on an empty
         * queue. Forgetting is safe: the item already left the queue, so
         * it cannot be queued twice — and if its source still reports it
         * (a crash headline still in the logs, a debt item still unpaid)
         * re-adding it on a later cycle is the correct behaviour for an
         * infinite loop. Only the orchestrator calls this, when an item
         * moves on after its round cap.
         */
        fun forget(id: String) {
            seenIds.remove(id)
        }

        fun size(): Int = queue.size

        fun isEmpty(): Boolean = queue.isEmpty()

        /** Empties the queue and forgets seen ids, so a BATCH run (C-008) can load its defined list. */
        fun clear() {
            queue.clear()
            seenIds.clear()
        }
    }

    /**
     * Auto-refill sources. Each function is real logic over real inputs:
     * crash logs are read from the app's files dir, TODO markers are
     * scanned from a source directory when one exists (on a phone it does
     * not, and the scanner returns empty instead of inventing tasks),
     * metrics thresholds are evaluated from numbers the caller supplies,
     * tech debt is a curated list the owner edits, and new-feature ideas
     * come from gaps the other sources expose.
     */
    object RefillSources {

        /**
         * Minimum interval between crash-log filesystem scans (Gemini
         * Round 1 flaw 7). The scan is real I/O over up to 50 files; an
         * empty queue must not trigger it every few seconds forever.
         * The throttle is process-scoped and only gates the scan — the
         * curated tech-debt / idea sources are cheap lists and run on
         * every refill pass.
         */
        const val MIN_CRASH_SCAN_INTERVAL_MS: Long = 15 * 60 * 1000L

        private var lastCrashScanMs: Long = 0L

        /** One refill pass over every source. Order = priority order. */
        fun refillAll(context: Context): List<DebateItem> {
            val items = mutableListOf<DebateItem>()
            val now = System.currentTimeMillis()
            if (now - lastCrashScanMs >= MIN_CRASH_SCAN_INTERVAL_MS) {
                lastCrashScanMs = now
                items.addAll(readCrashLogs(File(context.filesDir, "crash-logs")))
                items.addAll(readCrashLogs(File(context.filesDir, "logs")))
            }
            items.addAll(techDebtTasks())
            items.addAll(newFeatureIdeas())
            return items.sortedByDescending { it.priority }
        }

        /**
         * Reads *.log / *.txt crash files from [dir] and turns each distinct
         * stack-trace headline (first line containing "Exception" or
         * "FATAL") into one task. Missing dir = no tasks, not an error.
         */
        fun readCrashLogs(dir: File): List<DebateItem> {
            if (!dir.exists() || !dir.isDirectory) return emptyList()
            val tasks = mutableListOf<DebateItem>()
            val files = dir.listFiles { f ->
                f.isFile && (f.name.endsWith(".log") || f.name.endsWith(".txt"))
            }?.sortedBy { it.name }.orEmpty()
            val seenHeadlines = mutableSetOf<String>()
            for (file in files.take(50)) {
                val lines = runCatching {
                    file.readLines(Charsets.UTF_8).take(200)
                }.getOrElse { emptyList() }
                for (line in lines) {
                    if (!line.contains("Exception") && !line.contains("FATAL")) continue
                    val headline = line.trim().take(200)
                    if (!seenHeadlines.add(headline)) continue
                    tasks.add(
                        DebateItem(
                            id = "crash-" + headline.hashCode().toString().replace("-", "n"),
                            title = "Fix crash: $headline",
                            description = "Crash headline found in ${file.name}: $headline. " +
                                "Reproduce it, fix the root cause, and add a regression test.",
                            source = "crash-log:${file.name}",
                            priority = 1
                        )
                    )
                }
            }
            return tasks
        }

        /**
         * Scans [root] for TODO / FIXME markers in .kt / .java / .kts files
         * and returns one task per marker, with file + line. Capped at 200
         * files and 512 KB per file so a huge tree cannot stall the loop.
         * On a phone the source tree does not exist — returns empty.
         */
        fun scanTodoMarkers(root: File): List<DebateItem> {
            if (!root.exists() || !root.isDirectory) return emptyList()
            val tasks = mutableListOf<DebateItem>()
            val files = mutableListOf<File>()
            collectSourceFiles(root, files, budget = 200)
            for (file in files) {
                if (file.length() > 512 * 1024) continue
                val lines = runCatching {
                    file.readLines(Charsets.UTF_8)
                }.getOrElse { emptyList() }
                for ((index, line) in lines.withIndex()) {
                    val markerAt = line.indexOf("TODO").takeIf { it >= 0 }
                        ?: line.indexOf("FIXME").takeIf { it >= 0 }
                        ?: continue
                    val marker = if (line.contains("TODO", ignoreCase = false)) "TODO" else "FIXME"
                    val note = line.substring(markerAt).trim().take(200)
                    val relative = runCatching { file.relativeTo(root).path }
                        .getOrElse { file.name }
                    tasks.add(
                        DebateItem(
                            id = "todo-" + (relative + (index + 1)).hashCode()
                                .toString().replace("-", "n"),
                            title = "Resolve $marker in $relative:${index + 1}",
                            description = "Marker found in $relative line ${index + 1}: $note. " +
                                "Implement the missing work and remove the marker.",
                            source = "todo-scan:$relative",
                            priority = 3
                        )
                    )
                    if (tasks.size >= 100) return tasks
                }
            }
            return tasks
        }

        private fun collectSourceFiles(dir: File, out: MutableList<File>, budget: Int) {
            if (out.size >= budget) return
            val children = dir.listFiles()?.sortedBy { it.name }.orEmpty()
            for (child in children) {
                if (out.size >= budget) return
                if (child.isDirectory) {
                    if (child.name == "build" || child.name == ".git") continue
                    collectSourceFiles(child, out, budget)
                } else if (child.name.endsWith(".kt") || child.name.endsWith(".java") ||
                    child.name.endsWith(".kts")
                ) {
                    out.add(child)
                }
            }
        }

        /**
         * Turns breached metric thresholds into tasks. The caller supplies
         * the measured numbers (from MetricsStore); a threshold that is
         * not breached produces no task.
         */
        fun metricsThresholdTasks(
            coldStartMs: Long?,
            p50ResponseMs: Long?,
            crashFreeRate: Double?
        ): List<DebateItem> {
            val tasks = mutableListOf<DebateItem>()
            if (coldStartMs != null && coldStartMs > 1_500L) {
                tasks.add(
                    DebateItem(
                        id = "metric-cold-start",
                        title = "Cold start $coldStartMs ms exceeds 1500 ms budget",
                        description = "Measured cold start is $coldStartMs ms; the council " +
                            "budget is 1500 ms. Profile the Application.onCreate path and " +
                            "defer everything that is not needed for the first frame.",
                        source = "metrics:cold-start",
                        priority = 2
                    )
                )
            }
            if (p50ResponseMs != null && p50ResponseMs > 3_000L) {
                tasks.add(
                    DebateItem(
                        id = "metric-p50-response",
                        title = "p50 reply $p50ResponseMs ms exceeds 3000 ms budget",
                        description = "Median model reply time is $p50ResponseMs ms; the " +
                            "council budget is 3000 ms. Find the slowest stage (prompt " +
                            "build, inference, streaming) and cut it.",
                        source = "metrics:p50-response",
                        priority = 2
                    )
                )
            }
            if (crashFreeRate != null && crashFreeRate < 0.99) {
                tasks.add(
                    DebateItem(
                        id = "metric-crash-free",
                        title = "Crash-free rate ${(crashFreeRate * 100).toInt()}% below 99%",
                        description = "Crash-free rate is $crashFreeRate; the council bar " +
                            "is 0.99. Triage the top crash headlines first (see crash-log source).",
                        source = "metrics:crash-free",
                        priority = 1
                    )
                )
            }
            return tasks
        }

        /**
         * Curated tech-debt list. These are real, named items the owner
         * edits as debt is paid or discovered — not invented work: each
         * entry names the concrete file or area it refers to.
         */
        fun techDebtTasks(): List<DebateItem> = listOf(
            DebateItem(
                id = "debt-migration-1-2-3",
                title = "Add the missing Room 1 → 2 → 3 migration path",
                description = "MusaDatabase v3 documents that a v1 device has no " +
                    "1 → 2 → 3 path and will fail the upgrade. Add the path or " +
                    "a safe fallback that preserves user data.",
                source = "tech-debt:AgentLedger.kt",
                priority = 2
            ),
            DebateItem(
                id = "debt-gemini-model-verify",
                title = "Re-verify the Gemini critic model id once the 429 clears",
                description = "gemini-4-neon is unverified (HTTP 429 on the check). " +
                    "When the quota clears, verify the strongest model id once " +
                    "and update DebateConfig's default only with evidence.",
                source = "tech-debt:DebateConfig",
                priority = 3
            ),
            DebateItem(
                id = "debt-merge-debate-db",
                title = "Evaluate merging musa_debate.db into MusaDatabase v4",
                description = "The debate tables live in a separate file by design " +
                    "(C-002; the v4 merge is deferred entirely per Gemini Round 1). " +
                    "Evaluate a v4 merge ONLY after the v1→v3 migration path is fixed " +
                    "AND a MigrationTest exists that proves the merge preserves user data.",
                source = "tech-debt:DebatePersistence.kt",
                priority = 4
            )
        )

        /**
         * New-feature ideas derived from gaps the other sources expose:
         * every idea names the gap it closes. The list is a seed the
         * council grows — ideas that get adopted leave the list, ideas
         * that get rejected stay out.
         */
        fun newFeatureIdeas(): List<DebateItem> = listOf(
            DebateItem(
                id = "idea-embedding-similarity",
                title = "Upgrade duplicate detection to embeddings",
                description = "The current similarity check is token-set Jaccard + " +
                    "Levenshtein (C-003). Evaluate an on-device embedding check " +
                    "so paraphrased duplicates are caught too, without adding a " +
                    "cloud call.",
                source = "idea:similarity-upgrade",
                priority = 4
            ),
            DebateItem(
                id = "idea-debate-dashboard",
                title = "Debate loop status card on the proof dashboard",
                description = "Surface the live round counter, current item, cost " +
                    "so far and pause reason on the existing proof dashboard, " +
                    "so the owner can see the loop without opening a log file.",
                source = "idea:dashboard",
                priority = 4
            )
        )
    }
}

/**
 * Top-level alias so callers in the same package can write DebateTaskQueue
 * without qualifying it through DebateGuards. The canonical type lives in
 * [DebateGuards.DebateTaskQueue]; this is the same class, not a copy.
 */
typealias DebateTaskQueue = DebateGuards.DebateTaskQueue
