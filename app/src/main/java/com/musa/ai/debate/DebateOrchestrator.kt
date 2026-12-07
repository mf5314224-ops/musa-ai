package com.musa.ai.debate

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.musa.ai.ConversationMode
import com.musa.ai.GenerationConfig
import com.musa.ai.GenerationUpdate
import com.musa.ai.LlmEngineRepository
import com.musa.ai.ModelInfo
import com.musa.ai.debate.DebateGuards.CostGuard
import com.musa.ai.debate.DebateGuards.RoundCap
import com.musa.ai.debate.DebateGuards.SimilarityChecker
import com.musa.ai.debate.DebateGuards.TemperaturePolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

// ============================================================================
// C-001 — DebateOrchestrator: the infinite debate loop core
// ----------------------------------------------------------------------------
// Number:       C-001
// Title:        DebateOrchestrator — infinite debate loop core
// Path:         app/src/main/java/com/musa/ai/debate/DebateOrchestrator.kt
// Problem:      Musa AI must improve itself continuously, forever, without a
//               human pressing "run again" after every item and without ever
//               reaching a "work finished" state. The loop has to survive
//               process death (resume point in Room, see C-002), call the two
//               external critics through the middleman server (the app must
//               never hold API keys), record all three council positions on
//               every round, and stop ONLY on an explicit owner stop.
// Dependencies: OkHttp 4.12.0 (already in the app — used for the middleman
//               client), kotlinx-coroutines-android 1.8.1 (already in the
//               app), org.json (part of the Android SDK, no new dependency),
//               C-002 DebateStore (resume point + debate log),
//               C-003 DebateGuards (similarity, round cap, temperature,
//               cost guard, task refill).
// Round 2 revision (2026-12-06): ChatGPT Round 1 critique merged per
// Musa's decision. CONTINUOUS mode stays the owner-ordered default; BATCH
// mode is an available option (C-008). The single requestStop() is replaced
// by three stop modes (C-004). Cost is split confirmed/unknown with a
// default stop on unknown cost (C-005). The debate log is human-readable
// by default (C-007); JSON is an advanced export only. No critic-suggested
// change is applied without per-change owner review (C-009). Endpoint
// contract (§2 of the design doc) unchanged. Gemini's Round 1
// critique arrived 2026-12-06 and its 9 flaws are fixed in this
// second Round 2 pass (see the fix list above); the three Gemini
// questions are closed, not pending.
// Gemini Round 1 fixes (2026-12-06, second Round 2 pass) — every flaw
// in gemini_council_round1_reply.md is fixed in this file unless noted:
// (1) start() now loads the Room resume point and restores the current
// item, the round inside the item, the total round counter and the cost
// state before the loop begins (restoreFromResumePoint). (2) RoundResult
// now carries the MergedDecision, and persistAfterRound() writes all
// three council positions from it — never null by construction.
// (3) The loop uses peek(), not next(): the current item stays the head
// of the queue until its 5 rounds are done; only then is it removed
// (DebateTaskQueue.remove). (4) MiddlemanCriticClient runs its blocking
// OkHttp call on Dispatchers.IO. (5) CostGuard and DebateCostTracker
// restore their totals from Room on start (see 1). (7) An empty queue
// backs off exponentially (5s → 30min cap, maxIdleBackoffMs) instead
// of scanning the filesystem every 5s; the crash-log scan itself is
// throttled to once per 15 min (C-003). (8) propose() now takes a
// ProposalGenerator: when the app wires the local model
// (LocalModelProposalGenerator over LlmEngineRepository) the proposal
// is a real model generation; when no generator is wired the fixed
// template is used and the round is labelled template-fallback in the
// log — the template is never presented as a model proposal. (9) A
// DebateWatchers component (thermal + battery + connectivity, at the
// end of this file) pauses the loop on OVERHEAT / BATTERY_LOW /
// NETWORK_LOST and the loop auto-resumes when conditions clear.
// (6) is fixed in C-002 (DebatePersistence.kt): 5h foreground windows
// under Android 14's 6h/24h dataSync cap, singleton DebateStore, the
// background-start catch, and the live notification.
// Test:         Unit test with a fake CriticClient (returns canned
//               critiques), a fake CodeApplier and a fake TestRunner:
//               run three rounds, assert the resume point advances after
//               every round, assert the merged decision records all three
//               positions, assert requestStopNow() ends the loop
//               immediately (in-flight external call finishes first — see
//               C-004 honesty note), assert requestStopAfterRound() ends
//               it after the current round, assert pause()/resume() keep
//               state, assert a duplicate proposal is rejected by the
//               similarity guard and reworded, assert BATCH mode stops
//               cleanly when its defined list is done, assert an unknown
//               cost blocks new cloud calls by default (C-005), and assert
//               no code change is applied before the owner approves it
//               in the change-review gate (C-009). On-device: run with the
//               middleman server in staging and confirm one full round
//               lands in the debate log with real usage fields.
//               Gemini-fix tests: kill the process mid-item and restart —
//               assert the loop resumes the SAME item at round N+1 with
//               the total counter intact (flaw 1); assert the Room log
//               row for a round carries all three positions, never null
//               (flaw 2); run 6 rounds on one item and assert the item
//               changes only after round 5 (flaw 3); restart after a
//               known-cost round and assert the ceiling still counts it
//               (flaw 5); drain the queue and assert the idle delay
//               grows 5s → 10s → 20s … capped at 30 min and the crash-log
//               scan runs at most once per 15 min (flaw 7); with a fake
//               ProposalGenerator assert the proposal is the generated
//               text, and without one assert the round note says
//               template-fallback (flaw 8); with a fake watcher assert a
//               thermal trip pauses with OVERHEAT and clears on recovery
//               (flaw 9).
// Security / performance note: No API key, token, or credential-bearing URL
//               is stored or sent by this file. The only network calls go to
//               the owner-supplied middleman base URL over HTTPS; the
//               server holds the real provider keys. Cost is NEVER invented:
//               it comes from the server response usage fields, and is
//               recorded as null/unknown when the server omits usage.
//               One round performs at most two critic calls plus local file
//               work; the loop yields (delay) between rounds so it never
//               busy-spins, and pauses instead of terminating on budget,
//               heat, battery, or network loss.
// Impact (numbers): one round = 2 critic calls; target round time
//               < 120 s wall-clock on a healthy network; resume-point write
//               after every round (< 5 ms Room write); zero lost rounds on
//               process death (resume point + log are durable before the
//               next round starts); owner stop is honoured within one round.
// ============================================================================

/** Lifecycle state of the debate loop, observable from the UI. */
enum class DebateStatus {
    IDLE, RUNNING, PAUSED, STOPPED, STOPPING, BATCH_COMPLETE
}

/** Why the loop paused. Pause is never termination — it auto-resumes. */
enum class PauseReason {
    NONE, COST_CEILING, UNKNOWN_COST, NETWORK_LOST, BATTERY_LOW, OVERHEAT, OWNER_PAUSE,
    /** The Android 14 dataSync foreground window (6h/24h cap) ended. The worker re-arms the loop after the cooldown — this pause never auto-resumes in-process. */
    FOREGROUND_WINDOW
}

/** One unit of work for the council. Produced by the task queue (C-003). */
data class DebateItem(
    val id: String,
    val title: String,
    val description: String,
    val source: String,
    val priority: Int
)

/** A single critic's verdict on one proposal. Cost is null when unknown. */
data class CritiqueResult(
    val critic: String, // "gemini" | "chatgpt"
    val model: String,
    val verdict: String, // APPROVE | REVISE | REJECT
    val critique: String,
    val suggestions: List<String>,
    val costUsd: Double?,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val requestId: String?
)

/**
 * The merged council decision. Council rule: no solution is adopted before
 * all three members have weighed in — so all three positions are recorded
 * here, every round, even when two of them agree.
 */
data class MergedDecision(
    val itemId: String,
    val round: Int,
    val musaPosition: String,
    val geminiPosition: String,
    val chatGptPosition: String,
    val decision: String, // ADOPT | ADOPT_WITH_CHANGES | REJECT
    val changes: List<String>,
    val codeChanges: List<CodeChange>
)

/** One concrete source edit produced by the merge step. */
data class CodeChange(
    val relativePath: String,
    val oldText: String,
    val newText: String
)

/** Outcome of a single round, written to the debate log (C-002). */
data class RoundResult(
    val itemId: String,
    val round: Int,
    val decision: String,
    val testsPassed: Boolean,
    val testDetail: String,
    val totalCostUsd: Double?,
    val durationMs: Long,
    val note: String,
    /**
     * The merged council decision for this round (Gemini Round 1
     * flaw 2). The log writer persists all three positions from here —
     * a round without a merged decision cannot be recorded as if the
     * council had spoken. Null only when the round failed before the
     * merge step ran.
     */
    val mergedDecision: MergedDecision? = null
)

/** Runtime configuration. The middleman base URL has NO default. */
data class DebateConfig(
    /** Base URL of the owner-run middleman server, e.g. https://debate.example.workers.dev — no default, no credentials in it. */
    val middlemanBaseUrl: String,
    /**
     * Gemini critic model id. ⚠️ gemini-4-neon is UNVERIFIED (a verification
     * call returned HTTP 429; do NOT call the Gemini API again to check).
     * Default is the strongest VERIFIED model in the project's Gemini pool
     * (gemini-3.5-flash-lite, gemini-2.5-flash, gemini-3.8-flash).
     */
    val geminiModel: String = "gemini-3.8-flash",
    /** ChatGPT critic model id — supplied by the caller, never defaulted here. */
    val chatGptModel: String,
    /** Milliseconds to wait between rounds so the loop never busy-spins. */
    val idleDelayMs: Long = 5_000L,
    /**
     * Maximum wait when the queue is empty even after refill (Gemini
     * Round 1 flaw 7). Empty-queue waits back off exponentially from
     * [idleDelayMs] (5s, 10s, 20s, …) up to this cap — the old code
     * waited a flat 5s and re-scanned the filesystem forever. The cap
     * is 30 minutes: long enough to stop burning battery and I/O, short
     * enough that new crash logs are picked up within half an hour.
     */
    val maxIdleBackoffMs: Long = 30 * 60 * 1000L,
    /** Milliseconds to wait before retrying a failed critic call. */
    val retryDelayMs: Long = 10_000L,
    /** Maximum critic-call attempts per critic per round (then the round is recorded as failed and the loop moves on). */
    val maxCriticAttempts: Int = 3,
    /**
     * Debate mode (C-008). CONTINUOUS is the owner-ordered default: the
     * loop never ends and refills its queue. BATCH runs a defined list
     * and stops cleanly when it is done; it never refills.
     */
    val mode: DebateMode = DebateMode.CONTINUOUS,
    /**
     * Cost ceiling in USD, picked by the owner BEFORE starting (C-005).
     * Caveat, shown to the owner at pick time: the ceiling cannot be
     * guaranteed when a provider omits cost data — unknown costs are
     * tracked separately and, by default, block new cloud calls.
     */
    val costCeilingUsd: Double? = null,
    /** Default-stop on unknown cost (C-005): true = block new cloud calls when a call's cost is unknown. */
    val stopOnUnknownCost: Boolean = true
)

/** A critic reachable through the middleman server. */
interface CriticClient {
    suspend fun critique(
        critic: String,
        model: String,
        item: DebateItem,
        round: Int,
        proposal: String,
        temperature: Double
    ): CritiqueResult
}

/**
 * Real middleman client over OkHttp. Endpoint contract (see the design doc):
 * POST {baseUrl}/v1/debate/critique with JSON
 * {critic, model, itemId, round, proposal, temperature}; the server replies
 * {critic, model, verdict, critique, suggestions[], usage:{promptTokens,
 * completionTokens, totalTokens, costUsd|null, currency}, requestId}.
 * No Authorization header is sent from the app — the server holds the
 * provider keys and enforces its own rate limits. HTTP 429 / 5xx are
 * retried with backoff by the caller; a 4xx (other than 429) is a
 * permanent failure for that round. Cost is taken ONLY from
 * usage.costUsd; when the server omits it, costUsd stays null.
 */
class MiddlemanCriticClient(
    private val baseUrl: String,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) : CriticClient {

    override suspend fun critique(
        critic: String,
        model: String,
        item: DebateItem,
        round: Int,
        proposal: String,
        temperature: Double
    ): CritiqueResult {
        val requestJson = JSONObject().apply {
            put("critic", critic)
            put("model", model)
            put("itemId", item.id)
            put("round", round)
            put("proposal", proposal)
            put("temperature", temperature)
        }
        val body = requestJson.toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/v1/debate/critique")
            .post(body)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()
        // Gemini Round 1 flaw 4: the blocking OkHttp call (.execute(),
        // up to 240s with the 120s read timeout) runs on
        // Dispatchers.IO — never on the caller's thread (Default/Main).
        // The response body is read here too, so the whole network
        // round-trip stays off the loop's thread.
        return withContext(Dispatchers.IO) {
            val response = httpClient.newCall(request).execute()
            response.use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw MiddlemanException(
                        "Middleman ${res.code} for critic=$critic item=${item.id}: " +
                            raw.take(500)
                    )
                }
                val json = JSONObject(raw)
                val usage = if (json.has("usage") && !json.isNull("usage")) {
                    json.getJSONObject("usage")
                } else {
                    null
                }
                val suggestions = mutableListOf<String>()
                if (json.has("suggestions") && !json.isNull("suggestions")) {
                    val arr = json.getJSONArray("suggestions")
                    for (i in 0 until arr.length()) suggestions.add(arr.optString(i))
                }
                CritiqueResult(
                    critic = json.optString("critic", critic),
                    model = json.optString("model", model),
                    verdict = json.optString("verdict", "REVISE").uppercase(),
                    critique = json.optString("critique", ""),
                    suggestions = suggestions,
                    costUsd = usage?.let {
                        if (it.has("costUsd") && !it.isNull("costUsd")) it.getDouble("costUsd") else null
                    },
                    promptTokens = usage?.let {
                        if (it.has("promptTokens") && !it.isNull("promptTokens")) it.getInt("promptTokens") else null
                    },
                    completionTokens = usage?.let {
                        if (it.has("completionTokens") && !it.isNull("completionTokens")) it.getInt("completionTokens") else null
                    },
                    requestId = if (json.has("requestId") && !json.isNull("requestId")) {
                        json.getString("requestId")
                    } else {
                        null
                    }
                )
            }
        }
    }
}

class MiddlemanException(message: String) : Exception(message)

/**
 * Generates Musa's proposal for one debate item (Gemini Round 1
 * flaw 8). The old propose() built a fixed template and never called
 * Musa's local model — this interface is the seam where a real model
 * generation plugs in. The orchestrator takes an optional generator;
 * when none is wired, the template fallback runs and the round is
 * labelled template-fallback in the log (see [DebateOrchestrator]).
 */
fun interface ProposalGenerator {
    /**
     * Generates one proposal for [item]. [temperature] is the
     * council's escalated temperature for this round — the local
     * engine's sampler comes from GenerationConfig, so a generator
     * that cannot apply the temperature must say so in its docs and
     * ignore it rather than pretend. Throws when no proposal can be
     * produced (no model loaded, empty reply); the orchestrator then
     * falls back to the template and records the fallback.
     */
    suspend fun generateProposal(item: DebateItem, temperature: Double): String
}

/**
 * Real proposal generator over the on-device model. Collects one
 * [LlmEngineRepository.generateFlow] stream (CHAT mode, no tools — a
 * proposal is a chat reply, not an agent action) and returns the final
 * visible text. Thinking stays OFF for proposals: a proposal must be
 * short and deterministic, and thinking would burn the output budget
 * on reasoning instead of the proposal itself.
 *
 * [modelProvider] supplies the loaded model (or null when none is
 * loaded) — model selection is owned by the app layer, so this class
 * never guesses which model to use. When the provider returns null,
 * or the model is not loaded, or the reply comes back empty, the
 * generator throws and the orchestrator falls back to the template
 * (labelled as such). The council temperature is NOT applied to the
 * local sampler — GenerationConfig.STAGE_1 owns the sampler, and
 * pretending otherwise would be dishonest; temperature still drives
 * the critics (see the merge step).
 */
class LocalModelProposalGenerator(
    private val repository: LlmEngineRepository,
    private val modelProvider: () -> ModelInfo?
) : ProposalGenerator {

    override suspend fun generateProposal(item: DebateItem, temperature: Double): String {
        val model = modelProvider()
            ?: throw IllegalStateException("No local model selected for proposal generation.")
        if (!repository.isLoaded(model.id)) {
            throw IllegalStateException("Local model ${model.id} is not loaded; cannot generate a proposal.")
        }
        val prompt = buildString {
            append("You are Musa, the on-device engineer improving your own app. ")
            append("Propose the smallest complete fix for this item, naming the concrete ")
            append("files and functions that change and the test that proves it. ")
            append("One proposal only, no preamble. ")
            append("Item ${item.id}: ${item.title}. ${item.description} ")
            append("Source: ${item.source}. Priority ${item.priority}.")
        }
        var finalText = ""
        repository.generateFlow(
            model = model,
            prompt = prompt,
            thinkingEnabled = false,
            mode = ConversationMode.CHAT,
            generationConfig = GenerationConfig.STAGE_1
        ).collect { update ->
            when (update) {
                is GenerationUpdate.Token -> finalText = update.fullText
                is GenerationUpdate.Done -> finalText = update.finalText.ifEmpty { finalText }
                // CI #116: 'when' must be exhaustive — proposal generation
                // runs with thinking off, so ThinkingActive carries no text.
                is GenerationUpdate.ThinkingActive -> { /* nothing to collect */ }
            }
        }
        val text = finalText.trim()
        if (text.isEmpty()) {
            throw IllegalStateException("Local model returned an empty proposal for ${item.id}.")
        }
        return text
    }
}

/** Applies merged code changes to the working tree. */
interface CodeApplier {
    /** Applies every change; returns one result line per change. */
    fun apply(changes: List<CodeChange>): List<String>
}

/**
 * Real search/replace applier over a root directory. Each change replaces
 * the FIRST exact occurrence of oldText in the named file; a change whose
 * oldText is absent is reported, not silently skipped, and the file is
 * left untouched. This is the on-device code step: the orchestrator never
 * pretends a change was applied when it was not.
 */
class SearchReplaceFileApplier(private val rootDir: File) : CodeApplier {
    override fun apply(changes: List<CodeChange>): List<String> {
        val results = mutableListOf<String>()
        for (change in changes) {
            val file = File(rootDir, change.relativePath)
            if (!file.exists()) {
                results.add("SKIP ${change.relativePath}: file does not exist")
                continue
            }
            val content = file.readText(Charsets.UTF_8)
            if (!content.contains(change.oldText)) {
                results.add("SKIP ${change.relativePath}: oldText not found")
                continue
            }
            file.writeText(content.replaceFirst(change.oldText, change.newText), Charsets.UTF_8)
            results.add("APPLIED ${change.relativePath}")
        }
        return results
    }
}

/** Runs the test step for one round. */
interface TestRunner {
    suspend fun runTests(changedFiles: List<String>): TestOutcome
}

data class TestOutcome(val passed: Boolean, val detail: String)

/**
 * Real on-device test step: brace-balance + forbidden-marker scan over the
 * changed files. This is a fast local gate, NOT the full Gradle suite —
 * the full `./gradlew test` suite runs in CI / on the build machine and
 * its result is recorded in the debate log by the caller. A file that
 * fails the local gate fails the round.
 */
class OnDeviceTestRunner(private val rootDir: File) : TestRunner {
    override suspend fun runTests(changedFiles: List<String>): TestOutcome {
        if (changedFiles.isEmpty()) {
            return TestOutcome(true, "No files changed; nothing to test locally.")
        }
        val failures = mutableListOf<String>()
        for (relativePath in changedFiles) {
            val file = File(rootDir, relativePath)
            if (!file.exists()) {
                failures.add("$relativePath: missing after code step")
                continue
            }
            val text = file.readText(Charsets.UTF_8)
            if (text.contains("TODO") || text.contains("FIXME")) {
                failures.add("$relativePath: contains TODO/FIXME marker")
            }
            if (!BracesBalancedChecker.isBalanced(text)) {
                failures.add("$relativePath: unbalanced braces/parens/brackets")
            }
        }
        return if (failures.isEmpty()) {
            TestOutcome(true, "Local gate passed for ${changedFiles.size} file(s).")
        } else {
            TestOutcome(false, failures.joinToString("; "))
        }
    }
}

/** Small pure-Kotlin brace/paren/bracket balance checker (strings + comments ignored). */
object BracesBalancedChecker {
    fun isBalanced(text: String): Boolean {
        val stack = ArrayDeque<Char>()
        val pairs = mapOf(')' to '(', ']' to '[', '}' to '{')
        var i = 0
        var inLineComment = false
        var inBlockComment = false
        var inString = false
        var inChar = false
        var escaped = false
        while (i < text.length) {
            val c = text[i]
            val next = if (i + 1 < text.length) text[i + 1] else '\u0000'
            when {
                inLineComment -> if (c == '\n') inLineComment = false
                inBlockComment -> if (c == '*' && next == '/') {
                    inBlockComment = false; i++
                }
                inString -> if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') inString = false
                inChar -> if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '\'') inChar = false
                c == '/' && next == '/' -> inLineComment = true
                c == '/' && next == '*' -> { inBlockComment = true; i++ }
                c == '"' -> inString = true
                c == '\'' -> inChar = true
                c == '(' || c == '[' || c == '{' -> stack.addLast(c)
                c == ')' || c == ']' || c == '}' -> {
                    if (stack.isEmpty() || stack.removeLast() != pairs[c]) return false
                }
            }
            i++
        }
        return stack.isEmpty() && !inBlockComment
    }
}

/**
 * The debate loop (Round 2). One round:
 * proposal (Musa) → Gemini critique → ChatGPT critique → merge (all three
 * positions recorded) → owner change-review (C-009: nothing is applied
 * before the owner approves it per change) → code (approved changes only)
 * → test → persist resume point + human-readable log entry → next item.
 * CONTINUOUS mode (owner-ordered default) ends ONLY on an explicit owner
 * stop; BATCH mode (C-008) ends cleanly when its defined list is done.
 * Budget, heat, battery, network and unknown-cost problems PAUSE the
 * loop; [resume] restarts it.
 */
class DebateOrchestrator(
    private val context: Context,
    private val config: DebateConfig,
    private val debateStore: DebateStore,
    private val taskQueue: DebateTaskQueue,
    private val criticClient: CriticClient,
    private val codeApplier: CodeApplier,
    private val testRunner: TestRunner,
    private val scope: CoroutineScope,
    /**
     * Real proposal generator (Gemini Round 1 flaw 8). When the app
     * wires LocalModelProposalGenerator (see C-010), proposals are
     * real local-model generations. Null (the default) means the fixed
     * template fallback runs and every round is labelled
     * template-fallback in the log — the template is never presented
     * as a model proposal.
     */
    private val proposalGenerator: ProposalGenerator? = null,
    private val costGuard: CostGuard = CostGuard(ceilingUsd = null),
    private val temperaturePolicy: TemperaturePolicy = TemperaturePolicy(),
    /** Three stop modes + states (C-004). Owns the stop flags; this class reads them. */
    val stopController: DebateStopController = DebateStopController(),
    /** Confirmed/unknown cost split + ceiling + default-stop on unknown (C-005). */
    val costTracker: DebateCostTracker = DebateCostTracker(
        ceilingUsd = config.costCeilingUsd,
        stopOnUnknownCost = config.stopOnUnknownCost
    ),
    /** Owner change-review gate (C-009): critic changes wait here for per-change approval. */
    val changeReviewGate: OwnerChangeReviewGate = OwnerChangeReviewGate(),
    /** Current mode; CONTINUOUS is the owner-ordered default (C-008). */
    var mode: DebateMode = config.mode
) {
    /** True once Stop Now or Stop After Round has been requested (debate-stop only — see C-004; phone-control stop is a separate flag). */
    @Volatile
    var stopRequested: Boolean = false
        private set

    /** Items remaining in the current BATCH run; empty + mode BATCH = clean stop with summary. */
    var batchItems: List<DebateItem> = emptyList()
        private set

    /** Summary produced when a BATCH run finishes; null in CONTINUOUS mode or before completion. */
    var batchSummary: BatchSummary? = null
        private set

    private val _status = MutableStateFlow(DebateStatus.IDLE)
    val status: StateFlow<DebateStatus> = _status.asStateFlow()

    private val _roundCounter = MutableStateFlow(0L)
    val roundCounter: StateFlow<Long> = _roundCounter.asStateFlow()

    private val _pauseReason = MutableStateFlow(PauseReason.NONE)
    val pauseReason: StateFlow<PauseReason> = _pauseReason.asStateFlow()

    @Volatile
    private var paused: Boolean = false

    private var loopJob: Job? = null

    /** Previous proposals per item id, for the anti-empty-loop similarity check. */
    private val previousProposals = mutableMapOf<String, MutableList<String>>()

    /** Rounds already spent on the current item (cap = 5, see C-003). */
    private var roundsOnCurrentItem: Int = 0

    /**
     * The item the loop is currently debating (Gemini Round 1 flaw 3).
     * It stays the head of the queue across its rounds — the loop
     * peeks, never pulls a new item per round — and is only removed
     * when the round cap is reached. Null while the loop is picking
     * the next item.
     */
    private var currentItem: DebateItem? = null

    /** Consecutive empty refills in a row; drives the exponential idle backoff (flaw 7). */
    private var consecutiveEmptyRefills: Int = 0

    /** Thermal / battery / network watchers (flaw 9). Started in [start], stopped when the loop ends. */
    private var watchers: DebateWatchers? = null

    /** Where the last proposal came from: "local-model" or "template-fallback" (flaw 8). Read by the log, never guessed. */
    var lastProposalSource: String = "template-fallback"
        private set

    /** Last merged decision, kept so the human log (C-007) can quote all three council positions. */
    private var lastMergedDecision: MergedDecision? = null

    /** Starts the loop. Safe to call twice — the second call is a no-op when the loop is already running. */
    fun start() {
        if (loopJob?.isActive == true) {
            // Already running — e.g. paused on the foreground window
            // and re-armed by the worker: resume instead of starting a
            // second loop against the same Room resume point. A plain
            // re-start while running is a no-op: it must NOT disarm an
            // armed Stop After Round, so resume only when paused.
            if (paused || stopController.isPaused) resume()
            return
        }
        stopRequested = false
        stopController.reset()
        costTracker.resetAlert()
        paused = false
        _status.value = DebateStatus.RUNNING
        loopJob = scope.launch {
            try {
                // Gemini Round 1 flaw 1: the resume point is loaded
                // BEFORE the loop begins — a restart resumes the same
                // item at round N+1 with the counters and the cost
                // state intact, never from zero.
                restoreFromResumePoint()
                watchers = DebateWatchers(
                    context = context,
                    onPauseNeeded = { reason -> pause(reason) },
                    scope = scope
                ).also { it.start() }
                runLoop()
            } finally {
                watchers?.stop()
                watchers = null
            }
        }
    }

    /**
     * Starts a defined BATCH run (C-008): the given items, in order, then
     * a clean stop with a summary. Refill is disabled in BATCH mode.
     */
    fun startBatch(items: List<DebateItem>) {
        mode = DebateMode.BATCH
        batchItems = items.toList()
        batchSummary = null
        taskQueue.clear()
        taskQueue.addAll(items)
        start()
    }

    /**
     * Restores the loop's state from Room before the first round
     * (Gemini Round 1 flaws 1 and 5). The old code never called
     * loadResumePoint(): every restart began with roundsOnCurrentItem
     * = 0, _roundCounter = 0 and a zeroed cost counter, and the first
     * resume-point write overwrote the durable counters with zeros —
     * the "zero lost rounds" promise was false in code.
     *
     * Cost state is restored on EVERY start, whatever the saved
     * status: Room is the source of truth and a restart must never
     * zero the owner's ceiling. Round counters and the current item
     * are restored only when the saved status is RUNNING or PAUSED —
     * a STOPPED or BATCH_COMPLETE run starts fresh. In BATCH mode only
     * the cost state is restored: the batch loads its own list and its
     * summary must count only this batch's rounds.
     */
    private suspend fun restoreFromResumePoint() {
        val knownTotal = debateStore.getTotalKnownCostUsd() ?: 0.0
        val unknownRounds = debateStore.countUnknownCostRounds()
        costGuard.restore(knownTotal, unknownRounds)
        val resume = debateStore.loadResumePoint()
        costTracker.restoreState(
            confirmedTotalUsd = knownTotal,
            unknownCostCalls = unknownRounds,
            completedRounds = resume?.totalRoundsCompleted?.toInt() ?: 0
        )
        if (resume == null) return
        if (resume.status != "RUNNING" && resume.status != "PAUSED") return
        if (mode == DebateMode.BATCH) return
        _roundCounter.value = resume.totalRoundsCompleted
        roundsOnCurrentItem = resume.roundInItem
        val itemId = resume.currentItemId ?: return
        if (taskQueue.contains(itemId)) return
        val item = findResumeItem(itemId, resume.currentItemTitle)
        taskQueue.addFirst(item)
        currentItem = null
    }

    /**
     * Rebuilds the interrupted item for the resume. Prefers the full
     * item from a fresh refill pass (same id → same description,
     * source and priority); falls back to a minimal item built from
     * the saved id and title. The resume point stores only those two
     * fields, so a fallback item says so honestly in its description
     * instead of inventing one.
     */
    private fun findResumeItem(itemId: String, title: String?): DebateItem {
        val refilled = DebateGuards.RefillSources.refillAll(context)
        refilled.firstOrNull { it.id == itemId }?.let { return it }
        return DebateItem(
            id = itemId,
            title = title ?: itemId,
            description = "Resumed from the saved debate point (Room resume row). " +
                "The full description was not persisted — only the item id and title " +
                "are stored in the resume point (C-002).",
            source = "resume-point",
            priority = 2
        )
    }

    /**
     * Saves the resume point from the loop's live counters right now.
     * Used by DebateForegroundService when the Android 14 dataSync
     * foreground window ends (C-002): the loop is paused, not
     * stopped, and the worker re-arms it from this point after the
     * cooldown. [status] is "PAUSED" for a window end; [lastError]
     * carries the WINDOW_EXHAUSTED_MARKER so the worker recognises it.
     */
    suspend fun saveResumePointNow(status: String, lastError: String? = null) {
        val item = currentItem
        debateStore.saveResumePoint(
            DebateResumePoint(
                currentItemId = item?.id,
                currentItemTitle = item?.title,
                roundInItem = roundsOnCurrentItem,
                totalRoundsCompleted = _roundCounter.value,
                status = status,
                updatedAtMs = System.currentTimeMillis(),
                lastError = lastError
            )
        )
    }

    /** Stop mode 1 — Stop Now (C-004): halt everything immediately. Honest limit: an in-flight external critic call cannot be cancelled mid-flight; it finishes, its result is recorded, and no new call starts. The loop job is deliberately NOT cancelled here: cancelling it would discard the in-flight call's result instead of recording it. */
    fun requestStopNow() {
        stopController.requestStopNow()
        stopRequested = true
        _status.value = DebateStatus.STOPPING
    }

    /** Stop mode 2 — Stop After Round (C-004): finish the current round, then stop. No new round starts. */
    fun requestStopAfterRound() {
        stopController.requestStopAfterRound()
        stopRequested = true
        _status.value = DebateStatus.STOPPING
    }

    /** Stop mode 3 — Pause (C-004): keep all state, resume later with [resume]. Debate-stop only; phone-control stop is a separate control (C-004). */
    fun requestPause() {
        stopController.requestPause()
        pause(PauseReason.OWNER_PAUSE)
    }

    /** Pause (budget / heat / battery / network / owner / unknown cost). Auto-resume via [resume]. */
    fun pause(reason: PauseReason) {
        paused = true
        _pauseReason.value = reason
        _status.value = DebateStatus.PAUSED
    }

    /** Resume after a pause. Does nothing when the owner stopped the loop. */
    fun resume() {
        if (stopRequested) return
        stopController.resume()
        paused = false
        _pauseReason.value = PauseReason.NONE
        _status.value = DebateStatus.RUNNING
    }

    private suspend fun runLoop() {
        while (!stopRequested && scope.isActive) {
            if (stopController.isPaused) {
                delay(2_000L)
                continue
            }
            if (paused) {
                // Auto-resume ONLY for watcher pauses (battery / heat /
                // network) once the watchers report clear conditions.
                // Owner, cost and foreground-window pauses never
                // auto-resume here: the owner resumes, the ceiling is
                // raised, the worker re-arms after the cooldown.
                val reason = _pauseReason.value
                if (reason == PauseReason.BATTERY_LOW ||
                    reason == PauseReason.OVERHEAT ||
                    reason == PauseReason.NETWORK_LOST
                ) {
                    if (watchers?.conditionsOk() == true) resume()
                }
                delay(2_000L)
                continue
            }
            if (costGuard.isExceeded() || costTracker.isCeilingExceeded()) {
                pause(PauseReason.COST_CEILING)
                continue
            }
            if (!costTracker.shouldAllowCloudCall()) {
                pause(PauseReason.UNKNOWN_COST)
                continue
            }
            // Gemini Round 1 flaw 3: PEEK, do not pull. The current
            // item stays the head of the queue across its rounds; the
            // old code called next() every iteration, so round 1 took
            // item A and round 2 took item B while roundsOnCurrentItem
            // kept counting — destroying the round cap and the
            // temperature policy. currentItem is adopted once and only
            // removed when its rounds are done (below).
            val item = currentItem ?: peekItemOrRefill()
            if (item == null) {
                if (mode == DebateMode.BATCH) {
                    batchSummary = BatchSummary(
                        itemsPlanned = batchItems.size,
                        roundsCompleted = _roundCounter.value,
                        confirmedCostUsd = costTracker.confirmedTotalUsd(),
                        unknownCostCalls = costTracker.unknownCostCallCount(),
                        note = "Batch complete: defined list finished, no refill in BATCH mode."
                    )
                    _status.value = DebateStatus.BATCH_COMPLETE
                    return
                }
                // CONTINUOUS mode, queue refill found nothing either:
                // exponential backoff (flaw 7) — 5s, 10s, 20s, …
                // capped at 30 min — instead of a flat 5s wait that
                // re-scanned the filesystem forever. There is no "work
                // finished" state; the loop just waits longer.
                consecutiveEmptyRefills++
                delay(nextIdleDelayMs())
                continue
            }
            currentItem = item
            consecutiveEmptyRefills = 0
            val result = runOneRound(item)
            _roundCounter.value += 1
            roundsOnCurrentItem++
            persistAfterRound(item, result)
            if (RoundCap.shouldMoveOn(roundsOnCurrentItem)) {
                taskQueue.remove(item)
                taskQueue.forget(item.id)
                previousProposals.remove(item.id)
                currentItem = null
                roundsOnCurrentItem = 0
            }
            if (stopController.stopAfterRoundArmed) {
                stopRequested = true
                stopController.confirmStopped()
                _status.value = DebateStatus.STOPPED
                return
            }
            delay(config.idleDelayMs)
        }
        _status.value = when {
            mode == DebateMode.BATCH && _status.value == DebateStatus.BATCH_COMPLETE -> DebateStatus.BATCH_COMPLETE
            stopRequested -> {
                stopController.confirmStopped()
                DebateStatus.STOPPED
            }
            else -> DebateStatus.IDLE
        }
    }

    /**
     * Peeks at the next queued item without removing it (Gemini Round 1
     * flaw 3). CONTINUOUS refills from real sources when empty; BATCH
     * never refills. The caller adopts the peeked item as [currentItem]
     * and removes it only when its rounds are done.
     */
    private fun peekItemOrRefill(): DebateItem? {
        taskQueue.peek()?.let { return it }
        if (mode == DebateMode.BATCH) return null
        val refilled = DebateGuards.RefillSources.refillAll(context)
        taskQueue.addAll(refilled)
        return taskQueue.peek()
    }

    /**
     * Next empty-queue wait (Gemini Round 1 flaw 7): idleDelayMs (5s)
     * doubled per consecutive empty refill, capped at
     * [DebateConfig.maxIdleBackoffMs] (30 min). Computed by doubling in
     * a loop, so it cannot overflow.
     */
    private fun nextIdleDelayMs(): Long {
        var delayMs = config.idleDelayMs
        var steps = consecutiveEmptyRefills - 1
        while (steps > 0 && delayMs < config.maxIdleBackoffMs) {
            delayMs = minOf(delayMs * 2, config.maxIdleBackoffMs)
            steps--
        }
        return delayMs
    }

    /** One full round. Every stage failure is recorded, never thrown out of the loop. */
    suspend fun runOneRound(item: DebateItem): RoundResult {
        val startedAt = System.currentTimeMillis()
        val round = roundsOnCurrentItem + 1
        val temperature = temperaturePolicy.temperatureFor(roundsOnCurrentItem)
        return try {
            val proposal = propose(item, temperature)
            // C-005: a blocked cloud call is never started. Each critic is
            // checked separately so one unknown cost does not hide the other.
            val gemini = if (costTracker.shouldAllowCloudCall()) {
                critiqueWithRetry("gemini", config.geminiModel, item, round, proposal, temperature)
            } else {
                null
            }
            val chatGpt = if (costTracker.shouldAllowCloudCall()) {
                critiqueWithRetry("chatgpt", config.chatGptModel, item, round, proposal, temperature)
            } else {
                null
            }
            val merged = merge(item, round, proposal, gemini, chatGpt)
            lastMergedDecision = merged
            // C-009: critic-suggested changes are NEVER applied automatically.
            // They are queued for per-change owner review; only changes the
            // owner already approved are applied in this round. Pending
            // changes stay queued and are reported in the round result.
            val pending = changeReviewGate.queueChanges(merged.codeChanges, item.id, round)
            val approved = changeReviewGate.approvedChanges()
            val applyResults = codeApplier.apply(approved)
            changeReviewGate.markApplied(approved)
            val changedFiles = approved.map { it.relativePath }.distinct()
            val tests = testRunner.runTests(changedFiles)
            val totalCost = listOfNotNull(gemini?.costUsd, chatGpt?.costUsd).sum()
            val knownCost = if (gemini?.costUsd == null && chatGpt?.costUsd == null) null else totalCost
            // C-005: confirmed and unknown are recorded separately; unknown
            // never enters the confirmed total and never invents a price.
            costTracker.recordRoundCost(gemini?.costUsd, chatGpt?.costUsd)
            knownCost?.let { costGuard.record(it) }
            if (gemini?.costUsd == null) costGuard.recordUnknown()
            if (chatGpt?.costUsd == null) costGuard.recordUnknown()
            val reviewNote = if (pending.isEmpty()) {
                "no pending owner-review changes"
            } else {
                "${pending.size} change(s) queued for owner review, not applied: " +
                    pending.joinToString("; ") { it.change.relativePath }
            }
            RoundResult(
                itemId = item.id,
                round = round,
                decision = merged.decision,
                testsPassed = tests.passed,
                testDetail = tests.detail + " | code: " + applyResults.joinToString("; ") + " | review: " + reviewNote,
                totalCostUsd = knownCost,
                durationMs = System.currentTimeMillis() - startedAt,
                note = "proposalSource=$lastProposalSource; proposal=${proposal.take(200)}",
                mergedDecision = merged
            )
        } catch (e: Exception) {
            RoundResult(
                itemId = item.id,
                round = round,
                decision = "FAILED",
                testsPassed = false,
                testDetail = "Round failed: ${e.message}",
                totalCostUsd = null,
                durationMs = System.currentTimeMillis() - startedAt,
                note = "exception=${e.javaClass.simpleName}"
            )
        }
    }

    /**
     * Musa's proposal for this item (Gemini Round 1 flaw 8). When a
     * [ProposalGenerator] is wired, the proposal is a real local-model
     * generation; when the generator is absent — or throws (no model
     * loaded, empty reply) — the fixed template below runs instead and
     * the round is recorded as template-fallback. The template is a
     * fallback, never presented as a model proposal: lastProposalSource
     * says which path ran, and runOneRound writes it into the round
     * note. A proposal that is semantically a duplicate of a previous
     * proposal for the same item is reworded with a refinement note (up
     * to 3 attempts); a persistent duplicate is returned with the
     * stagnation note attached so the critics can see it.
     */
    suspend fun propose(item: DebateItem, temperature: Double): String {
        val generated = proposalGenerator?.let { generator ->
            runCatching { generator.generateProposal(item, temperature) }.getOrNull()
        }
        lastProposalSource = if (generated != null) "local-model" else "template-fallback"
        val base = generated ?: buildTemplateProposal(item)
        val history = previousProposals.getOrPut(item.id) { mutableListOf() }
        var proposal = base
        var attempts = 0
        while (attempts < 3 && history.any { SimilarityChecker.isDuplicate(it, proposal) }) {
            attempts++
            proposal = "$base Refinement attempt $attempts (temperature $temperature): " +
                "take a different angle — change the implementation strategy, not the goal: " +
                "prefer a different data structure or call site, and name the concrete " +
                "files and functions that change."
        }
        history.add(proposal)
        return proposal
    }

    /**
     * Fixed template proposal — the fallback when no local model is
     * available to generate a real proposal. This is TEMPLATE TEXT,
     * not a model generation: it fills in the item's own fields and
     * states the generic approach ("smallest complete fix, keep the
     * public API, add a test"). It exists so the council can still run
     * without a loaded model; it must never be described as Musa's
     * model output. The real path is [ProposalGenerator] /
     * [LocalModelProposalGenerator] (C-010 wires it).
     */
    fun buildTemplateProposal(item: DebateItem): String = buildString {
        append("Item ${item.id}: ${item.title}. ")
        append(item.description)
        append(" Source: ${item.source}. Priority ${item.priority}.")
        append(" Proposed approach: implement the smallest complete fix for this item,")
        append(" keep the existing public API unchanged, and add a test that proves it.")
    }

    /** One critic call with bounded retries. 429/5xx are retried; 4xx fails fast. */
    private suspend fun critiqueWithRetry(
        critic: String,
        model: String,
        item: DebateItem,
        round: Int,
        proposal: String,
        temperature: Double
    ): CritiqueResult? {
        var lastError: Exception? = null
        repeat(config.maxCriticAttempts) { attempt ->
            try {
                return criticClient.critique(critic, model, item, round, proposal, temperature)
            } catch (e: MiddlemanException) {
                lastError = e
                // 429 / 5xx wording from the middleman is retryable; anything
                // else (4xx, bad contract) fails this critic for this round.
                val retryable = e.message?.contains("429") == true ||
                    e.message?.contains("500") == true ||
                    e.message?.contains("502") == true ||
                    e.message?.contains("503") == true
                if (!retryable) return null
                delay(config.retryDelayMs * (attempt + 1))
            } catch (e: Exception) {
                lastError = e
                delay(config.retryDelayMs * (attempt + 1))
            }
        }
        debateStore.appendLog(
            DebateLogEntry(
                timestampMs = System.currentTimeMillis(),
                itemId = item.id,
                round = round,
                stage = "critique-$critic-failed",
                summary = "Critic $critic unreachable after ${config.maxCriticAttempts} attempts: ${lastError?.message}",
                geminiPosition = null,
                chatGptPosition = null,
                musaPosition = null,
                costUsd = null,
                detailJson = null
            )
        )
        return null
    }

    /**
     * Merge step. Council rule: all three positions are recorded. A missing
     * critic (null after retries) is recorded as "NO_CRITIQUE (unreachable)"
     * — the round is NOT silently treated as unanimous. The decision needs
     * Musa's proposal plus at least one critic's APPROVE; two REJECTs reject.
     */
    fun merge(
        item: DebateItem,
        round: Int,
        proposal: String,
        gemini: CritiqueResult?,
        chatGpt: CritiqueResult?
    ): MergedDecision {
        val geminiPosition = gemini?.let { "${it.verdict}: ${it.critique}" }
            ?: "NO_CRITIQUE (unreachable)"
        val chatGptPosition = chatGpt?.let { "${it.verdict}: ${it.critique}" }
            ?: "NO_CRITIQUE (unreachable)"
        val musaPosition = "PROPOSE: $proposal"
        val rejects = listOf(gemini?.verdict, chatGpt?.verdict).count { it == "REJECT" }
        val approves = listOf(gemini?.verdict, chatGpt?.verdict).count { it == "APPROVE" }
        val decision = when {
            rejects >= 2 -> "REJECT"
            approves >= 1 && rejects == 0 -> "ADOPT"
            approves >= 1 -> "ADOPT_WITH_CHANGES"
            gemini == null && chatGpt == null -> "REJECT"
            else -> "ADOPT_WITH_CHANGES"
        }
        val changes = buildList {
            gemini?.suggestions?.let { addAll(it.map { s -> "gemini: $s" }) }
            chatGpt?.suggestions?.let { addAll(it.map { s -> "chatgpt: $s" }) }
        }
        // Code step input: a critic suggestion may carry a concrete edit in
        // the documented patch line format
        //   EDIT <relativePath> :: <oldText> => <newText>
        // (see DEBATE_ORCHESTRATOR_DESIGN.md). Only suggestions in that
        // exact format become CodeChanges; plain-text suggestions stay as
        // review notes and never become invented edits.
        val codeChanges = changes.mapNotNull { parseEditSuggestion(it) }
        return MergedDecision(
            itemId = item.id,
            round = round,
            musaPosition = musaPosition,
            geminiPosition = geminiPosition,
            chatGptPosition = chatGptPosition,
            decision = decision,
            changes = changes,
            codeChanges = codeChanges
        )
    }

    /**
     * Parses one "EDIT <path> :: <old> => <new>" suggestion line (the
     * "gemini: " / "chatgpt: " prefix is stripped first). Returns null for
     * any line that is not in that exact format.
     */
    fun parseEditSuggestion(suggestion: String): CodeChange? {
        val stripped = suggestion.removePrefix("gemini: ").removePrefix("chatgpt: ").trim()
        if (!stripped.startsWith("EDIT ")) return null
        val body = stripped.removePrefix("EDIT ").trim()
        val separator = body.indexOf(" :: ")
        val arrow = body.indexOf(" => ")
        if (separator <= 0 || arrow <= separator + 4) return null
        val path = body.substring(0, separator).trim()
        val oldText = body.substring(separator + 4, arrow)
        val newText = body.substring(arrow + 4)
        if (path.isEmpty() || oldText.isEmpty()) return null
        return CodeChange(relativePath = path, oldText = oldText, newText = newText)
    }

    /** Persists the resume point AND the round log entry after every round. */
    private suspend fun persistAfterRound(item: DebateItem, result: RoundResult) {
        debateStore.saveResumePoint(
            DebateResumePoint(
                currentItemId = item.id,
                currentItemTitle = item.title,
                roundInItem = result.round,
                totalRoundsCompleted = _roundCounter.value,
                status = if (stopRequested) "STOPPED" else "RUNNING",
                updatedAtMs = System.currentTimeMillis(),
                lastError = if (result.decision == "FAILED") result.testDetail else null
            )
        )
        // C-007: the human-readable entry is the DEFAULT log text. The
        // owner reads this, not JSON. JSON export stays in C-002 as an
        // advanced export only.
        val mergedDecision = result.mergedDecision ?: lastMergedDecision
        val humanItem = HumanReadableDebateLog.fromRoundResult(
            item = item,
            result = result,
            merged = mergedDecision,
            confirmedCostUsd = costTracker.confirmedTotalUsd(),
            unknownCostCalls = costTracker.unknownCostCallCount()
        )
        debateStore.appendLog(
            DebateLogEntry(
                timestampMs = System.currentTimeMillis(),
                itemId = item.id,
                round = result.round,
                stage = "round-complete",
                summary = humanItem.render(),
                // Gemini Round 1 flaw 2: the merged decision rides on
                // the RoundResult, so all three council positions are
                // persisted — never null by construction. The old code
                // wrote geminiPosition = null and chatGptPosition =
                // null literally, breaking the council rule that every
                // round records all three positions. lastMergedDecision
                // is only the fallback for rounds that failed before
                // the merge ran (then the positions are genuinely
                // absent and stay null, not invented).
                geminiPosition = mergedDecision?.geminiPosition,
                chatGptPosition = mergedDecision?.chatGptPosition,
                musaPosition = mergedDecision?.musaPosition ?: result.note,
                costUsd = result.totalCostUsd,
                detailJson = JSONObject().apply {
                    put("testDetail", result.testDetail)
                    put("humanStatus", humanItem.status.name)
                    put("decision", mergedDecision?.decision ?: result.decision)
                }.toString()
            )
        )
    }

    /** Unique id for a new debate item. */
    fun newItemId(): String = "C-" + UUID.randomUUID().toString().take(8).uppercase()
}

// ============================================================================
// DebateWatchers — thermal / battery / network watchers (Gemini Round 1
// flaw 9; part of C-001, same file so the orchestrator can wire it
// without a new file)
// ----------------------------------------------------------------------------
// Problem: PauseReason.BATTERY_LOW, OVERHEAT and NETWORK_LOST existed
// as enum values, but NO code ever watched anything — the loop could
// cook the phone, drain the battery or burn critic calls into a dead
// network without ever pausing. This component watches all three and
// calls pause(reason) through the callback the orchestrator supplies.
//
// THRESHOLDS (documented here, in the file header, as required):
// - OVERHEAT: PowerManager.currentThermalStatus >= THERMAL_STATUS_SEVERE
//   (3). SEVERE means the system is actively throttling; waiting for
//   CRITICAL (4) or EMERGENCY (5) would already be harming the device.
//   Guarded by an API-29 check — on older devices thermal watching is
//   unavailable and returns no reason, never a crash.
// - BATTERY_LOW: BatteryManager capacity <= 15% AND the device is not
//   charging (sticky ACTION_BATTERY_CHANGED intent). 15% leaves enough
//   charge for the owner to use the phone; a charging phone never
//   pauses for battery. An unreadable capacity (< 0) never pauses.
// - NETWORK_LOST: no active network, or the active network has no
//   NET_CAPABILITY_INTERNET. The middleman needs real internet; a
//   network without that capability would fail every critic call.
// - CHECK INTERVAL: 30 seconds. Three cheap system reads per check —
//   no registered receivers, no callbacks, no wake locks, no measurable
//   battery cost of its own.
// The watchers only PAUSE. Resuming is the orchestrator's job: the
// loop auto-resumes a watcher pause when conditionsOk() is true, and
// never auto-resumes an owner, cost or foreground-window pause.
// No new dependency, no new permission.
// Test: unit test with a fake context is not possible (system
// services); test on-device: (1) thermal — run a heavy generation
// until the status reaches SEVERE and assert the loop pauses with
// OVERHEAT; (2) battery — drain to 15% unplugged and assert
// BATTERY_LOW, then plug in and assert auto-resume; (3) network —
// switch on airplane mode and assert NETWORK_LOST within 30s, then
// off and assert auto-resume. Unit-testable part: conditionsOk()
// returns true when checkNow() returns null, by construction.
// ============================================================================

/**
 * Watches thermal status, battery level and connectivity and asks the
 * orchestrator to pause when any of them trips. See the header above
 * for the exact thresholds.
 */
class DebateWatchers(
    private val context: Context,
    private val onPauseNeeded: (PauseReason) -> Unit,
    private val scope: CoroutineScope
) {
    companion object {
        /** Pause at or below this battery percent, when not charging. */
        const val BATTERY_LOW_PERCENT: Int = 15

        /** Milliseconds between watcher checks. */
        const val CHECK_INTERVAL_MS: Long = 30_000L
    }

    private var watchJob: Job? = null

    /** Starts the periodic check. Safe to call twice — the second call is a no-op. */
    fun start() {
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            while (isActive) {
                checkNow()?.let { onPauseNeeded(it) }
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    /** Stops the periodic check. */
    fun stop() {
        watchJob?.cancel()
        watchJob = null
    }

    /**
     * One immediate check. Returns the pause reason to apply, or null
     * when all conditions are clear. Order is deliberate: thermal
     * first (most urgent — the device is being harmed), then battery,
     * then network.
     */
    fun checkNow(): PauseReason? {
        thermalReason()?.let { return it }
        batteryReason()?.let { return it }
        networkReason()?.let { return it }
        return null
    }

    /** True when every watched condition is clear. The loop uses this to auto-resume a watcher pause. */
    fun conditionsOk(): Boolean = checkNow() == null

    private fun thermalReason(): PauseReason? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return if (powerManager.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) {
            PauseReason.OVERHEAT
        } else {
            null
        }
    }

    private fun batteryReason(): PauseReason? {
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val percent = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (percent < 0) return null
        if (percent > BATTERY_LOW_PERCENT) return null
        val sticky = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return if (plugged == 0) PauseReason.BATTERY_LOW else null
    }

    private fun networkReason(): PauseReason? {
        val connectivityManager =
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        return if (capabilities == null ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        ) {
            PauseReason.NETWORK_LOST
        } else {
            null
        }
    }
}
