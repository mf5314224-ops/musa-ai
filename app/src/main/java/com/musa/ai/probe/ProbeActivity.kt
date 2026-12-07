package com.musa.ai.probe

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.musa.ai.BackendChoice
import com.musa.ai.CHAT_SYSTEM_PROMPT
import com.musa.ai.ConversationMode
import com.musa.ai.GenerationConfig
import com.musa.ai.LlmEngine
import com.musa.ai.ModelCatalog
import com.musa.ai.ModelInfo
import com.musa.ai.ModelManager
import com.musa.ai.control.OcrBench
import com.musa.ai.control.OcrBenchSessionReport
import com.musa.ai.control.TessDataProvisioner
import com.musa.ai.control.TesseractOcrEngine
import com.musa.ai.metrics.currentRunContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Minimal standalone probe for the build61/65 empty-generation failure.
 *
 * Bypasses ChatViewModel / ThinkStreamParser / sample() / the cached
 * Conversation. Runs in its own process (:probe) so it never shares an
 * engine with the main app. Shows live counters on screen and writes
 * every event to filesDir/probe_log.txt + filesDir/probe_result.txt
 * (NEVER logcat — logcat is blind for this app on this phone).
 *
 * Phases: A = vanilla library on GPU, B = app CHAT config on GPU,
 * C = app LlmEngine.generateStreaming on GPU, D = vanilla library on CPU.
 * Prompt is the fixed string "مرحبا" in every phase.
 *
 * Launch: adb shell am start -n com.musa.ai/.probe.ProbeActivity
 * Pull:   adb shell run-as com.musa.ai cat files/probe_result.txt
 *
 * Diagnostic build only — NOT a fix. Keep until the root cause is fixed
 * and verified on device, then remove this activity.
 */
class ProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ProbeScreen(this) }
    }
}

private data class PhaseResult(
    val phase: String,
    val modelId: String,
    val backend: String,
    val messages: Int,
    val contentChars: Int,
    val channelKeys: Set<String>,
    val doneFired: Boolean,
    val error: String?,
    val elapsedMs: Long,
    val finalTextPreview: String
) {
    fun toLine(): String =
        "[$phase] model=$modelId backend=$backend messages=$messages " +
            "contentChars=$contentChars channels=${channelKeys.sorted()} " +
            "done=$doneFired error=${error ?: "-"} elapsedMs=$elapsedMs " +
            "finalText=${finalTextPreview.take(100)}"
}

private class ProbeRunner(private val ctx: Context) {

    private val logFile = File(ctx.filesDir, "probe_log.txt")
    private val resultFile = File(ctx.filesDir, "probe_result.txt")

    suspend fun appendLog(line: String) = withContext(Dispatchers.IO) {
        logFile.appendText(line + "\n")
    }

    suspend fun writeResult(text: String) = withContext(Dispatchers.IO) {
        resultFile.writeText(text)
    }

    /** Model file identity: name + size + first 8 bytes (magic should be "LITERTLM"). */
    fun modelFileLine(model: ModelInfo): String {
        val f = ModelManager.modelFile(ctx, model)
        if (!f.exists()) return "modelFile MISSING: ${f.absolutePath}"
        val magic = f.inputStream().use { it.readNBytes(8).toString(Charsets.UTF_8) }
        return "modelFile ${f.name} size=${f.length()} magic=$magic"
    }

    /** Phase A/B/D — raw library call, no app code in the path. */
    suspend fun runLibraryPhase(
        phase: String,
        model: ModelInfo,
        backend: Backend,
        config: ConversationConfig
    ): PhaseResult {
        val startMs = System.currentTimeMillis()
        var messages = 0
        var contentChars = 0
        val channelKeys = mutableSetOf<String>()
        var doneFired = false
        var error: String? = null
        var finalText = ""
        var engine: Engine? = null
        try {
            val modelFile = ModelManager.modelFile(ctx, model)
            if (!modelFile.exists()) throw IllegalStateException("model file missing: ${modelFile.absolutePath}")
            engine = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backend,
                    cacheDir = ctx.cacheDir.path
                )
            )
            engine.initialize()
            val conv = engine.createConversation(config)
            try {
                conv.sendMessageAsync("مرحبا").collect { msg ->
                    messages++
                    val text = msg.toString()
                    contentChars += text.length
                    finalText += text
                    channelKeys += msg.channels.keys
                }
                doneFired = true
            } finally {
                try { conv.close() } catch (_: Exception) { }
            }
        } catch (e: Throwable) {
            error = "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            try { engine?.close() } catch (_: Exception) { }
        }
        return PhaseResult(
            phase = phase,
            modelId = model.id,
            backend = backend.javaClass.simpleName,
            messages = messages,
            contentChars = contentChars,
            channelKeys = channelKeys,
            doneFired = doneFired,
            error = error,
            elapsedMs = System.currentTimeMillis() - startMs,
            finalTextPreview = finalText
        )
    }

    /** Phase C — the app's own generateStreaming (fresh LlmEngine, no ViewModel). */
    suspend fun runAppStreamingPhase(model: ModelInfo): PhaseResult {
        val startMs = System.currentTimeMillis()
        var tokenCalls = 0
        var lastTokenLen = 0
        var doneChars: Int? = null
        var error: String? = null
        var doneFired = false
        val engine = LlmEngine(ctx)
        try {
            val loaded = engine.load(model, BackendChoice.AUTO_GPU)
            if (loaded.isFailure) throw loaded.exceptionOrNull()
                ?: IllegalStateException("load failed")
            engine.generateStreaming(
                model = model,
                prompt = "مرحبا",
                thinkingEnabled = false,
                onToken = { text ->
                    tokenCalls++
                    lastTokenLen = text.length
                },
                onDone = { stats ->
                    doneFired = true
                    doneChars = stats.chars
                },
                onError = { e -> error = "${e.javaClass.simpleName}: ${e.message}" },
                mode = ConversationMode.CHAT,
                generationConfig = GenerationConfig.STAGE_1
            )
        } catch (e: Throwable) {
            if (error == null) error = "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            // C-038 — unload() is suspend + mutex-guarded now:
            // never swallow a CancellationException from it (the
            // mutex wait is cancellable), or a cancelled probe
            // would report success.
            try { engine.unload() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
        return PhaseResult(
            phase = "C-app-generateStreaming",
            modelId = model.id,
            backend = "AUTO_GPU",
            messages = tokenCalls,
            contentChars = doneChars ?: lastTokenLen,
            channelKeys = emptySet(),
            doneFired = doneFired,
            error = error,
            elapsedMs = System.currentTimeMillis() - startMs,
            finalTextPreview = "onTokenCalls=$tokenCalls lastTokenLen=$lastTokenLen doneChars=$doneChars"
        )
    }

    /** The app's exact CHAT ConversationConfig (must mirror LlmEngine.ensureConversation). */
    fun appChatConfig(): ConversationConfig = ConversationConfig(
        systemInstruction = Contents.of(CHAT_SYSTEM_PROMPT),
        samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
        tools = emptyList(),
        channels = emptyList(),
        thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0),
        maxOutputToken = 1024
    )

    fun verdict(results: List<PhaseResult>): String {
        val a = results.firstOrNull { it.phase == "A-vanilla-GPU" }
        val b = results.firstOrNull { it.phase == "B-appConfig-GPU" }
        val c = results.firstOrNull { it.phase == "C-app-generateStreaming" }
        val d = results.firstOrNull { it.phase == "D-vanilla-CPU" }
        return when {
            a != null && a.messages == 0 && a.doneFired && a.error == null &&
                d != null && d.contentChars > 0 ->
                "VERDICT: GPU BACKEND BROKEN — vanilla CPU emits ${d.contentChars} chars, vanilla GPU emits 0."
            a != null && a.messages == 0 && a.doneFired && a.error == null ->
                "VERDICT (i): ENGINE EMITS NOTHING — vanilla GPU completes with 0 chunks, no error."
            a != null && a.messages > 0 && a.contentChars == 0 && a.channelKeys.isNotEmpty() ->
                "VERDICT (ii): CHANNELS-ONLY — ${a.messages} messages, 0 content chars, channels=${a.channelKeys}."
            a != null && b != null && (a.contentChars > 0 || b.contentChars > 0) &&
                c != null && c.contentChars == 0 ->
                "VERDICT (iii): APP DROPS IT — library emits content, generateStreaming shows 0."
            a != null && a.contentChars > 0 && c != null && c.contentChars > 0 ->
                "VERDICT: PROBE PATH WORKS — library + app streaming both emit; re-audit the ChatViewModel path."
            else -> "VERDICT: INCONCLUSIVE — see per-phase lines."
        }
    }
}

@Composable
private fun ProbeScreen(activity: ComponentActivity) {
    val ctx = activity.applicationContext
    val scope = rememberCoroutineScope()
    val logBuffer = remember { StringBuilder("Probe ready. Copy the model files to files/models/ first.\n") }
    var log by mutableStateOf(logBuffer.toString())
    var running by mutableStateOf(false)
    var model by mutableStateOf<ModelInfo>(ModelCatalog.QWEN_06B)
    val runner = remember { ProbeRunner(ctx) }
    val scrollState = rememberScrollState()
    // Fix D — auto-scroll to the newest log line as it arrives.
    LaunchedEffect(log) { scrollState.animateScrollTo(scrollState.maxValue) }

    fun runOne(block: suspend () -> Unit) {
        if (running) return
        running = true
        scope.launch(Dispatchers.Default) {
            try {
                block()
            } finally {
                withContext(Dispatchers.Main) { running = false }
            }
        }
    }

    // Fix D (re-audit) — emit is SUSPENDING: the Main state post uses
    // withContext instead of a fire-and-forget launch, so the state is
    // guaranteed set before emit returns. The old launch silently stopped
    // taking effect after native inference started, freezing the on-screen
    // log at the Phase A header while the file log stayed complete.
    // All callers are suspend (runAll / runOne lambdas). File log is
    // unchanged and stays the source of truth.
    suspend fun emit(line: String) {
        logBuffer.append(line).append('\n')
        val snapshot = logBuffer.toString()
        withContext(Dispatchers.Main) { log = snapshot }
        runner.appendLog(line)
    }

    suspend fun runAll() {
        val results = mutableListOf<PhaseResult>()
        emit(runner.modelFileLine(model))
        emit("--- Phase A: vanilla library, GPU ---")
        runner.runLibraryPhase("A-vanilla-GPU", model, Backend.GPU(), ConversationConfig())
            .also { results += it; emit(it.toLine()) }
        emit("--- Phase B: app CHAT config, GPU ---")
        runner.runLibraryPhase("B-appConfig-GPU", model, Backend.GPU(), runner.appChatConfig())
            .also { results += it; emit(it.toLine()) }
        emit("--- Phase C: app generateStreaming, GPU ---")
        runner.runAppStreamingPhase(model)
            .also { results += it; emit(it.toLine()) }
        emit("--- Phase D: vanilla library, CPU ---")
        runner.runLibraryPhase("D-vanilla-CPU", model, Backend.CPU(), ConversationConfig())
            .also { results += it; emit(it.toLine()) }
        // C-034 — Phase E: thought-channel proof (Qwen3-1.7B is the
        // only thinking-capable model, regardless of the selector
        // above). PASS iff "thought" in channels AND thoughtChars > 0;
        // THOUGHT_ZERO is a documented result, not a hidden failure.
        emit("--- Phase E: thinking channel, Qwen3-1.7B (Thinking ON) ---")
        val thinkingResult = runThinkingProbe(ctx, ModelCatalog.QWEN_17B) { line -> emit(line) }
        emit("thinking-probe verdict: ${thinkingResult.verdict}")
        val v = runner.verdict(results)
        emit(v)
        val full = (results.map { it.toLine() } + thinkingResult.toLine() + v).joinToString("\n")
        runner.writeResult(full + "\n")
        emit("DONE — result written to files/probe_result.txt + files/thinking_probe_result.txt")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Musa Probe — empty-generation diagnosis")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { model = ModelCatalog.QWEN_06B }) {
                Text(if (model.id == ModelCatalog.QWEN_06B.id) "● 0.6B" else "0.6B")
            }
            OutlinedButton(onClick = { model = ModelCatalog.QWEN_17B }) {
                Text(if (model.id == ModelCatalog.QWEN_17B.id) "● 1.7B" else "1.7B")
            }
        }
        Button(
            enabled = !running,
            onClick = { runOne { runAll() } },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (running) "Running…" else "Run all phases (${model.displayName})") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !running,
                onClick = {
                    runOne {
                        emit(runner.modelFileLine(model))
                        runner.runLibraryPhase("A-vanilla-GPU", model, Backend.GPU(), ConversationConfig())
                            .also { emit(it.toLine()) }
                    }
                }
            ) { Text("A only") }
            Button(
                enabled = !running,
                onClick = {
                    runOne {
                        emit("--- Phase E: thinking channel, Qwen3-1.7B (Thinking ON) ---")
                        runThinkingProbe(ctx, ModelCatalog.QWEN_17B) { line -> emit(line) }
                    }
                }
            ) { Text("E thinking") }
            Button(
                enabled = !running,
                onClick = {
                    runOne {
                        // C-038 — THOUGHT_ZERO repeat protocol: the
                        // same fixed probe 3 times, aggregated in
                        // files/thinking_probe_repeat.txt. One PASS
                        // in three proves the channel emits; three
                        // zeros are a documented result, not a
                        // hidden failure.
                        emit("--- Phase E×3: thinking channel, 3 repeats, Qwen3-1.7B (Thinking ON) ---")
                        runThinkingProbeRepeated(ctx, runs = 3, model = ModelCatalog.QWEN_17B) { line -> emit(line) }
                    }
                }
            ) { Text("E×3 thinking") }
            Button(
                enabled = !running,
                onClick = {
                    runOne {
                        runner.runLibraryPhase("D-vanilla-CPU", model, Backend.CPU(), ConversationConfig())
                            .also { emit(it.toLine()) }
                    }
                }
            ) { Text("D only") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !running,
                onClick = {
                    runOne {
                        // C-045 — OCR session, synthetic set ×3
                        // (rendered text, best case only — CER here
                        // does NOT prove real-screenshot accuracy).
                        // Writes files/ocr_bench_session.txt with the
                        // run context (device + app version +
                        // timestamp) and the per-frame medians.
                        emit("--- OCR session: synthetic ×3 (Tesseract ara+eng) ---")
                        val provision = TessDataProvisioner.ensureInstalled(ctx)
                        emit("tessdata provision: copied=${provision.copied} alreadyPresent=${provision.alreadyPresent} failed=${provision.failed}")
                        val engine = TesseractOcrEngine(ctx)
                        if (!engine.isAvailable()) {
                            emit("OCR UNAVAILABLE: missing trained-data: ${engine.missingLanguages()} — session NOT run, no numbers invented.")
                            return@runOne
                        }
                        val synthetic = OcrBench.runSyntheticRepeated(ctx, engine)
                        val report = OcrBenchSessionReport(
                            runContext = currentRunContext(ctx),
                            engineUsed = "tesseract-ara+eng",
                            apkBytes = OcrBench.apkBytes(ctx),
                            trainedDataBytes = OcrBench.trainedDataBytes(ctx),
                            syntheticResults = synthetic,
                            realResults = emptyList()
                        )
                        OcrBench.writeSessionReport(ctx, report)
                        for (line in report.toText().lines()) emit(line)
                        emit("DONE — synthetic session written to files/ocr_bench_session.txt (REAL section: not run)")
                    }
                }
            ) { Text("OCR ×3 synth") }
            Button(
                enabled = !running,
                onClick = {
                    runOne {
                        // C-045 — OCR session, real frames ×3
                        // (filesDir/ocr_frames/<id>.png — see the
                        // device plan for the capture + transfer
                        // steps). Missing frames are reported, never
                        // faked; the real section has no CER, only
                        // expected-word presence.
                        emit("--- OCR session: real frames ×3 ---")
                        val provision = TessDataProvisioner.ensureInstalled(ctx)
                        emit("tessdata provision: copied=${provision.copied} alreadyPresent=${provision.alreadyPresent} failed=${provision.failed}")
                        val engine = TesseractOcrEngine(ctx)
                        if (!engine.isAvailable()) {
                            emit("OCR UNAVAILABLE: missing trained-data: ${engine.missingLanguages()} — session NOT run, no numbers invented.")
                            return@runOne
                        }
                        val load = OcrBench.loadRealFrames(ctx)
                        if (load.missingIds.isNotEmpty()) {
                            emit("real frames MISSING (not run, not faked): ${load.missingIds}")
                        }
                        if (load.frames.isEmpty()) {
                            emit("OCR real session: no frames found in files/ocr_frames/ — nothing measured.")
                            return@runOne
                        }
                        val real = OcrBench.runRealRepeated(ctx, engine, load.frames)
                        val report = OcrBenchSessionReport(
                            runContext = currentRunContext(ctx),
                            engineUsed = "tesseract-ara+eng",
                            apkBytes = OcrBench.apkBytes(ctx),
                            trainedDataBytes = OcrBench.trainedDataBytes(ctx),
                            syntheticResults = emptyList(),
                            realResults = real
                        )
                        OcrBench.writeSessionReport(ctx, report)
                        for (line in report.toText().lines()) emit(line)
                        for ((_, bitmap) in load.frames) {
                            try { bitmap.recycle() } catch (_: Exception) { }
                        }
                        emit("DONE — real session written to files/ocr_bench_session.txt (SYNTHETIC section: not run)")
                    }
                }
            ) { Text("OCR real ×3") }
        }
        Text(log)
    }
}
