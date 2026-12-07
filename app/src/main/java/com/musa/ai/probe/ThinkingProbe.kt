/*
 * C-034 — ThinkingProbe: on-device proof for the thought channel
 * ============================================================================
 * Item:        C-034 (device proof; the C-030 gate)
 * Title:       ThinkingProbe — short logic question, Thinking ON, records
 *              channels.keys + thoughtChars + contentChars in a
 *              GenerationTrace and in a file
 * Path:        app/src/main/java/com/musa/ai/probe/ThinkingProbe.kt
 * Problem:     C-030 enabled the thought channel + a 512-token budget +
 *              a 25s cap, but nothing has ever proven on device that
 *              Qwen3-1.7B actually emits into channels["thought"]:
 *              thoughtChars could be 0 on every turn (the model may
 *              emit its thinking as plain <think> text in content
 *              instead — the parser path — which still works, but is
 *              not the channel proof). The emergency brake (2048 chars)
 *              cannot be removed until this proof passes.
 *
 * PROTOCOL (fixed — run exactly this):
 *   Model: Qwen3-1.7B (the only thinking-capable model in the app).
 *   Backend: GPU (AUTO_GPU's first choice; the probe uses GPU
 *     directly like ProbeActivity Phase A).
 *   Prompt (short logic question, fixed string — do not paraphrase):
 *     "إذا كان أحمد أطول من سارة، وسارة أطول من عمر، فمن الأقصر؟
 *      أجب بجملة واحدة فقط."
 *   Config: channels = ["thought"], thinkingConfig = ThinkingConfig
 *     (enableThinking = true, thinkingTokenBudget = 512),
 *     maxOutputToken = 2048, sampler topK 40 / topP 0.95 /
 *     temperature 0.7 (the app's STAGE_1 values).
 *   Records per message: channels.keys (union), thoughtChars (sum of
 *     channels["thought"] lengths — COUNT only, never the text),
 *     contentChars (sum of toString() lengths), elapsedMs, doneFired,
 *     error. Writes filesDir/thinking_probe_result.txt AND a
 *     GenerationTrace (route THINKING_PROBE) via GenerationTraceLog.
 *
 * SUCCESS CRITERION (explicit, decided before running):
 *   PASS ⟺ "thought" ∈ channels.keys AND thoughtChars > 0.
 *   thoughtChars == 0 is a DOCUMENTED RESULT, not a hidden failure:
 *   it is recorded as verdict THOUGHT_ZERO and means the model did
 *   not emit into the channel on this prompt (the <think>-in-content
 *   parser path may still have worked — check contentChars and
 *   whether the answer names the shortest). A zero does NOT prove
 *   the channel is unsupported (one prompt, one run); it blocks
 *   removing the emergency brake and calls for a repeat (3 runs,
 *   same prompt) before any conclusion.
 *   The answer naming "عمر" (the shortest) is recorded as an
 *   OBSERVATION ONLY (answerMentionsShortest) — it is not part of
 *   the pass criterion, which is about the channel, not correctness.
 *
 * Launch: ProbeActivity → "E thinking" button (or runAll Phase E).
 * Pull:   adb shell run-as com.musa.ai cat files/thinking_probe_result.txt
 *
 * Dependencies: none new (LiteRT-LM 0.19.1, already in the app).
 * No build/run was done in this round (C-032 owns the build).
 */

package com.musa.ai.probe

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.musa.ai.CHAT_SYSTEM_PROMPT
import com.musa.ai.ModelCatalog
import com.musa.ai.ModelInfo
import com.musa.ai.ModelManager
import com.musa.ai.debate.ThinkingChannelBudget
import com.musa.ai.metrics.GenerationTraceLog
import com.musa.ai.metrics.RunContext
import com.musa.ai.metrics.TurnTrace
import com.musa.ai.metrics.currentRunContext
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/** The fixed probe prompt — short logic question, Thinking ON. Do not paraphrase. */
const val THINKING_PROBE_PROMPT: String =
    "إذا كان أحمد أطول من سارة، وسارة أطول من عمر، فمن الأقصر؟ أجب بجملة واحدة فقط."

/**
 * C-038 — pure verdict function (unit-testable, no Android): the
 * SAME decision table runThinkingProbe applies below, extracted so
 * the table is tested on the JVM instead of only on the device.
 * PASS ⟺ "thought" in channels AND thoughtChars > 0.
 * thoughtChars == 0 → THOUGHT_ZERO (a documented result, not a
 * hidden failure — see the header). NO_CONTENT is reached only
 * when thought arrived but no visible content did (thoughtChars
 * > 0 and contentChars == 0): when both are 0 the verdict is
 * THOUGHT_ZERO, because the channel question is what the probe
 * is about. An error always wins over any channel reading.
 */
fun thinkingProbeVerdict(
    channelKeys: Set<String>,
    thoughtChars: Int,
    contentChars: Int,
    error: String?
): String = when {
    error != null -> "ERROR"
    "thought" in channelKeys && thoughtChars > 0 -> "PASS"
    thoughtChars == 0 -> "THOUGHT_ZERO"
    contentChars == 0 -> "NO_CONTENT"
    else -> "THOUGHT_ZERO"
}

/**
 * C-038 — aggregate verdict over repeated runs of the same fixed
 * prompt (unit-testable). PASS if ANY run passed (the channel
 * demonstrably emits — one positive run proves support; later
 * zeros are then flakiness, not absence). ERROR if any run
 * errored and none passed. THOUGHT_ZERO only when EVERY run
 * recorded zero thought (the persistent case that blocks
 * removing the emergency brake and calls for a council decision,
 * not a code change). Anything else is MIXED and is reported as
 * such, never rounded up to PASS.
 */
fun aggregateProbeVerdicts(verdicts: List<String>): String = when {
    verdicts.isEmpty() -> "ERROR"
    verdicts.any { it == "PASS" } -> "PASS"
    verdicts.any { it == "ERROR" } -> "ERROR"
    verdicts.all { it == "THOUGHT_ZERO" } -> "THOUGHT_ZERO"
    else -> "MIXED"
}

/** Verdicts: PASS | THOUGHT_ZERO | NO_CONTENT | ERROR (see the header). */
data class ThinkingProbeResult(
    /** Stable id of this run ("thinking-probe-<startMs>" alone, "<session>-run<n>" in a repeat). */
    val runId: String,
    val modelId: String,
    val backend: String,
    val channelKeys: Set<String>,
    val thoughtChars: Int,
    val contentChars: Int,
    val messages: Int,
    val elapsedMs: Long,
    val doneFired: Boolean,
    val error: String?,
    /** Observation only — whether the answer names "عمر" (the shortest). Not a pass criterion. */
    val answerMentionsShortest: Boolean,
    val verdict: String,
    /**
     * C-038 — ms from probe start to the first thought chunk and
     * to the first visible-content chunk (null when none arrived).
     * Timing only, never text. The gap between them is the
     * thinking phase the silence watchdog measures on device:
     * a THOUGHT_ZERO run has firstThoughtAtMs == null by
     * definition, and a run whose first visible chunk arrives
     * after 25s of total silence is the case the watchdog exists
     * for (the probe itself has no watchdog — it records what
     * happened, it does not abort).
     */
    val firstThoughtAtMs: Long? = null,
    val firstVisibleAtMs: Long? = null
) {
    fun toLine(): String =
        "[thinking-probe] runId=$runId model=$modelId backend=$backend messages=$messages " +
            "contentChars=$contentChars thoughtChars=$thoughtChars " +
            "channels=${channelKeys.sorted()} done=$doneFired " +
            "mentionsShortest=$answerMentionsShortest error=${error ?: "-"} " +
            "elapsedMs=$elapsedMs firstThoughtAtMs=${firstThoughtAtMs ?: "-"} " +
            "firstVisibleAtMs=${firstVisibleAtMs ?: "-"} verdict=$verdict"
}

/**
 * Runs the thinking proof once (raw LiteRT-LM library call, no app
 * ViewModel/parser in the path — like ProbeActivity Phase A, but with
 * Thinking ON and channels=["thought"]). Records a GenerationTrace
 * (route THINKING_PROBE) and writes filesDir/thinking_probe_result.txt.
 * [emit] receives one log line per event (ProbeActivity shows it live).
 */
suspend fun runThinkingProbe(
    ctx: Context,
    model: ModelInfo = ModelCatalog.QWEN_17B,
    /**
     * C-045 — stable id for this run. Null (the default, single
     * run) keeps the old "thinking-probe-<startMs>" id; the
     * repeat runner passes "<session>-run<n>" so every run in
     * the repeat file is addressable by id. Placed BEFORE [emit]
     * so the existing trailing-lambda call sites keep compiling.
     */
    runId: String? = null,
    emit: suspend (String) -> Unit = {}
): ThinkingProbeResult {
    val startMs = System.currentTimeMillis()
    val requestId = runId ?: "thinking-probe-${startMs}"
    var messages = 0
    var contentChars = 0
    var thoughtChars = 0
    val channelKeys = mutableSetOf<String>()
    var doneFired = false
    var error: String? = null
    var answerMentionsShortest = false
    val answerBuilder = StringBuilder()
    // C-038 — first-arrival timings (relative to probe start).
    var firstThoughtAtMs: Long? = null
    var firstVisibleAtMs: Long? = null
    var engine: Engine? = null
    try {
        val modelFile = ModelManager.modelFile(ctx, model)
        if (!modelFile.exists()) throw IllegalStateException("model file missing: ${modelFile.absolutePath}")
        emit("thinking-probe: model=${model.id} file=${modelFile.name} size=${modelFile.length()}")
        engine = Engine(
            EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = Backend.GPU(),
                cacheDir = ctx.cacheDir.path
            )
        )
        engine.initialize()
        val config = ConversationConfig(
            systemInstruction = Contents.of(CHAT_SYSTEM_PROMPT),
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
            tools = emptyList(),
            channels = ThinkingChannelBudget.channelsForThinking(true),
            thinkingConfig = ThinkingChannelBudget.thinkingConfig(enabled = true),
            maxOutputToken = ThinkingChannelBudget.DEFAULT_MAX_OUTPUT_TOKEN
        )
        val conv = engine.createConversation(config)
        try {
            conv.sendMessageAsync(THINKING_PROBE_PROMPT).collect { msg ->
                messages++
                // COUNT ONLY: thought text is never kept, logged, or shown.
                val thought = ThinkingChannelBudget.extractThought(msg)
                if (thought != null) {
                    if (firstThoughtAtMs == null) firstThoughtAtMs = System.currentTimeMillis() - startMs
                    thoughtChars += thought.length
                }
                val content = ThinkingChannelBudget.extractAnswer(msg)
                if (content.isNotEmpty() && firstVisibleAtMs == null) {
                    firstVisibleAtMs = System.currentTimeMillis() - startMs
                }
                contentChars += content.length
                answerBuilder.append(content)
                channelKeys += msg.channels.keys
            }
            doneFired = true
        } finally {
            try { conv.close() } catch (_: Exception) { }
        }
    } catch (e: Throwable) {
        if (error == null) error = "${e.javaClass.simpleName}: ${e.message}"
    } finally {
        try { engine?.close() } catch (_: Exception) { }
    }
    answerMentionsShortest = answerBuilder.contains("عمر")
    val elapsedMs = System.currentTimeMillis() - startMs
    // C-038 — the verdict table lives in thinkingProbeVerdict()
    // (pure, unit-tested); this call site only supplies the counts.
    val verdict = thinkingProbeVerdict(channelKeys, thoughtChars, contentChars, error)
    val result = ThinkingProbeResult(
        runId = requestId,
        modelId = model.id,
        backend = "GPU",
        channelKeys = channelKeys,
        thoughtChars = thoughtChars,
        contentChars = contentChars,
        messages = messages,
        elapsedMs = elapsedMs,
        doneFired = doneFired,
        error = error,
        answerMentionsShortest = answerMentionsShortest,
        verdict = verdict,
        firstThoughtAtMs = firstThoughtAtMs,
        firstVisibleAtMs = firstVisibleAtMs
    )
    // GenerationTrace (counts only — no thought text, no raw answer):
    // the probe is one more turn in the same evidence log.
    val trace = TurnTrace(requestId, "probe", model.id)
    trace.route = "THINKING_PROBE"
    trace.thinkingEnabled = true
    trace.thinkingWas = true
    trace.thoughtChars = thoughtChars
    trace.rawCharCount = contentChars + thoughtChars
    trace.visibleCharCount = contentChars
    trace.emptyFinal = contentChars == 0
    trace.errorType = error
    trace.finishTimeMs = System.currentTimeMillis()
    trace.finishReason = "THINKING_PROBE_$verdict"
    trace.retryAttempt = 0
    GenerationTraceLog.add(trace.toTrace())
    // File (source of truth on device — logcat is blind on this phone).
    withContext(Dispatchers.IO) {
        File(ctx.filesDir, "thinking_probe_result.txt").writeText(
            "prompt=$THINKING_PROBE_PROMPT\n" + result.toLine() + "\n" +
                "success-criterion: PASS iff \"thought\" in channels.keys AND thoughtChars > 0; " +
                "THOUGHT_ZERO is a documented result, not a hidden failure.\n"
        )
    }
    emit(result.toLine())
    return result
}

/**
 * C-038 — the THOUGHT_ZERO repeat protocol, as code: run the same
 * fixed probe [runs] times (default 3, same prompt, same model,
 * same config — nothing varies between runs) and aggregate with
 * [aggregateProbeVerdicts]. Writes
 * filesDir/thinking_probe_repeat.txt: one line per run plus the
 * aggregate verdict and the interpretation note, so the file —
 * not anyone's memory — is what the council judges.
 *
 * Interpretation (decided before running, same as C-034):
 * - Aggregate PASS ⟺ at least one run passed: the channel
 *   demonstrably emits; later zeros are flakiness to note, not
 *   proof of absence.
 * - Aggregate THOUGHT_ZERO ⟺ all runs recorded zero thought:
 *   a DOCUMENTED RESULT, not a hidden failure. It does NOT prove
 *   the channel is unsupported (3 runs of one prompt), it BLOCKS
 *   removing the 2048-char emergency brake, and it calls for a
 *   council decision before any code change (different prompt?
 *   longer budget? accept <think>-in-content as the thinking
 *   path and keep the channel as a bonus?).
 * - Aggregate ERROR / MIXED: report exactly that; do not round
 *   up to PASS and do not round down to THOUGHT_ZERO.
 *
 * The device run itself waits for the phone channel and the
 * owner's word (see council/round5/C-038_THINKING_PROOF.md) —
 * this function only defines what will run.
 */
/**
 * C-045 — the repeat summary as a pure function (no Android, no
 * file): the file `thinking_probe_repeat.txt` is exactly this
 * string, so the summary is unit-tested on the JVM instead of only
 * eyeballed on the device. The aggregate line lists EVERY run's
 * verdict AND the per-verdict counts, so a THOUGHT_ZERO or an ERROR
 * can never be hidden behind an aggregate PASS (PASS means "at
 * least one run passed" — the zeros and errors that rode along stay
 * on the same line, with their counts). The header carries the run
 * context (device + app version + timestamp) so the file is
 * evidence, not a rumour.
 */
fun thinkingProbeRepeatSummary(
    results: List<ThinkingProbeResult>,
    runContext: RunContext
): String {
    val aggregate = aggregateProbeVerdicts(results.map { it.verdict })
    val counts = results.groupingBy { it.verdict }.eachCount()
    return buildString {
        append("prompt=$THINKING_PROBE_PROMPT\n")
        append("${runContext.toHeaderLine()}\n")
        append(
            "runs=${results.size} aggregate=$aggregate " +
                "verdicts=${results.map { it.verdict }} " +
                "pass=${counts["PASS"] ?: 0} " +
                "thought_zero=${counts["THOUGHT_ZERO"] ?: 0} " +
                "no_content=${counts["NO_CONTENT"] ?: 0} " +
                "error=${counts["ERROR"] ?: 0}\n"
        )
        for ((index, result) in results.withIndex()) {
            append("run ${index + 1}: ${result.toLine()}\n")
        }
        append(
            "interpretation: PASS iff any run passed; THOUGHT_ZERO (all runs zero) " +
                "is a documented result, not a hidden failure — it blocks removing " +
                "the 2048-char emergency brake and needs a council decision, not a silent code change. " +
                "An ERROR in any run is reported on the aggregate line above with its count, " +
                "never rounded away.\n"
        )
    }
}

suspend fun runThinkingProbeRepeated(
    ctx: Context,
    runs: Int = 3,
    model: ModelInfo = ModelCatalog.QWEN_17B,
    emit: suspend (String) -> Unit = {}
): List<ThinkingProbeResult> {
    require(runs > 0) { "runs must be positive." }
    val sessionId = "thinking-probe-repeat-${System.currentTimeMillis()}"
    val runContext = currentRunContext(ctx)
    val results = mutableListOf<ThinkingProbeResult>()
    for (run in 1..runs) {
        emit("thinking-probe repeat: run $run of $runs")
        results += runThinkingProbe(ctx, model, runId = "$sessionId-run$run", emit = emit)
    }
    val summary = thinkingProbeRepeatSummary(results, runContext)
    withContext(Dispatchers.IO) {
        File(ctx.filesDir, "thinking_probe_repeat.txt").writeText(summary)
    }
    val aggregate = aggregateProbeVerdicts(results.map { it.verdict })
    emit("thinking-probe repeat: aggregate=$aggregate (${results.map { it.verdict }})")
    return results
}
