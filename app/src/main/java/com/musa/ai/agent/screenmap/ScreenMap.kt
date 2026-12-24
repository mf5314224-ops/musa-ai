package com.musa.ai.agent.screenmap

import java.io.File
import java.security.MessageDigest

/**
 * Stage 1 of the Sico-GUI plan (approved by Mahmoud, 2026-12-24):
 * a light, on-device screen-map / experience memory for the agent.
 *
 * What it learns, from steps the agent already executed and verified:
 *  - screens it has seen (package + a hash of the important visible
 *    labels — never a screenshot, never the full screen text),
 *  - the important buttons/labels on each screen,
 *  - which action was taken there and which screen it led to,
 *  - how often that step succeeded / failed, and when it was last seen.
 *
 * Privacy rules enforced here, not by callers:
 *  - No screenshots anywhere. A screen is only a 16-hex SHA-256
 *    fingerprint of package + sanitized labels.
 *  - Stored labels are short button-like texts only (<= 40 chars):
 *    long texts, digit-heavy texts, e-mails, URLs, long digit runs
 *    (codes / phone numbers) and password/OTP labels are dropped.
 *  - Typed text is NEVER stored: a TYPE action records no payload.
 *  - Everything stays in app-private storage on the phone. Nothing in
 *    this file sends anything anywhere. [ScreenMapStore.plannerHintText]
 *    exists for a future planner, but wiring it into a CLOUD prompt
 *    would send on-device labels off the phone — that needs Mahmoud's
 *    explicit approval first and is deliberately not done in stage 1.
 *
 * Pure Kotlin + java.io only (no Android imports), so it unit-tests on
 * the JVM and adds no Room migration risk to the existing database.
 */

enum class ScreenActionKind { OPEN_APP, TAP, TYPE, SCROLL }

/**
 * One executed step. [targetLabel] is the button/app label for TAP and
 * OPEN_APP; it is forced to null for TYPE and SCROLL by the store.
 */
data class ScreenAction(
    val kind: ScreenActionKind,
    val targetLabel: String? = null
)

/** What the executor observed around one executed step. */
data class ScreenObservation(
    val packageName: String?,
    val visibleTexts: List<String>,
    val action: ScreenAction,
    val destinationPackageName: String? = null,
    val destinationTexts: List<String> = emptyList(),
    val success: Boolean,
    /** Short machine code, e.g. NOT_FOUND / NO_CHANGE / NO_FIELD. */
    val failureCode: String? = null,
    val atMs: Long = System.currentTimeMillis()
)

data class ScreenNode(
    val fingerprint: String,
    val packageName: String?,
    /** Sanitized important labels seen on this screen (<= 30). */
    val elements: List<String>,
    val visitCount: Int,
    val firstSeenMs: Long,
    val lastSeenMs: Long
)

data class ScreenEdge(
    val fromFingerprint: String,
    val action: ScreenAction,
    /** Null when the step failed before reaching a known screen. */
    val toFingerprint: String?,
    val successCount: Int,
    val failureCount: Int,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val lastSuccess: Boolean,
    val lastFailureCode: String?
) {
    val attempts: Int get() = successCount + failureCount
    val successRate: Double
        get() = if (attempts == 0) 0.0 else successCount.toDouble() / attempts
}

/** A known next step from a screen, ranked for the planner. */
data class ScreenSuggestion(
    val action: ScreenAction,
    val destinationFingerprint: String?,
    /** Important labels of the destination screen, if known. */
    val destinationElements: List<String>,
    val successCount: Int,
    val failureCount: Int,
    val successRate: Double,
    /** True when this step mostly failed here before — prefer others. */
    val avoid: Boolean,
    val lastSeenMs: Long
)

data class ScreenMapStats(
    val screenCount: Int,
    val edgeCount: Int,
    val totalSuccess: Int,
    val totalFailure: Int
)

/** Recording side, injected into the executor. Must never throw. */
interface ScreenMapRecorder {
    /** Returns true when the observation was stored. */
    fun record(observation: ScreenObservation): Boolean
}

object ScreenFingerprint {
    private val blockedWords = listOf(
        "password", "otp", "كلمة المرور", "كلمه المرور", "رمز التحقق", "كود التحقق"
    )
    private val longDigitRun = Regex("\\d{6,}")

    /**
     * Keep only short, button-like labels. This is both the privacy
     * filter and the stability filter: clocks, counters, message
     * bodies and codes change every visit and would fragment the map.
     */
    fun sanitizeElements(texts: List<String>, maxElements: Int = 30): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in texts) {
            if (out.size >= maxElements) break
            val label = sanitizeLabel(raw, maxLength = 40) ?: continue
            out.add(label)
        }
        return out.toList()
    }

    fun sanitizeLabel(raw: String?, maxLength: Int = 60): String? {
        val label = raw
            ?.replace(Regex("[\\u001C-\\u001F\\n\\r\\t]"), " ")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            .orEmpty()
        if (label.isEmpty() || label.length > maxLength) return null
        if (label.contains('@') || label.contains("http", ignoreCase = true)) return null
        if (longDigitRun.containsMatchIn(label)) return null
        val digits = label.count { it.isDigit() }
        if (digits * 2 > label.length) return null
        if (blockedWords.any { label.contains(it, ignoreCase = true) }) return null
        return label
    }

    /**
     * 16-hex SHA-256 of package + sorted sanitized labels (same
     * 16-char convention as AgentLedger idempotency keys). Null when
     * there is nothing to fingerprint (no package and no labels).
     */
    fun of(packageName: String?, visibleTexts: List<String>): String? {
        val elements = sanitizeElements(visibleTexts)
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() && elements.isEmpty()) return null
        val canonical = pkg + "\n" + elements.map { it.lowercase() }.sorted().joinToString("\n")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }
}

/**
 * The screen-map store. [file] null = in-memory only (tests); on the
 * phone it is a small file in app-private storage, rewritten atomically
 * (tmp + rename) after each recorded step. Bounded: at most
 * [maxScreens] screens and [maxEdges] edges, least-recently-seen first
 * out. All public methods are synchronized and never throw.
 */
class ScreenMapStore(
    private val file: File? = null,
    private val maxScreens: Int = 300,
    private val maxEdges: Int = 1000
) : ScreenMapRecorder {

    private val screens = LinkedHashMap<String, ScreenNode>()
    private val edges = LinkedHashMap<String, ScreenEdge>()

    init {
        load()
    }

    override fun record(observation: ScreenObservation): Boolean = synchronized(this) {
        try {
            recordLocked(observation)
        } catch (e: Exception) {
            false
        }
    }

    private fun recordLocked(observation: ScreenObservation): Boolean {
        val from = ScreenFingerprint.of(observation.packageName, observation.visibleTexts)
            ?: return false
        val action = sanitizeAction(observation.action)
        val to = ScreenFingerprint.of(
            observation.destinationPackageName, observation.destinationTexts
        )
        val now = observation.atMs

        upsertScreen(
            fingerprint = from,
            packageName = observation.packageName?.trim()?.ifEmpty { null },
            elements = ScreenFingerprint.sanitizeElements(observation.visibleTexts),
            now = now
        )
        if (to != null) {
            upsertScreen(
                fingerprint = to,
                packageName = observation.destinationPackageName?.trim()?.ifEmpty { null },
                elements = ScreenFingerprint.sanitizeElements(observation.destinationTexts),
                now = now
            )
        }

        val key = edgeKey(from, action)
        val old = edges[key]
        edges[key] = ScreenEdge(
            fromFingerprint = from,
            action = action,
            // Only a success learns the destination; a failure keeps
            // the destination an earlier success already proved.
            toFingerprint = if (observation.success) {
                to ?: old?.toFingerprint
            } else {
                old?.toFingerprint
            },
            successCount = (old?.successCount ?: 0) + if (observation.success) 1 else 0,
            failureCount = (old?.failureCount ?: 0) + if (observation.success) 0 else 1,
            firstSeenMs = old?.firstSeenMs ?: now,
            lastSeenMs = now,
            lastSuccess = observation.success,
            lastFailureCode = if (observation.success) {
                old?.lastFailureCode
            } else {
                observation.failureCode?.take(32)
            }
        )
        prune(keepFingerprint = from)
        save()
        return true
    }

    private fun sanitizeAction(action: ScreenAction): ScreenAction = when (action.kind) {
        // Typed content is private and useless as a map label.
        ScreenActionKind.TYPE, ScreenActionKind.SCROLL ->
            ScreenAction(action.kind, null)
        ScreenActionKind.TAP, ScreenActionKind.OPEN_APP ->
            ScreenAction(action.kind, ScreenFingerprint.sanitizeLabel(action.targetLabel))
    }

    private fun upsertScreen(
        fingerprint: String,
        packageName: String?,
        elements: List<String>,
        now: Long
    ) {
        val old = screens[fingerprint]
        screens[fingerprint] = ScreenNode(
            fingerprint = fingerprint,
            packageName = packageName ?: old?.packageName,
            elements = if (elements.isNotEmpty()) elements else old?.elements ?: emptyList(),
            visitCount = (old?.visitCount ?: 0) + 1,
            firstSeenMs = old?.firstSeenMs ?: now,
            lastSeenMs = now
        )
    }

    private fun prune(keepFingerprint: String) {
        while (screens.size > maxScreens) {
            val victim = screens.values
                .filter { it.fingerprint != keepFingerprint }
                .minByOrNull { it.lastSeenMs } ?: break
            screens.remove(victim.fingerprint)
            val dead = edges.values
                .filter {
                    it.fromFingerprint == victim.fingerprint ||
                        it.toFingerprint == victim.fingerprint
                }
                .map { edgeKey(it.fromFingerprint, it.action) }
            dead.forEach { edges.remove(it) }
        }
        while (edges.size > maxEdges) {
            val victim = edges.values.minByOrNull { it.lastSeenMs } ?: break
            edges.remove(edgeKey(victim.fromFingerprint, victim.action))
        }
    }

    // ------------------------------------------------------------- query

    /** The known screen matching this package + visible texts, if any. */
    fun screenFor(packageName: String?, visibleTexts: List<String>): ScreenNode? =
        synchronized(this) {
            val fp = ScreenFingerprint.of(packageName, visibleTexts) ?: return null
            screens[fp]
        }

    fun knownScreens(packageName: String): List<ScreenNode> = synchronized(this) {
        screens.values
            .filter { it.packageName == packageName }
            .sortedByDescending { it.lastSeenMs }
    }

    /**
     * Known next steps from the current screen, best first: steps that
     * worked here before rank above untried/failed ones, and steps that
     * mostly failed are flagged [ScreenSuggestion.avoid] instead of
     * being hidden (the planner may still need them). [goalKeywords]
     * boosts steps whose label or destination mentions the goal.
     */
    fun suggestionsFor(
        packageName: String?,
        visibleTexts: List<String>,
        goalKeywords: List<String> = emptyList(),
        limit: Int = 8
    ): List<ScreenSuggestion> = synchronized(this) {
        val fp = ScreenFingerprint.of(packageName, visibleTexts)
            ?: return emptyList()
        val keywords = goalKeywords.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        edges.values
            .filter { it.fromFingerprint == fp }
            .map { edge ->
                val destination = edge.toFingerprint?.let { screens[it] }
                ScreenSuggestion(
                    action = edge.action,
                    destinationFingerprint = edge.toFingerprint,
                    destinationElements = destination?.elements ?: emptyList(),
                    successCount = edge.successCount,
                    failureCount = edge.failureCount,
                    successRate = edge.successRate,
                    avoid = edge.failureCount >= 2 && edge.successRate < 0.34,
                    lastSeenMs = edge.lastSeenMs
                )
            }
            .sortedWith(
                compareBy<ScreenSuggestion> { it.avoid }
                    .thenByDescending { suggestion ->
                        if (keywords.isEmpty()) 0 else {
                            val haystack = (
                                (suggestion.action.targetLabel ?: "") + " " +
                                    suggestion.destinationElements.joinToString(" ")
                                ).lowercase()
                            keywords.count { haystack.contains(it) }
                        }
                    }
                    .thenByDescending { it.successRate }
                    .thenByDescending { it.successCount }
                    .thenByDescending { it.lastSeenMs }
            )
            .take(limit)
    }

    /**
     * Shortest known-good path between two screens (BFS over edges that
     * succeeded at least once). Empty when no proven path exists.
     */
    fun findPath(fromFingerprint: String, toFingerprint: String): List<ScreenAction> =
        synchronized(this) {
            if (fromFingerprint == toFingerprint) return emptyList()
            val visited = mutableSetOf(fromFingerprint)
            val queue = ArrayDeque<Pair<String, List<ScreenAction>>>()
            queue.add(fromFingerprint to emptyList())
            while (queue.isNotEmpty()) {
                val (current, path) = queue.removeFirst()
                for (edge in edges.values) {
                    if (edge.fromFingerprint != current || edge.successCount == 0) continue
                    val next = edge.toFingerprint ?: continue
                    val nextPath = path + edge.action
                    if (next == toFingerprint) return nextPath
                    if (visited.add(next)) queue.add(next to nextPath)
                }
            }
            emptyList()
        }

    /**
     * Compact hint lines for a planner, e.g.
     * `TAP «بحث» (نجحت 3 من 4)`. Contains on-device labels: use it for
     * the LOCAL planner, or only send it to a cloud planner after
     * Mahmoud explicitly approves labels leaving the phone.
     */
    fun plannerHintText(
        packageName: String?,
        visibleTexts: List<String>,
        goalKeywords: List<String> = emptyList(),
        limit: Int = 5
    ): String {
        val suggestions = suggestionsFor(packageName, visibleTexts, goalKeywords, limit)
        if (suggestions.isEmpty()) return ""
        return suggestions.joinToString("\n") { s ->
            val label = s.action.targetLabel?.let { " «$it»" } ?: ""
            val dest = s.destinationElements.take(3)
                .takeIf { it.isNotEmpty() }
                ?.joinToString("، ", prefix = " -> شاشة فيها: ") ?: ""
            val warn = if (s.avoid) " (غالبًا بتفشل هنا، جرّب غيرها)" else ""
            "${s.action.kind.name}$label (نجحت ${s.successCount} من " +
                "${s.successCount + s.failureCount})$dest$warn"
        }
    }

    fun stats(): ScreenMapStats = synchronized(this) {
        ScreenMapStats(
            screenCount = screens.size,
            edgeCount = edges.size,
            totalSuccess = edges.values.sumOf { it.successCount },
            totalFailure = edges.values.sumOf { it.failureCount }
        )
    }

    /** Forget everything (for a future "clear experience" setting). */
    fun clear() {
        synchronized(this) {
            screens.clear()
            edges.clear()
            save()
        }
    }

    // ------------------------------------------------------- persistence
    // Same separator convention as SharedPrefsWorkspaceStore:
    // fields \u001F, element lists \u001E, one record per line.
    // Labels are sanitized of separators before they ever get here.

    private fun edgeKey(from: String, action: ScreenAction): String =
        from + "|" + action.kind.name + "|" + (action.targetLabel?.lowercase() ?: "")

    private fun load() {
        val f = file ?: return
        try {
            if (!f.exists()) return
            val lines = f.readLines(Charsets.UTF_8)
            if (lines.firstOrNull() != HEADER) return
            for (line in lines.drop(1)) {
                if (line.isBlank()) continue
                val p = line.split(FIELD)
                try {
                    when (p.getOrNull(0)) {
                        "S" -> if (p.size >= 7) {
                            val node = ScreenNode(
                                fingerprint = p[1],
                                packageName = p[2].ifEmpty { null },
                                elements = p[3].split(ELEMENT).filter { it.isNotEmpty() },
                                visitCount = p[4].toInt(),
                                firstSeenMs = p[5].toLong(),
                                lastSeenMs = p[6].toLong()
                            )
                            screens[node.fingerprint] = node
                        }
                        "E" -> if (p.size >= 11) {
                            val edge = ScreenEdge(
                                fromFingerprint = p[1],
                                action = ScreenAction(
                                    kind = ScreenActionKind.valueOf(p[2]),
                                    targetLabel = p[3].ifEmpty { null }
                                ),
                                toFingerprint = p[4].ifEmpty { null },
                                successCount = p[5].toInt(),
                                failureCount = p[6].toInt(),
                                firstSeenMs = p[7].toLong(),
                                lastSeenMs = p[8].toLong(),
                                lastSuccess = p[9].toBoolean(),
                                lastFailureCode = p[10].ifEmpty { null }
                            )
                            edges[edgeKey(edge.fromFingerprint, edge.action)] = edge
                        }
                    }
                } catch (e: Exception) {
                    // One corrupt line must not lose the whole map.
                }
            }
        } catch (e: Exception) {
            screens.clear()
            edges.clear()
        }
    }

    private fun save() {
        val f = file ?: return
        try {
            val body = buildString {
                append(HEADER).append('\n')
                for (s in screens.values) {
                    append(
                        listOf(
                            "S", s.fingerprint, s.packageName ?: "",
                            s.elements.joinToString(ELEMENT),
                            s.visitCount.toString(),
                            s.firstSeenMs.toString(), s.lastSeenMs.toString()
                        ).joinToString(FIELD)
                    ).append('\n')
                }
                for (e in edges.values) {
                    append(
                        listOf(
                            "E", e.fromFingerprint, e.action.kind.name,
                            e.action.targetLabel ?: "", e.toFingerprint ?: "",
                            e.successCount.toString(), e.failureCount.toString(),
                            e.firstSeenMs.toString(), e.lastSeenMs.toString(),
                            e.lastSuccess.toString(), e.lastFailureCode ?: ""
                        ).joinToString(FIELD)
                    ).append('\n')
                }
            }
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(body, Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(body, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            // Experience memory is best-effort: a failed save must
            // never break the step the user actually asked for.
        }
    }

    private companion object {
        const val HEADER = "SCREENMAP1"
        const val FIELD = "\u001F"
        const val ELEMENT = "\u001E"
    }
}
