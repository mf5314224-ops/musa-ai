package com.musa.ai

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import com.musa.ai.debate.ThinkingChannelBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** NPU is used only as an automatic fallback (GPU → NPU → CPU); it is not a user-facing choice. */
enum class BackendChoice { AUTO_GPU, CPU_ONLY, NPU }

/**
 * Local agent prompt (compressed 2026-12-25 per Gemini's plan:
 * small models follow short, direct instructions with examples —
 * long detailed prompts overwhelm them). <=~250 tokens, kept
 * separate from the chat prompt below. Mentions the calculator
 * tool because this path actually registers it.
 */
const val LOCAL_AGENT_PROMPT =
    "أنت موسى، مساعد محمود على تليفونه، من غير إنترنت. " +
        "جاوب عربي مصري بسيط ومختصر. الأسئلة العامة جاوبها من معرفتك على طول. " +
        "الحساب استخدم أداة الحساب. مش متأكد؟ قول بصراحة ومتخترعش.\n" +
        "مثال: «احسب ٥+٣» ← {\"action\":\"calculate\",\"expression\":\"5+3\"}\n" +
        "مثال: «عاصمة مصر إيه؟» ← القاهرة.\n" +
        "مثال: «افتح واتساب» ← {\"action\":\"open_app\",\"app\":\"واتساب\"}"

/** Legacy name for the local agent prompt. */
const val SYSTEM_PROMPT = LOCAL_AGENT_PROMPT

/**
 * Local chat prompt (compressed 2026-12-25): <=~120 tokens, ZERO
 * tool mention, two short Egyptian examples. Pure conversation —
 * the model is never told tools exist here, so it cannot answer
 * general chat with an "I have no tools" refusal (Correction B).
 */
const val LOCAL_CHAT_PROMPT =
    "أنت موسى، مساعد محمود على تليفونه، من غير إنترنت. " +
        "جاوب عربي مصري بسيط ومختصر من معرفتك. مش متأكد؟ قول بصراحة ومتخترعش.\n" +
        "مثال: «إزيك؟» ← الحمد لله، تمام. أقدر أساعدك في إيه؟\n" +
        "مثال: «عاصمة مصر إيه؟» ← القاهرة."

/** Legacy name for the local chat prompt. */
const val CHAT_SYSTEM_PROMPT = LOCAL_CHAT_PROMPT

/**
 * Cloud system prompt. NEVER reuse the local SYSTEM_PROMPT here:
 * it tells the model it runs fully on the phone without internet,
 * which made Gemini 3.5 Flash-Lite (cloud, selected) answer a
 * weather question by claiming it is local and offline
 * (Mahmoud's screenshot, 2026-12-24).
 */
const val CLOUD_SYSTEM_PROMPT =
    "أنت موسى، مساعد ذكي لمحمود تعمل كنموذج سحابي عبر الإنترنت. " +
        "أنت لست نموذجًا محليًا على الهاتف، فلا تقل أبدًا إنك تعمل محليًا أو بدون إنترنت. " +
        "أجب بالعربية المصرية المبسطة، باختصار ووضوح. " +
        "أجب عن الأسئلة العامة والمعرفية من معرفتك مباشرة. " +
        "عندك أدوات حية (طقس حقيقي وويكيبيديا وتنفيذ مهام على التليفون): استخدمها بنفسك لما الطلب يحتاجها، بأي صياغة يسأل بها المستخدم، ولا تخترع طقسًا من ذاكرتك أبدًا. " +
        "تنفيذ مهام التليفون بس لما يطلب التنفيذ فعلًا دلوقتي، مش لأسئلة الشرح ولا للنصوص المنقولة. " +
        "لو مش متأكد من إجابة قل ذلك بصراحة ولا تخترع معلومات."

/** Which conversation the cached LiteRT-LM Conversation was built for (Correction B). */
enum class ConversationMode { CHAT, AGENT }

/** Timing stats for one generation (counts only — no raw text is kept here). */
data class GenStats(
    val elapsedMs: Long,
    /** Raw generated length in chars (thinking included) — a count, never text. */
    val chars: Int,
    /**
     * Fix C (re-audit) — how many times the library executed a MusaTools
     * function during this generation (0 when no tools were registered,
     * i.e. CHAT mode). A large count with an empty answer is the
     * signature of the automatic tool-call loop.
     */
    val toolCalls: Int = 0,
    /**
     * C-030 — total chars received on the LiteRT-LM "thought" channel
     * during this generation. A COUNT only — thought text is never
     * kept, logged, or shown. 0 when thinking was off or the model
     * produced no thought. Default 0 so every existing GenStats call
     * site keeps compiling unchanged.
     */
    val thoughtChars: Int = 0,
    /**
     * C-034 — thinking-phase duration in ms: stream start → first
     * visible chunk. A MEASUREMENT only (how long thinking took),
     * never a quality score. Null when thinking was off or when no
     * visible chunk ever arrived (empty/failed generation). The
     * post-answer thinking line (ThinkingChannelBudget.
     * formatThinkingLine) reads this field.
     */
    val thinkingMs: Long? = null
)

/**
 * F-1 (Round 6 merge, س1) — re-check interval for the bounded wait
 * after [Conversation.cancelProcess]: the waiter re-examines whether
 * the cancelled generation's Flow has ended every 100 ms.
 */
internal const val FLOW_END_POLL_MS = 100L

/**
 * F-1 (Round 6 merge, س1) — bounded wait for a cancelled generation's
 * Flow to end before any close(): 4_000 ms, inside the required 3–5 s
 * range. When the Flow has still not ended at the deadline the waiter
 * does NOT close — the conversation stays poisoned and is abandoned
 * un-closed (a forced close under a live prefill is the SIGSEGV).
 */
internal const val FLOW_END_TIMEOUT_MS = 4_000L

/**
 * F-1 — completion signal for ONE generation's Flow. A fresh instance
 * is created per generation ([LlmEngine.generateStreaming]) and its
 * [ended] flag is set exactly once, by the Flow's onCompletion, when
 * the collect returns, errors, or is cancelled. The cancel waiter
 * captures the instance belonging to the generation it cancels, so a
 * later generation's Flow can never satisfy (or be mistaken for) an
 * earlier wait. Starts ended (true) so a cancel that races a Flow
 * that never started closes immediately instead of waiting out the
 * timeout; generateStreaming flips it to false when the Flow starts.
 */
internal class FlowCompletion {
    val ended = AtomicBoolean(true)
}

/**
 * F-1 — the bounded poll loop of the official release pattern:
 * cancelProcess(), then wait until the streaming reply's Flow has
 * ended, then close(). Pure except for its injected [sleep] and
 * [nowMs], so the wait/timeout decision is unit-testable on the JVM
 * without coroutines: production passes the real Thread.sleep /
 * elapsedRealtime, tests pass a fake clock. Returns true when the
 * Flow ended within the timeout (the caller may close), false when
 * the deadline passed with the Flow still live (the caller must NOT
 * close — poison + abandon instead). Polls every [pollMs]; never
 * sleeps past the deadline check, so the worst case is one poll past
 * [timeoutMs], never an unbounded wait.
 */
internal class FlowEndWaiter(
    private val pollMs: Long = FLOW_END_POLL_MS,
    private val timeoutMs: Long = FLOW_END_TIMEOUT_MS,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() }
) {
    fun awaitFlowEnd(flowEnded: () -> Boolean): Boolean {
        val deadlineMs = nowMs() + timeoutMs
        while (!flowEnded()) {
            if (nowMs() >= deadlineMs) return false
            sleep(pollMs)
        }
        return true
    }
}

/**
 * F-1 — identity guard so [Conversation.close] is never issued twice
 * on the same instance (a second close() throws IllegalStateException).
 * [tryMarkClosed] returns true the first time a token is presented
 * (the caller may close it) and false for every later presentation of
 * the same instance (the caller must skip the close). One slot is
 * enough by construction: every close in [LlmEngine] funnels through
 * closeConversationInstanceLocked, each Conversation has at most one
 * cancel waiter, and no path still names a Conversation after a
 * different one has taken its slot — so the only instance any live
 * path can present twice is the one in the slot.
 */
internal class SingleCloseGuard {
    private var closedToken: Any? = null

    @Synchronized
    fun tryMarkClosed(token: Any): Boolean {
        if (closedToken === token) return false
        closedToken = token
        return true
    }
}

/**
 * Wraps Google's LiteRT-LM engine (on-device) and, as an optional hybrid
 * fallback, the Gemini cloud API (free tier) for hard questions.
 */
class LlmEngine(private val context: Context) {

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var loadedModelId: String? = null
    /** What the cached [conversation] was built for — a mode/thinking change rebuilds it. */
    private var conversationMode: ConversationMode? = null
    private var conversationThinking: Boolean? = null

    /**
     * C-043 — true once a generation on the cached [conversation] was
     * cancelled while the native JNI thread may still have been inside
     * prefill (parent cancellation via collectLatest, or the silence /
     * total-cap watchdog). A poisoned conversation is NEVER reused:
     * [ensureConversation] drops it (never closes it here — the F-1
     * waiter owns the close, or it is abandoned un-closed on timeout)
     * and builds a fresh one on the next message. Read and written
     * only while holding [conversationMutex] (every path that sets it
     * and every path that checks it runs under the lock), so no extra
     * synchronisation is needed. Cleared when the conversation is
     * closed or dropped ([closeConversationLocked] /
     * [dropConversationLocked]).
     */
    @Volatile
    private var conversationPoisoned: Boolean = false

    /**
     * F-1 — completion signal of the CURRENT generation's Flow (see
     * [FlowCompletion]). Created per generation in
     * [generateStreaming], captured by the cancel waiter at cancel
     * time. Null when no generation has run yet.
     */
    private var activeFlowCompletion: FlowCompletion? = null

    /**
     * F-1 — identity guard for [Conversation.close]: the one funnel
     * every close site goes through, so the same Conversation is
     * never closed twice (second close() = IllegalStateException).
     */
    private val closeGuard = SingleCloseGuard()

    /**
     * F-1 — the background waiter launched by the latest cancel, and
     * the Conversation it is waiting on. A second cancel of the SAME
     * conversation reuses the running waiter instead of starting
     * another; a cancel of a DIFFERENT conversation (built after the
     * first was dropped) starts its own waiter — both waiters share
     * the single cancel-wait thread, so they run one after another,
     * never in parallel.
     */
    private var cancelWaitJob: Job? = null
    private var cancelWaitConversation: Conversation? = null

    /**
     * F-1 — scope for the cancel waiter only. Its dispatcher is the
     * single background thread below, so the waiter's blocking poll
     * sleep can never stall the UI, the generation, or the mutex.
     */
    private val cancelWaitScope = CoroutineScope(SupervisorJob() + cancelWaitDispatcher)

    /**
     * C-038 — THE single conversation-lifecycle lock (Gemini Round 4
     * final verdict, conditional approval of C-034). It serializes
     * EVERYTHING that touches the native Conversation/Engine:
     * [load], [unload], [newConversation], and the whole of
     * [generateStreaming]. The hazard it closes: the silence
     * watchdog cancels the streaming job and [newConversation]
     * closes the conversation while the native JNI thread in
     * LiteRT-LM is still executing prefill on it — a SIGSEGV
     * risk, not a Kotlin exception. With the lock, a close can
     * only happen when no generation holds the lock. C-043
     * CORRECTION to the sentence that used to follow here: the
     * watchdog's own close did run INSIDE the generation's lock
     * hold via [closeConversationLocked] — but holding the lock
     * does NOT stop the JNI thread, so that close still freed the
     * pointer under a live prefill. The watchdog now issues the
     * native cancel + poison-marking instead, via
     * [cancelActiveGenerationLocked] (still under the lock, still
     * never by re-acquiring it — Mutex is not reentrant), and the
     * close happens later, by the F-1 waiter: ONE background thread
     * polls the cancelled Flow's [FlowCompletion] every 100 ms for
     * at most 4 s and closes only once the Flow has actually ended;
     * on timeout the session stays poisoned and is abandoned
     * un-closed — never a forced close under a live prefill. A caller
     * that wants
     * a new session while a generation runs (e.g. toggling Thinking
     * mid-stream) WAITS for the generation to finish instead of
     * racing it; that wait is bounded by the 10-minute total cap.
     * [isLoaded] is a plain read and deliberately takes no lock.
     */
    private val conversationMutex = Mutex()

    companion object {
        /**
         * F-1 — the ONE background thread that runs cancel waits
         * (Round 6 merge, س1: "على خيط خلفي واحد"). A single-thread
         * executor, shared by every LlmEngine instance, so at most one
         * waiter ever polls at a time and the poll sleep blocks nothing
         * else. Daemon, so it can never keep the process alive; the
         * dispatcher is never shut down (the executor lives as long as
         * the process, like the engine itself).
         */
        private val cancelWaitDispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "musa-cancel-wait").apply { isDaemon = true }
        }.asCoroutineDispatcher()

        /**
         * خيط المحرك المخصص المعزول (2026-12-19): تحميل النموذج وبث
         * التوليد يعملان هنا فقط، بأولوية منخفضة، بدل Dispatchers.Default
         * المشترك مع بقية التطبيق — توليد 4B ثقيل لا ينافس الواجهة
         * ولا يظهر كتهنيج عام، وطلب واحد فقط في أي لحظة.
         */
        val engineDispatcher = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "musa-litert-engine").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 2
            }
        }.asCoroutineDispatcher()
    }

    /**
     * إيقاف أصلي فوري من خارج القفل (2026-12-19): زر الإيقاف والمهلة
     * يستدعيان هذا مباشرة، فيصل cancelProcess() إلى حلقة الاستدلال
     * الأصلية الآن، لا بعد فك إلغاء coroutine خلف conversationMutex.
     * المحادثة تُعلَّم مسمومة فلا تُعاد أبدًا؛ الإغلاق الآمن يبقى
     * مسؤولية F-1 waiter عند فك التوليد، أو تُترك بلا إغلاق إن علق
     * الأصلي — لا إغلاق قسري تحت prefill حي أبدًا.
     */
    fun requestStop() {
        val conv = conversation ?: return
        conversationPoisoned = true
        try {
            conv.cancelProcess()
        } catch (_: Throwable) {
            // Best-effort native stop; poison flag above still applies.
        }
    }

    /**
     * Close the cached conversation. Call ONLY while holding [conversationMutex].
     *
     * F-1: a POISONED conversation is NEVER force-closed here. Its Flow
     * may still be live (or the waiter may already have timed out on
     * it) — closing under a live prefill is the Use-After-Free SIGSEGV,
     * so the reference is only dropped ([dropConversationLocked]) and
     * the close is left to the waiter (after the Flow ends) or to
     * abandonment (on timeout). A healthy conversation closes through
     * the single-close funnel below.
     */
    private fun closeConversationLocked() {
        val conv = conversation ?: return
        if (conversationPoisoned) {
            dropConversationLocked()
            return
        }
        closeConversationInstanceLocked(conv)
    }

    /**
     * F-1 — drop the cached conversation reference WITHOUT closing it.
     * Used for a poisoned conversation: the F-1 waiter still holds its
     * own reference and closes it once the Flow ends (or abandons it
     * un-closed on timeout). Clearing the poison here is safe — the
     * poison belonged to the dropped instance, and nothing can reuse
     * an instance it no longer references.
     */
    private fun dropConversationLocked() {
        conversation = null
        conversationMode = null
        conversationThinking = null
        // C-043: a dropped conversation is gone, so its poison dies with it.
        conversationPoisoned = false
    }

    /**
     * F-1 — the ONE funnel every conversation close goes through.
     * [SingleCloseGuard] makes a second close() on the same instance
     * impossible (it would throw IllegalStateException): the guard is
     * checked BEFORE the close, and the cached reference is cleared
     * only when the closed instance is still the cached one (a waiter
     * closing an already-dropped instance must not touch the fresh
     * conversation's flags). Call ONLY while holding
     * [conversationMutex].
     */
    private fun closeConversationInstanceLocked(conv: Conversation) {
        if (!closeGuard.tryMarkClosed(conv)) return
        try { conv.close() } catch (_: Exception) { }
        if (conversation === conv) dropConversationLocked()
    }

    /**
     * C-043 — EXPLICIT JNI CANCEL, then poison-marking. Call ONLY while
     * holding [conversationMutex], on ANY cancellation of an in-flight
     * generation (parent cancellation via collectLatest, silence
     * watchdog, total-cap watchdog) — BEFORE any close, and INSTEAD of
     * closing in the cancellation path itself.
     *
     * Why a Mutex alone is not enough: Kotlin cancellation is
     * cooperative — cancelling the collector exits the Flow, but the
     * native JNI thread inside LiteRT-LM may still be executing
     * prefill holding a raw Conversation pointer. Closing the
     * Conversation at that moment frees the pointer under it
     * (Use-After-Free SIGSEGV), and the old code did exactly that in
     * the watchdog paths (closeConversationLocked() right after
     * streamDeferred.await() threw) while the parent-cancel path
     * closed nothing at all — leaving the poisoned conversation
     * cached for the next message to reuse.
     *
     * The native cancel, VERIFIED (not guessed) — see
     * council/round6/C-043_RACES_THINKING.md §5 for the sources:
     * `Conversation.cancelProcess()` exists in the Kotlin LiteRT-LM
     * API (Google's official android/skills litert-lm skill, updated
     * 2026-11-27: "release … calls cancelProcess until the streaming
     * reply's flow has ended. The flow ends at the latest when the
     * reply ends on its own. release then closes the conversation";
     * the LFM3 0.18.1 sample README: "Stop button calls
     * conversation.cancelProcess() while generating"; the Google ADK
     * Kotlin wrapper documents the same call as "Stops generation
     * started by sendMessageAsync, so that closing does not block
     * until it finishes"). It is the library's own stop signal to
     * the native inference loop, and it is issued BEFORE any close.
     * The C++ header behind it (runtime/conversation/conversation.h,
     * CancelProcess() L683–689, quoted in LiteRT-LM issue #4783)
     * states the poison rule this flag implements: "Reusing the
     * Conversation object after calling CancelProcess() is neither
     * recommended nor supported… any subsequent calls to
     * SendMessageAsync on the same Conversation will fail" — so a
     * cancelled conversation is never sent on again; the next
     * message builds a fresh one via [ensureConversation].
     *
     * Two honest limits, recorded not hidden:
     * (1) The name is confirmed in the 0.19.1 Kotlin API itself
     * (Round 6 merge: verified directly against the interface — the
     * old "0.18.x only" reservation is closed). CI compile remains
     * the gate: if it ever fails on this one call, that is the
     * verdict — delete ONLY the cancelProcess() call (keep the
     * poison-marking and the never-reuse rule) and re-run CI.
     * (2) cancelProcess() is an ASYNC native stop signal (a prefill
     * already in progress finishes first — see the Dart API docs),
     * not a synchronous "JNI thread has exited" proof. The close
     * therefore happens LATER, by the F-1 waiter below — never in
     * the cancellation unwind itself, and never by blind deferral
     * to the next message: [startCancelWaitLocked] polls the
     * cancelled Flow's [FlowCompletion] every 100 ms for at most
     * 4 s ([FlowEndWaiter]) on ONE background thread, closes only
     * once the Flow has actually ended (the library's own release
     * pattern: cancel, flow ends, then close), and on timeout
     * leaves the session poisoned and un-closed. The flag is what
     * makes that deferral safe: nothing can reuse the conversation
     * in between, and no path force-closes a poisoned one.
     */
    private fun cancelActiveGenerationLocked() {
        val conv = conversation ?: return
        if (!conversationPoisoned) {
            try {
                conv.cancelProcess()
            } catch (_: Throwable) {
                // Best-effort native stop: even if the signal itself fails
                // (or the call does not exist in this artifact — see the
                // CI step in the C-043 doc), the conversation is still
                // poisoned below and is never reused.
            }
            conversationPoisoned = true
        }
        // F-1: idempotent — a second cancel of the same generation
        // (belt-and-braces outer catch) reuses the running waiter
        // instead of re-issuing the native stop or starting a second
        // wait. The waiter is started even when the poison was already
        // set, so a cancel that arrives before any earlier waiter is
        // never left without one.
        startCancelWaitLocked(conv)
    }

    /**
     * F-1 — start (or reuse) the single background waiter for [conv].
     * Call ONLY while holding [conversationMutex]. The waiter runs on
     * the ONE cancel-wait thread ([cancelWaitDispatcher]) and never
     * blocks the caller, the mutex, or the generation: it polls the
     * Flow this cancel belongs to ([activeFlowCompletion], captured
     * now) every 100 ms for at most 4 s, then — under the mutex —
     * closes [conv] through the single-close funnel ONLY if the Flow
     * ended in time. On timeout it closes NOTHING: the conversation
     * stays poisoned and is dropped without close by the next
     * message (or by [closeConversationLocked]), so a forced close
     * under a still-live prefill can never happen. A second cancel
     * of the same conversation reuses the running waiter; a cancel of
     * a different conversation starts its own waiter, queued behind
     * the first on the same single thread.
     */
    private fun startCancelWaitLocked(conv: Conversation) {
        if (cancelWaitJob?.isActive == true && cancelWaitConversation === conv) return
        val flow = activeFlowCompletion
        cancelWaitConversation = conv
        cancelWaitJob = cancelWaitScope.launch {
            val endedInTime = FlowEndWaiter().awaitFlowEnd { flow?.ended?.get() ?: true }
            conversationMutex.withLock {
                if (endedInTime) {
                    closeConversationInstanceLocked(conv)
                } else {
                    Log.d(
                        "MusaChat",
                        "F-1 cancel wait timed out (4s): Flow still live, " +
                            "leaving poisoned conversation un-closed"
                    )
                }
            }
        }
    }

    /** Close conversation AND engine. Call ONLY while holding [conversationMutex]. */
    private fun closeAllLocked() {
        closeConversationLocked()
        try { engine?.close() } catch (_: Exception) { }
        engine = null
        loadedModelId = null
    }

    fun isLoaded(modelId: String): Boolean = engine != null && loadedModelId == modelId

    @OptIn(ExperimentalApi::class)
    suspend fun load(model: ModelInfo, backendChoice: BackendChoice): Result<Unit> =
        withContext(engineDispatcher) {
            // C-038 — the whole load holds conversationMutex: no
            // generation can start (or be closed) halfway through
            // replacing the engine.
            conversationMutex.withLock {
            try {
                closeAllLocked()
                val modelFile = ModelManager.modelFile(context, model)
                if (!modelFile.exists()) {
                    return@withContext Result.failure(
                        IllegalStateException("ملف النموذج غير موجود. حمّله أولاً من شاشة النماذج.")
                    )
                }
                val backend = when (backendChoice) {
                    BackendChoice.AUTO_GPU -> Backend.GPU()
                    BackendChoice.NPU -> Backend.NPU(
                        nativeLibraryDir = context.applicationInfo.nativeLibraryDir
                    )
                    BackendChoice.CPU_ONLY -> Backend.CPU()
                }
                // NOTE (2026-12-05, device-verified): do NOT enable speculative
                // decoding here. It is a global flag and it makes Engine
                // creation fail with "embedding_lookup != nullptr" on the
                // litert-community Qwen3 files, because those files carry no
                // multi-token-prediction draft weights. The flag poisoned all
                // three backends (GPU, NPU, CPU) since it is never reset.
                // Speculative decoding stays off until a model that ships an
                // MTP draft is used.
                Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
                val config = EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backend,
                    cacheDir = context.cacheDir.path
                )
                val eng = Engine(config)
                eng.initialize() // Can take several seconds; runs off the UI thread.
                engine = eng
                loadedModelId = model.id
                Result.success(Unit)
            } catch (e: CancellationException) {
                closeAllLocked()
                throw e
            } catch (e: Throwable) {
                // P0 fix — the first native touch here
                // (setNativeMinLogSeverity triggers LiteRtLmJni init ->
                // NativeLibraryLoader.load()) fails with
                // UnsatisfiedLinkError, an Error, not an Exception:
                // catching Exception alone let it escape and kill the
                // calling coroutine instead of returning a failed load
                // the retry loop could handle.
                closeAllLocked()
                Result.failure(e)
            }
            }
        }

    /**
     * C-038 — suspend + mutex-guarded: closes conversation and
     * engine only when no generation holds [conversationMutex].
     * Callers that used to call the old synchronous unload()
     * (ChatViewModel, ProbeActivity) now launch it from a
     * coroutine; a call made while a generation runs waits for
     * the generation to finish instead of racing native prefill.
     */
    suspend fun unload() {
        conversationMutex.withLock { closeAllLocked() }
    }

    /**
     * C-038 — suspend + mutex-guarded, same lock as [unload]:
     * a new session can only start when no generation holds
     * [conversationMutex]. The silence watchdog inside
     * [generateStreaming] does NOT call this (it would
     * deadlock — Mutex is not reentrant); it calls
     * [cancelActiveGenerationLocked] directly, already under the
     * lock held by its own generation (C-043: the old
     * closeConversationLocked() there was the Use-After-Free hazard
     * — the close now happens later, by the F-1 waiter, after the
     * cancelled Flow ended; a poisoned conversation is dropped
     * here without a forced close).
     */
    suspend fun newConversation() {
        conversationMutex.withLock { closeConversationLocked() }
    }

    /**
     * Builds (or reuses) the Conversation for this [mode].
     *
     * Correction B(2): DirectChat gets its own chat-specific system
     * prompt + NO tools; the agent path gets the agent prompt + tools.
     * The cached conversation is reused only when mode AND thinking
     * match — a switch (chat ↔ agent, Thinking on/off) closes it and
     * builds a fresh one, so a chat turn can never inherit the agent's
     * tools (or vice versa). setThinking() calls newSession(), which
     * resets the mode tracking, so the next turn rebuilds correctly.
     */
    private fun ensureConversation(
        model: ModelInfo,
        thinkingEnabled: Boolean,
        mode: ConversationMode,
        generationConfig: GenerationConfig = GenerationConfig.STAGE_1
    ): Conversation {
        val thinking = thinkingEnabled && model.thinkingCapable
        conversation?.let {
            // C-043: a poisoned conversation is never reused, even when
            // mode and thinking still match — a cancelled generation may
            // have left the native session unusable (CancelProcess
            // poison rule), so it is dropped here and a fresh one is
            // built below. F-1: the drop is WITHOUT a close — the
            // waiter owns closing it once the Flow ends (or abandons
            // it un-closed on timeout); closing it here, in the
            // rebuild path, could still free the pointer under a
            // live prefill. A healthy conversation whose mode or
            // thinking changed closes through the single-close funnel.
            if (conversationMode == mode && conversationThinking == thinking && !conversationPoisoned) return it
            if (conversationPoisoned) {
                dropConversationLocked()
            } else {
                closeConversationInstanceLocked(it)
            }
        }
        val eng = engine ?: throw IllegalStateException("النموذج غير محمّل بعد.")
        // Fix 8 — generation settings, STAGE 1 ONLY (Correction E):
        // maxOutputToken 2048 alone; temperature 0.7, topK 40, topP 0.95
        // are the build52 originals, kept until the stage-1 device test
        // is measured. Later stages live in GenerationConfig (staged,
        // not applied). 2048 applies to Qwen3-1.7B ONLY — 0.6B/Gemma
        // stay at 1024. NOTE (Verdict 2): 2048 is the requested cap;
        // the real output is capped by context (Qwen3-1.7B default
        // Context 4096; Total = Prompt + History + Output).
        // NOTE (checked 2026-12-06): litertlm-android 0.19.1
        // SamplerConfig exposes ONLY topK / topP / temperature — there
        // is NO repetition/presence penalty parameter in it. Penalties
        // live in the separate RepetitionPenaltyConfig, passed per-send
        // in generateStreaming (Verdict 1) — disabled by default.
        val config = ConversationConfig(
            systemInstruction = Contents.of(
                if (mode == ConversationMode.CHAT) LOCAL_CHAT_PROMPT else LOCAL_AGENT_PROMPT
            ),
            samplerConfig = SamplerConfig(
                topK = generationConfig.topK,
                topP = if (thinking) generationConfig.topPThinkingOn else generationConfig.topPThinkingOff,
                temperature = if (thinking) generationConfig.temperatureThinkingOn else generationConfig.temperatureThinkingOff
            ),
            tools = if (mode == ConversationMode.AGENT) listOf(tool(MusaTools())) else emptyList(),
            // C-030 — thought channel ENABLED when thinking is on, and
            // only then. The P0 fix (build61) disabled channels because
            // output arrived split into Message.channels and
            // Message.toString() (contents only) came back empty. That
            // diagnosis is now DISPROVEN by evidence: the real root
            // cause was .sample(40) dropping Done in ChatViewModel
            // (re-audit fix 2026-12-06), and build75 generates fine
            // with real answers — so disabling channels is no longer a
            // survival requirement. The P0 guarantees are kept, not
            // dropped: the answer is still read from content via
            // ThinkingChannelBudget.extractAnswer (toString()),
            // visibleChunkText below still folds in non-thinking
            // channel text as a safety net, the thought channel is
            // read separately by extractThought and is counted only —
            // never shown, never logged — and ThinkStreamParser still
            // strips any <think> text from content. Thinking OFF
            // returns emptyList() here, i.e. the P0-verified behaviour
            // for that case, unchanged.
            channels = ThinkingChannelBudget.channelsForThinking(thinking),
            // C-030 — the 512-token thinking budget, now owned by
            // ThinkingChannelBudget (C-026): same value as before
            // (Correction E), budget 0 when thinking is off.
            thinkingConfig = ThinkingChannelBudget.thinkingConfig(enabled = thinking),
            maxOutputToken = 512
        )
        return eng.createConversation(config).also {
            conversation = it
            conversationMode = mode
            conversationThinking = thinking
        }
    }

    /**
     * Streams the model's reply token by token. onToken receives the running
     * full text, already passed through [ThinkStreamParser], so thinking
     * content never reaches the UI — not even for one frame. onDone receives
     * timing stats (chars is the RAW generated length, thinking included).
     *
     * Correction C(3) — `message.toString()` VERIFIED: the official
     * LiteRT-LM Android guide states `sendMessageAsync(text)` returns a
     * `Flow<Message>` of chunks and "`toString` gives a chunk's text",
     * so toString() is the documented extraction (not a guess).
     *
     * Verdict 1 — penalties are passed per-send as a SEPARATE
     * RepetitionPenaltyConfig (NOT in SamplerConfig): when the config
     * carries a penalty, the Message overload is used with the named
     * `repetitionPenaltyConfig` argument (verified against a real
     * 0.18.1 Kotlin project using this exact call shape); otherwise
     * the plain String overload runs, byte-identical to build52.
     */
    suspend fun generateStreaming(
        model: ModelInfo,
        prompt: String,
        thinkingEnabled: Boolean,
        onToken: (String) -> Unit,
        onDone: (GenStats) -> Unit,
        onError: (Throwable) -> Unit,
        mode: ConversationMode = ConversationMode.CHAT,
        generationConfig: GenerationConfig = GenerationConfig.STAGE_1,
        /**
         * C-038 — thinking-state signal for the UI. Called with
         * true while the model is in its thinking phase (or a
         * later chunk still carries thought) and false once pure
         * content flows / the stream ends. The ViewModel maps it
         * to ChatMessage.isThinking, so the "still thinking"
         * indicator is tied to the thinking phase/channel — not
         * to a fixed initial text. Never carries thought text.
         */
        onThinkingChanged: (Boolean) -> Unit = {}
    ) {
        // C-038 — the WHOLE generation holds conversationMutex:
        // no close/newConversation/unload/load can interleave
        // with native prefill or streaming (SIGSEGV guard, see
        // the lock's KDoc). The watchdog's cancel below therefore
        // uses cancelActiveGenerationLocked(), never newConversation()
        // (C-043: closing in the cancel unwind was the hazard — the
        // close now happens later, by the F-1 waiter, after the Flow
        // ended).
        conversationMutex.withLock {
        val startMs = System.currentTimeMillis()
        val sb = StringBuilder()
        // P0 diagnostics — how many chunks arrived (logcat, MusaChat tag).
        var chunkCount = 0
        // Fix C (re-audit) — zero the tool-call counter for this
        // generation. Tool executions happen on the library's threads
        // inside MusaTools; the count is read after the collect below.
        MusaTools.resetToolCallCount()
        // C-030 — the generation's real thinking flag: what the
        // conversation was built with (ensureConversation) and what the
        // parser, the channel list and the wall clock all key on.
        val thinkingOn = thinkingEnabled && model.thinkingCapable
        // Patch 1: the parser buffers the head of the stream while it is
        // unclassified (a thinking draft with Thinking ON carries no opening
        // <think> tag — the old stripThinkBlocks stripped nothing). One
        // parser per generation; expectThinking is true only when this
        // generation actually asked for thinking on a thinking-capable model.
        val thinkParser = ThinkStreamParser(expectThinking = thinkingOn)
        // C-030 — thought chars received on the "thought" channel, COUNT
        // ONLY: the text itself is never kept, logged, or shown.
        var thoughtChars = 0
        // C-030 — 25s wall-clock cap for the THINKING PHASE ONLY
        // (ThinkingChannelBudget.WallClock, C-026). Started when the
        // stream starts; checked on every chunk while no visible answer
        // has arrived yet. Once visible answer text arrives the thinking
        // phase is over and the cap stops applying — a long legitimate
        // answer must never be aborted for taking more than 25s to
        // stream. When the cap trips mid-thinking, ThinkingOverflow-
        // Exception is thrown: the exact same path as the parser's
        // thinkingOverflow below, so the caller retries once with
        // Thinking OFF (ChatViewModel.streamOnDeviceOnce catches it as
        // StreamOutcome.Empty("THINKING_OVERFLOW")).
        val thinkingWallClock = if (thinkingOn) {
            ThinkingChannelBudget.WallClock(ThinkingChannelBudget.DEFAULT.wallClockCapMs)
        } else {
            null
        }
        // C-038 — TRUE-silence clock (AtomicLong because the
        // watchdog coroutine reads it while the collect coroutine
        // writes it). Reset on EVERY chunk from ANY channel
        // (thought or content — see the collect body): the
        // watchdog below measures silence since the last chunk
        // arrived, not time since the request started. A
        // generation whose thought channel keeps emitting is NOT
        // silent, however long its thinking phase runs in total
        // (the per-chunk WallClock still caps total thinking at
        // 25s — silence and wall-clock are different caps).
        val lastActivityMs = AtomicLong(SystemClock.elapsedRealtime())
        // Monotonic start of this generation (total-cap clock).
        val generationStartElapsedMs = SystemClock.elapsedRealtime()
        // C-038 — set ONLY by the watchdog below, before it
        // cancels the stream: distinguishes a total-cap timeout
        // from a silence timeout and from an ordinary parent
        // cancellation in the catch below.
        var totalTimedOut = false
        // True once the first visible chunk has arrived: thinking is over.
        // AtomicBoolean: read by the watchdog, written by collect.
        val thinkingPhaseDone = AtomicBoolean(false)
        // C-038 — the live thinking indicator state. True from
        // stream start (Thinking ON) until the first pure-content
        // chunk; a later chunk carrying thought re-arms it, so the
        // indicator follows interleaved thought, not just the
        // opening text. onThinkingChanged fires ONLY on change.
        var thinkingActive = false
        fun setThinkingActive(value: Boolean) {
            if (thinkingActive != value) {
                thinkingActive = value
                onThinkingChanged(value)
            }
        }
        if (thinkingOn) setThinkingActive(true)
        // C-034 — thinking-phase duration (stream start → first
        // visible chunk), for GenStats.thinkingMs. Recorded in the
        // collect below, so the post-answer line reports a measured
        // time, never an estimate.
        var firstVisibleAtMs: Long? = null
        // C-034 — set ONLY by the silence watchdog below, before it
        // cancels the stream: distinguishes a watchdog timeout from
        // an ordinary parent cancellation (new prompt via
        // collectLatest) in the catch below.
        var silenceTimedOut = false
        // F-1 — completion signal for THIS generation's Flow (see
        // [FlowCompletion]): flipped to false here, set by the Flow's
        // onCompletion when the collect ends. The cancel waiter
        // captures this instance, so it waits on this generation's
        // Flow and no other.
        val flowCompletion = FlowCompletion()
        flowCompletion.ended.set(false)
        activeFlowCompletion = flowCompletion
        // F-1 — true once the collect below actually started. If the
        // generation is cancelled before the Flow starts
        // (ensureConversation throws CancellationException), the
        // outer catch marks the Flow ended so the waiter closes
        // promptly instead of waiting out a Flow that never ran.
        val flowStarted = AtomicBoolean(false)
        try {
            val conv = ensureConversation(model, thinkingEnabled, mode, generationConfig)
            // C-034 + Gemini Round 3 code verdict (LlmEngine 1+2),
            // kept + C-038 closure (Gemini Round 4 final verdict):
            //  (1) The old `.catch { e -> onError(e) }` on the flow
            //  swallowed flow errors, called onError, and then let
            //  execution fall through to onToken(finish()) + onDone()
            //  for the SAME failed request (double terminal callback).
            //  It is REMOVED: a flow error now throws out of collect,
            //  is rethrown by await(), and reaches the outer
            //  catch (e: Throwable) below — onError exactly once,
            //  onDone never. Gemini Round 4 VERIFIED this closure
            //  line by line: the double call is closed in full.
            //  (2) The per-chunk WallClock check inside collect can
            //  never fire during TOTAL silence (zero chunks → the
            //  collect body never runs). The watchdog below is the
            //  independent silence timer: a parallel coroutine that
            //  wakes every second and cancels the streaming job when
            //  no chunk from ANY channel arrived for 25s (TRUE
            //  silence, C-038 — the C-034 one-shot delay(25s) from
            //  request start is replaced; a thought chunk resets
            //  the clock). C-043 CHANGES the catch's close (below):
            //  cancelling the collector does NOT stop the native
            //  engine, so the old closeConversationLocked() right
            //  there — in the cancel unwind, while the JNI thread
            //  could still be inside prefill — was the Use-After-Free
            //  hazard. The catch now issues the native cancel
            //  (cancelActiveGenerationLocked: Conversation.
            //  cancelProcess() + poison-marking) and the close moves
            //  to the F-1 waiter — ONE background thread polls the
            //  cancelled Flow's end every 100 ms for at most 4 s and
            //  closes only once it ended; on timeout the session
            //  stays poisoned and is abandoned un-closed. The Mutex
            //  around the cancel is the conversationMutex held by
            //  this whole function (C-038).
            //  The catch throws ThinkingOverflowException for the
            //  caller's one Thinking-OFF retry. The silence check runs
            //  ONLY when thinking is on: a Thinking-OFF turn has no
            //  thinking phase to time out. The SAME watchdog also
            //  enforces the 10-minute TOTAL cap on every generation
            //  (Thinking ON or OFF) — see its KDoc below. Gemini
            //  Round 4 verified the silence timer works functionally.
            coroutineScope {
                val streamDeferred = async(engineDispatcher) {
                    // Verdict 1 — penalty call site: the penalty config rides
                    // on the send, not on the conversation config.
                    val penalty = generationConfig.penaltyConfig()
                    val messageFlow = if (penalty != null) {
                        conv.sendMessageAsync(
                            Message.user(prompt),
                            repetitionPenaltyConfig = penalty
                        )
                    } else {
                        conv.sendMessageAsync(prompt)
                    }
                    // F-1 — the Flow's end is what the cancel waiter
                    // polls: onCompletion fires on normal end, error,
                    // and cancellation alike, so the waiter can never
                    // be left polling a Flow that already finished.
                    flowStarted.set(true)
                    messageFlow.onCompletion { flowCompletion.ended.set(true) }.collect { message ->
                        // C-038 — TRUE silence: ANY chunk (thought,
                        // content, even empty) resets the silence
                        // clock. This line is what makes the
                        // watchdog measure silence, not request age.
                        lastActivityMs.set(SystemClock.elapsedRealtime())
                        // C-030 — answer from the content channel via
                        // extractAnswer (Message.toString(), the P0
                        // documented extraction — contents only, so the
                        // thought channel can never leak into it), and
                        // thought read separately via extractThought.
                        // The thought is COUNTED ONLY (thoughtChars);
                        // its text is never appended, shown, or logged.
                        val answerChunk = ThinkingChannelBudget.extractAnswer(message)
                        val thoughtChunk = ThinkingChannelBudget.extractThought(message)
                        if (thoughtChunk != null) thoughtChars += thoughtChunk.length
                        // C-038 — live thinking state: a chunk
                        // carrying thought means the model is still
                        // thinking; before the first visible chunk
                        // the model is thinking even on an
                        // empty/thought-only chunk; after that, a
                        // pure-content chunk ends the thinking
                        // indication until thought reappears.
                        // GUARDED by thinkingOn: with Thinking OFF,
                        // thinkingPhaseDone stays false forever, so the
                        // unguarded call showed the "thinking"
                        // indicator for the whole stream even though no
                        // thinking was ever requested. The guarded call
                        // at stream start (line 531) is a different
                        // call site and does not cover this one.
                        if (thinkingOn) {
                            setThinkingActive(thoughtChunk != null || !thinkingPhaseDone.get())
                        }
                        // P0 fix (build61) — extract ALL visible text:
                        // visibleChunkText folds non-thinking channel text
                        // into the answer as a safety net so a chunk is
                        // never silently dropped, and excludes
                        // thinking/reasoning channels by key — thinking
                        // must never leak to the UI (ThinkStreamParser
                        // strips it from content instead).
                        val chunk = visibleChunkText(message, answerChunk)
                        // C-030 — wall-clock cap, thinking phase only
                        // (SECONDARY guard since C-034: the silence
                        // watchdog above is the primary abort — this
                        // per-chunk check can never fire during total
                        // silence). Checked before this chunk can end
                        // the phase, so a thinking phase that already
                        // ran past 25s aborts even if this chunk
                        // carries the first answer words. Once any
                        // visible chunk arrived on an earlier chunk,
                        // thinkingPhaseDone is true and no further
                        // check runs.
                        if (thinkingWallClock != null && !thinkingPhaseDone.get()) {
                            if (thinkingWallClock.exceeded()) {
                                // C-043: aborting an ACTIVE generation —
                                // signal the native stop + poison-mark
                                // before the throw, so the Thinking-OFF
                                // retry's rebuild never closes over live
                                // native work (same rule as the watchdog
                                // paths below).
                                cancelActiveGenerationLocked()
                                throw ThinkingOverflowException()
                            }
                            if (chunk.isNotEmpty()) {
                                thinkingPhaseDone.set(true)
                                if (firstVisibleAtMs == null) firstVisibleAtMs = System.currentTimeMillis()
                            }
                        }
                        // P0 diagnostics — chunk shapes in logcat so the
                        // next reproduction shows exactly what arrived.
                        if (chunkCount < 3) {
                            Log.d(
                                "MusaChat",
                                "P0 chunk#$chunkCount: contentLen=" +
                                    "${message.toString().length} " +
                                    "channels=${message.channels.keys} " +
                                    "chunkLen=${chunk.length}"
                            )
                        }
                        chunkCount++
                        if (chunk.isNotEmpty()) {
                            sb.append(chunk)
                            onToken(thinkParser.feed(chunk))
                            // Refinement C — thinking budget cap: if the
                            // stream stays inside <think> past ~512 tokens
                            // without closing the tag, the thinking loop is
                            // stuck. Abort here so the caller can retry
                            // once with Thinking OFF instead of burning
                            // the whole output budget inside thinking.
                            // C-043: same native-cancel + poison-mark as
                            // the WallClock abort above — the retry's
                            // rebuild must not close over live native work.
                            if (thinkParser.thinkingOverflow) {
                                cancelActiveGenerationLocked()
                                throw ThinkingOverflowException()
                            }
                        }
                    }
                }
                // C-038 — TRUE-silence + total-cap watchdog
                // (rewritten from the C-034 one-shot delay). A
                // parallel coroutine that wakes every second and
                // checks TWO independent clocks against
                // elapsedRealtime:
                //  (1) TRUE SILENCE (Thinking ON, thinking phase
                //  only): more than 25s since the LAST chunk from
                //  ANY channel (ThinkingChannelBudget.
                //  silenceExceeded(lastActivityMs, now)). A thought
                //  chunk resets the clock, so steady thinking is
                //  never mistaken for silence; the 25s WallClock
                //  per-chunk check above still caps total thinking.
                //  Cancelling the deferred aborts the collect; the
                //  catch below converts it to a ThinkingOverflow
                //  (after issuing the native cancel + poison-marking
                //  UNDER THE LOCK — cancelActiveGenerationLocked(),
                //  C-043 — never newConversation() here: re-acquiring
                //  conversationMutex would deadlock. The old code
                //  closed the conversation right here, in the cancel
                //  unwind, while the native JNI thread could still be
                //  inside prefill — the Use-After-Free hazard. The
                //  close now happens later, by the F-1 waiter, after
                //  the cancelled Flow ended (4 s max); the poison
                //  flag guarantees no reuse in between).
                //  (2) TOTAL CAP (always, Thinking ON or OFF):
                //  more than 10 minutes since the generation
                //  started (TOTAL_GENERATION_CAP_MS — conservative,
                //  unmeasured). Tripping it is a HARD failure
                //  (GenerationTotalTimeoutException, no Thinking-OFF
                //  retry) — see the catch below.
                // Boundary race (a chunk arriving in the same
                // instant the watchdog fires): the check-then-cancel
                // can still abort it; the cost is one spurious
                // Thinking-OFF retry, never data loss — the retry
                // still answers.
                val watchdog = launch {
                    while (isActive) {
                        delay(1_000)
                        val now = SystemClock.elapsedRealtime()
                        if (ThinkingChannelBudget.totalCapExceeded(generationStartElapsedMs, now)) {
                            totalTimedOut = true
                            Log.d(
                                "MusaChat",
                                "C-038 total-cap watchdog: generation over 10 min, cancelling stream"
                            )
                            streamDeferred.cancel()
                            break
                        }
                        // مراقب الصمت يعمل دائمًا (2026-12-19): كان مشروطًا
                        // بـ Thinking وهو مطفأ افتراضيًا، فـ«اهلا» تعلّق بلا
                        // كشف. الآن: 25s صمت مع التفكير، 45s بدونه (prefill
                        // نموذج 4B قد يتأخر قبل أول قطعة)، وبغض النظر عن
                        // بدء الرد المرئي — توقف القطع في المنتصف صمت أيضًا.
                        val silenceLimitMs = if (thinkingOn) {
                            ThinkingChannelBudget.SILENCE_TIMEOUT_MS
                        } else {
                            45_000L
                        }
                        if (now - lastActivityMs.get() > silenceLimitMs) {
                            silenceTimedOut = true
                            Log.d(
                                "MusaChat",
                                "silence watchdog: no chunk from any channel within limit, cancelling stream"
                            )
                            streamDeferred.cancel()
                            break
                        }
                    }
                }
                try {
                    streamDeferred.await()
                } catch (e: CancellationException) {
                    // C-043: NEVER close the conversation in the cancel
                    // unwind — the native JNI thread may still be
                    // inside prefill. Signal the native stop and mark
                    // the conversation poisoned; the F-1 waiter closes
                    // it once the Flow ends, and the next message
                    // rebuilds it fresh via ensureConversation().
                    if (totalTimedOut) {
                        cancelActiveGenerationLocked()
                        throw GenerationTotalTimeoutException()
                    }
                    if (silenceTimedOut) {
                        cancelActiveGenerationLocked()
                        throw ThinkingOverflowException()
                    }
                    // Parent cancellation (a new prompt via collectLatest):
                    // the old code rethrew without touching the
                    // conversation, so the next message REUSED the
                    // poisoned one. Cancel natively + mark it poisoned.
                    cancelActiveGenerationLocked()
                    throw e
                } finally {
                    watchdog.cancel()
                }
            }
            // Flush: if thinking was expected but no think block ever
            // arrived, the whole buffered head is the answer — show it now.
            onToken(thinkParser.finish())
            // P0 diagnostics — stream summary in logcat.
            // Fix C — toolCalls is the automatic-tool-call-loop signal:
            // a large count with rawChars 0 means the model kept calling
            // tools instead of answering.
            val toolCalls = MusaTools.toolCallCount
            // C-030 — thoughtChars is a count only; no thought text here.
            Log.d("MusaChat", "P0 done: chunks=$chunkCount rawChars=${sb.length} thoughtChars=$thoughtChars toolCalls=$toolCalls")
            val elapsed = System.currentTimeMillis() - startMs
            // GenStats carries counts only — no raw text (thinking
            // included) is kept anywhere after the trace change (Fix 9).
            onDone(GenStats(elapsedMs = elapsed, chars = sb.length, toolCalls = toolCalls, thoughtChars = thoughtChars, thinkingMs = firstVisibleAtMs?.let { it - startMs }))
        } catch (e: CancellationException) {
            // Cancellation is cooperative: a new prompt cancels the old
            // stream (collectLatest) — never swallow it as a plain error.
            // C-043: belt-and-braces for any cancellation that bypassed
            // the stream-await catch below (idempotent — that catch
            // already cancelled + poison-marked on its paths): signal
            // the native stop and mark the conversation poisoned so the
            // next message never reuses it. Still inside withLock here.
            // F-1: if the Flow never started (cancelled inside
            // ensureConversation, before the collect), mark it ended
            // so the waiter closes promptly instead of waiting out a
            // Flow that never ran.
            if (!flowStarted.get()) flowCompletion.ended.set(true)
            cancelActiveGenerationLocked()
            throw e
        } catch (e: Throwable) {
            // P0 fix — a native failure is an Error (e.g.
            // UnsatisfiedLinkError), not an Exception: catching Exception
            // alone let it escape and kill the calling coroutine instead
            // of surfacing as a Failed generation.
            // Fix C — keep the tool-call count visible even on failure
            // (the ViewModel's generateFullText catch reads it directly).
            Log.d("MusaChat", "P0 error: toolCalls=${MusaTools.toolCallCount} thoughtChars=$thoughtChars error=${e.message}")
            onError(e)
        } finally {
            // C-038 — the thinking indicator always clears when the
            // stream ends, on every path (success, error, cancel).
            setThinkingActive(false)
        }
        } // conversationMutex.withLock
    }

    /**
     * P0 fix (build61) — visible text of one streamed [Message].
     *
     * [contentText] is the answer text for this chunk, read by the
     * caller via ThinkingChannelBudget.extractAnswer (i.e.
     * `Message.toString()`, `contents` only); text the native side
     * routed to a channel (e.g. thinking) lives in [Message.channels]
     * and would be lost. Non-thinking channel text is folded in so no
     * chunk is ever silently dropped; thinking/reasoning channels are
     * excluded by key — thinking is stripped by ThinkStreamParser from
     * content, never shown. Channel values are per-chunk deltas, like
     * content, so appending them is consistent with the content path.
     * C-030: the thought channel is read (and counted) separately by
     * the caller via extractThought and is never passed in here.
     */
    private fun visibleChunkText(message: Message, contentText: String): String {
        if (message.channels.isEmpty()) return contentText
        val extra = message.channels.entries
            .filterNot { (key, _) ->
                key.contains("think", ignoreCase = true) ||
                    key.contains("reason", ignoreCase = true)
            }
            .joinToString("") { it.value }
        return contentText + extra
    }
}

/**
 * C-033 — typed HTTP failure from the Gemini REST endpoint. The
 * [statusCode] is what [classifyCloudFailure] keys on (401 = invalid
 * key, 429 = rate limit, 5xx = retry once); the message keeps the old
 * wording so existing logcat greps still match.
 */
class GeminiHttpException(val statusCode: Int, message: String) : Exception(message)

/**
 * Minimal Gemini cloud client (REST, no extra dependencies). Used only when
 * the user enables cloud mode and pastes their own Gemini API key in
 * Settings. The key is stored only in the app's private preferences.
 */
object GeminiCloudClient {

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

    /** الاتصال الجاري، ليقطعه requestStop فعليًا عند إيقاف المستخدم. */
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    /** قطع المقبس الآن؛ إلغاء coroutine وحده لا يقطع قراءة حاجبة. */
    fun requestStop() {
        try {
            activeConnection?.disconnect()
        } catch (_: Throwable) {
        }
    }

    /**
     * C-038 — Gemini REST read timeout, 35 seconds (Gemini Round 4
     * final verdict on the code: the old 90s is lowered to
     * 35_000 ms — this CLOSES the earlier 30–45s range on 35s,
     * it does not pick 45s). Why 35: the single measured cloud
     * answer in the app took 1717ms, so 35s is ~20× headroom for
     * a slow network or a slow model; a read timeout is
     * classified ServerError and retried ONCE by
     * GeminiCloudModelClient, so the worst case for one turn is
     * ~70s of reads + connect timeouts — bounded, unlike 90s × 2.
     * 30s would be tighter on slow mobile data; 45s would leave
     * a hung turn waiting longer for no measured benefit. The
     * transport stays HttpURLConnection (OkHttp is already a
     * dependency for Live voice, but migrating this REST call to
     * it is a separate change, not this timeout fix) — the value
     * is what Gemini's verdict names, on the transport the code
     * actually uses.
     */
    const val READ_TIMEOUT_MS = 35_000

    fun buildRequestJson(
        prompt: String,
        history: List<Pair<String, String>>,
        images: List<com.musa.ai.cloud.CloudImage> = emptyList(),
        webTools: Set<String> = emptySet()
    ): String = buildRequestBody(prompt, history, images, webTools).toString()

    /**
     * Request body. When [webTools] is non-empty the model itself
     * decides whether to call get_weather / search_wikipedia
     * (functionDeclarations) — any phrasing, no regex routing.
     * Empty (planner, critic, tests) = plain chat, unchanged.
     */
    fun buildRequestBody(
        prompt: String,
        history: List<Pair<String, String>>,
        images: List<com.musa.ai.cloud.CloudImage> = emptyList(),
        webTools: Set<String> = emptySet()
    ): JSONObject {
        val contents = JSONArray()
        for ((role, text) in history) {
            val parts = JSONArray().put(JSONObject().put("text", text))
            contents.put(
                JSONObject()
                    .put("role", if (role == "user") "user" else "model")
                    .put("parts", parts)
            )
        }
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        for (image in images) {
            parts.put(JSONObject().put("inlineData", JSONObject()
                .put("mimeType", image.mimeType).put("data", image.base64Data)))
        }
        contents.put(JSONObject().put("role", "user").put("parts", parts))
        val body = JSONObject()
            .put("contents", contents)
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", CLOUD_SYSTEM_PROMPT))
                )
            )
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.7).put("maxOutputTokens", 1024)
            )
        val defs = com.musa.ai.connectors.ModelTools.defs(webTools)
        if (defs.isNotEmpty()) {
            val declarations = JSONArray()
            for (def in defs) {
                val properties = JSONObject()
                val required = JSONArray()
                for (param in def.params) {
                    val prop = JSONObject()
                        .put("type", "STRING")
                        .put("description", param.description)
                    param.enumValues?.let { values ->
                        val enumArray = JSONArray()
                        values.forEach { enumArray.put(it) }
                        prop.put("enum", enumArray)
                    }
                    properties.put(param.name, prop)
                    if (param.required) required.put(param.name)
                }
                declarations.put(
                    JSONObject()
                        .put("name", def.name)
                        .put("description", def.description)
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "OBJECT")
                                .put("properties", properties)
                                .put("required", required)
                        )
                )
            }
            body.put(
                "tools",
                JSONArray().put(JSONObject().put("functionDeclarations", declarations))
            )
        }
        return body
    }

    fun parseReply(json: String): String {
        val root = JSONObject(json)
        val candidates = root.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val content = candidates.getJSONObject(0).optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            sb.append(parts.getJSONObject(i).optString("text", ""))
        }
        return sb.toString().trim()
    }

    /** One model-requested tool call: name + structured arguments. */
    data class FunctionCall(
        val name: String,
        val args: Map<String, String> = emptyMap()
    ) {
        /** First/primary argument (single-arg tools, legacy tests). */
        val argument: String
            get() = com.musa.ai.connectors.ModelTools.def(name)
                ?.let { args[it.paramName] } ?: args.values.firstOrNull() ?: ""
    }

    fun parseFunctionCalls(json: String): List<FunctionCall> {
        val root = JSONObject(json)
        val candidates = root.optJSONArray("candidates") ?: return emptyList()
        if (candidates.length() == 0) return emptyList()
        val parts = candidates.getJSONObject(0)
            .optJSONObject("content")?.optJSONArray("parts") ?: return emptyList()
        val calls = mutableListOf<FunctionCall>()
        for (i in 0 until parts.length()) {
            val fc = parts.getJSONObject(i).optJSONObject("functionCall") ?: continue
            val name = fc.optString("name", "")
            if (name.isEmpty()) continue
            val argsJson = fc.optJSONObject("args")
            val args = mutableMapOf<String, String>()
            argsJson?.keys()?.forEach { key ->
                args[key] = argsJson.optString(key, "")
            }
            calls.add(FunctionCall(name, args))
        }
        return calls
    }

    /** The model content object, echoed back verbatim (keeps any
     *  thoughtSignature Gemini attached to the functionCall part). */
    fun modelContentOf(json: String): JSONObject? {
        val candidates = JSONObject(json).optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null
        return candidates.getJSONObject(0).optJSONObject("content")
    }

    fun functionResponsePart(name: String, result: String): JSONObject =
        JSONObject().put(
            "functionResponse",
            JSONObject()
                .put("name", name)
                .put("response", JSONObject().put("result", result))
        )

    suspend fun generate(
        apiKey: String,
        prompt: String,
        history: List<Pair<String, String>>,
        model: String = DEFAULT_MODEL,
        images: List<com.musa.ai.cloud.CloudImage> = emptyList(),
        webTools: Set<String> = emptySet(),
        phoneTaskHandler: com.musa.ai.connectors.PhoneTaskHandler? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val body = buildRequestBody(prompt, history, images, webTools)
            var reply = try {
                postGenerateContent(apiKey, model, body)
            } catch (e: GeminiHttpException) {
                // A model/endpoint rejecting tools must not break chat:
                // retry once plain (the model then answers from itself).
                if (e.statusCode == 400 && webTools.isNotEmpty()) {
                    return@withContext Result.success(
                        parseReply(
                            postGenerateContent(
                                apiKey, model,
                                buildRequestBody(prompt, history, images, emptySet())
                            )
                        )
                    )
                }
                throw e
            }
            // Model-driven tool loop: execute what the MODEL asked
            // for, hand the live result back, let it phrase the
            // final answer. At most MAX_TOOL_ROUNDS rounds. One
            // PhoneTaskGuard per user message caps run_phone_task
            // at one call; a decisive outcome (denial / awaiting
            // approval) ends the loop immediately.
            val guard = com.musa.ai.connectors.PhoneTaskGuard()
            var rounds = 0
            while (rounds < com.musa.ai.connectors.ModelTools.MAX_TOOL_ROUNDS) {
                val calls = parseFunctionCalls(reply)
                if (calls.isEmpty()) break
                rounds++
                val contents = body.getJSONArray("contents")
                modelContentOf(reply)?.let { contents.put(it) }
                val responseParts = JSONArray()
                for (call in calls) {
                    val outcome = com.musa.ai.connectors.ModelTools
                        .execute(call.name, call.args, guard, phoneTaskHandler)
                    if (outcome.endLoop) {
                        return@withContext Result.success(
                            outcome.userText ?: outcome.resultText
                        )
                    }
                    responseParts.put(
                        functionResponsePart(call.name, outcome.resultText)
                    )
                }
                contents.put(
                    JSONObject().put("role", "user").put("parts", responseParts)
                )
                if (rounds >= com.musa.ai.connectors.ModelTools.MAX_TOOL_ROUNDS) {
                    // Force a final text answer instead of another call.
                    body.put(
                        "toolConfig",
                        JSONObject().put(
                            "functionCallingConfig",
                            JSONObject().put("mode", "NONE")
                        )
                    )
                }
                reply = postGenerateContent(apiKey, model, body)
            }
            Result.success(parseReply(reply))
        } catch (e: CancellationException) {
            // الإلغاء لا يُبتلع ولا يتحول لخطأ عادي يطلق إعادة محاولة.
            activeConnection?.disconnect()
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** One POST to generateContent; throws [GeminiHttpException] on HTTP error. */
    private fun postGenerateContent(
        apiKey: String,
        model: String,
        body: JSONObject
    ): String {
        val url = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        )
        val conn = url.openConnection() as HttpURLConnection
        activeConnection = conn
        try {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.connectTimeout = 12_000
            conn.readTimeout = READ_TIMEOUT_MS
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val responseBody = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.readText() ?: ""
            if (code !in 200..299) {
                // سبب الخادم الحقيقي يصل للمستخدم بدل رسالة عامة صامتة،
                // مع حذف أي ظهور للمفتاح من المقتطف احتياطًا.
                val detail = responseBody.replace(apiKey, "•••").take(200).trim()
                throw GeminiHttpException(
                    code,
                    "خطأ من Gemini (HTTP $code)" +
                        if (detail.isNotEmpty()) ": $detail" else ". تأكد من المفتاح والإنترنت."
                )
            }
            return responseBody
        } finally {
            conn.disconnect()
            if (activeConnection === conn) activeConnection = null
        }
    }
}
