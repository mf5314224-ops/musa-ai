package com.musa.ai.generation

import com.musa.ai.ConversationMode
import com.musa.ai.GenerationUpdate
import com.musa.ai.LlmEngineRepository
import com.musa.ai.ModelInfo
import com.musa.ai.cloud.CloudCallOutcome
import com.musa.ai.cloud.CloudModelClient
import com.musa.ai.GenStats
import com.musa.ai.cloud.CloudImage
import com.musa.ai.cloud.StoppableCloudClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicLong

/**
 * عقد التوليد الموحد (مرحلة الهندسة 2026-12-19).
 *
 * قبل هذا العقد كان للمحلي عقد ([GenerationUpdate]) وللسحابي عقد آخر
 * ([CloudCallOutcome])، والواجهة تلحمهما بمهلها الخاصة — فكانت مهلة
 * الشاشة تقتل الرد والخطأ معًا. الآن كل توليد، محليًا كان أو سحابيًا،
 * يمر بنفس الأحداث وبنفس هوية الطلب، والإيقاف صريح عبر [GenerationEngine.requestStop].
 */
sealed interface GenerationEvent {
    val requestId: Long

    data class Started(override val requestId: Long) : GenerationEvent
    data class Token(override val requestId: Long, val fullText: String) : GenerationEvent
    data class Thinking(override val requestId: Long, val active: Boolean) : GenerationEvent
    data class Done(
        override val requestId: Long,
        val finalText: String,
        val stats: GenStats? = null,
        val cloudElapsedMs: Long? = null,
        val cloudAttempts: Int? = null
    ) : GenerationEvent

    /** [reasonAr] سبب عربي واضح يصل للمستخدم كما هو، لا صمت ولا «تم الإيقاف» غامض. */
    data class Failed(
        override val requestId: Long, val reasonAr: String, val cause: Throwable? = null,
        val cloudElapsedMs: Long? = null, val cloudAttempts: Int? = null,
        val errorType: String? = null
    ) : GenerationEvent
    data class Stopped(override val requestId: Long) : GenerationEvent
}

/** طلب توليد واحد بهوية ثابتة من البدء حتى النهاية. */
data class GenerationRequest(
    val requestId: Long,
    val prompt: String,
    val history: List<Pair<String, String>> = emptyList(),
    val images: List<CloudImage> = emptyList(),
    /** Model-driven tools offered this turn (cloud chat only). */
    val webTools: Set<String> = emptySet(),
    /** Guarded run_phone_task executor for this turn, if enabled. */
    val phoneTaskHandler: com.musa.ai.connectors.PhoneTaskHandler? = null
)

interface GenerationEngine {
    fun events(request: GenerationRequest): Flow<GenerationEvent>

    /** إيقاف فوري يصل للمحرك نفسه، لا إلغاء coroutine فقط. */
    fun requestStop(requestId: Long)
}

/**
 * مالك دورة حياة الدور الواحد: هوية طلب متزايدة، ونهاية واحدة.
 *
 * القاعدة التي تحل التعليق: مهلة طلب سابق أو رد متأخر أو إيقاف قديم
 * لا يستطيع لمس طلب لاحق، لأن كل نهاية تُفحص ضد الهوية الحالية،
 * و[finish] يرجع true مرة واحدة فقط لصاحب الطلب الحالي — وهو الموضع
 * الوحيد الذي يصفّر isGenerating في مسار الإرسال.
 */
class GenerationTurnOwner {
    private val nextId = AtomicLong(0L)
    private val activeId = AtomicLong(0L)

    /** يبدأ دورًا جديدًا ويرجع هويته. أي دور سابق يصبح قديمًا فورًا. */
    fun begin(): Long {
        val id = nextId.incrementAndGet()
        activeId.set(id)
        return id
    }

    fun isCurrent(requestId: Long): Boolean =
        requestId != 0L && activeId.get() == requestId

    fun currentId(): Long = activeId.get()

    /**
     * نهاية الدور: true فقط إن كان [requestId] هو الحالي، وعندها
     * يُخلى مكانه. نهاية متأخرة لطلب قديم ترجع false ولا تلمس الحالي.
     */
    fun finish(requestId: Long): Boolean =
        requestId != 0L && activeId.compareAndSet(requestId, 0L)

    /** إبطال الدور الحالي عند إيقاف المستخدم؛ يرجع هويته أو 0 إن لم يوجد. */
    fun invalidateCurrent(): Long = activeId.getAndSet(0L)
}

/** محرك محلي عبر عقد موحد: يترجم [GenerationUpdate] إلى [GenerationEvent]. */
class LocalGenerationEngine(
    private val repository: LlmEngineRepository,
    private val model: ModelInfo,
    private val thinkingEnabled: Boolean,
    private val mode: ConversationMode = ConversationMode.CHAT
) : GenerationEngine {

    override fun events(request: GenerationRequest): Flow<GenerationEvent> = flow {
        emit(GenerationEvent.Started(request.requestId))
        var lastText = ""
        try {
            repository.generateFlow(model, request.prompt, thinkingEnabled, mode)
                .collect { update ->
                    when (update) {
                        is GenerationUpdate.Token -> {
                            if (update.fullText.isNotBlank()) lastText = update.fullText
                            emit(GenerationEvent.Token(request.requestId, update.fullText))
                        }
                        is GenerationUpdate.ThinkingActive ->
                            emit(GenerationEvent.Thinking(request.requestId, update.active))
                        is GenerationUpdate.Done ->
                            emit(
                                GenerationEvent.Done(
                                    request.requestId,
                                    update.finalText.ifBlank { lastText },
                                    stats = update.stats
                                )
                            )
                    }
                }
        } catch (e: CancellationException) {
            emit(GenerationEvent.Stopped(request.requestId))
            throw e
        } catch (e: Throwable) {
            emit(
                GenerationEvent.Failed(
                    request.requestId,
                    "تعذّر توليد الرد على الهاتف: ${e.message ?: "خطأ غير معروف"}", cause = e
                )
            )
        }
    }

    override fun requestStop(requestId: Long) {
        repository.requestStop()
    }
}

/** محرك سحابي عبر نفس العقد: الرد كامل مرة واحدة أو سبب خطأ واضح. */
class CloudGenerationEngine(
    private val client: CloudModelClient,
    private val apiKey: String,
    private val modelId: String,
    private val streaming: (suspend (String, List<Pair<String, String>>, List<CloudImage>) -> Flow<String>)? = null
) : GenerationEngine {

    @Volatile
    private var stoppedRequestId: Long = 0L

    override fun events(request: GenerationRequest): Flow<GenerationEvent> = flow {
        emit(GenerationEvent.Started(request.requestId))
        // Tool calling needs the whole reply (tool_calls arrive
        // complete, not as text deltas): with tools on, this turn
        // is non-streaming and the final text lands at once.
        if (streaming != null && request.webTools.isEmpty()) {
            var acc = ""
            try {
                streaming.invoke(request.prompt, request.history, request.images).collect { delta ->
                    acc += delta
                    emit(GenerationEvent.Token(request.requestId, acc))
                }
            } catch (e: CancellationException) {
                emit(GenerationEvent.Stopped(request.requestId)); throw e
            } catch (e: Exception) { /* يسقط للنداء الواحد */ }
            if (acc.isNotBlank()) {
                emit(GenerationEvent.Done(request.requestId, acc, cloudAttempts = 1))
                return@flow
            }
        }
        val outcome = try {
            client.generate(apiKey, modelId, request.prompt, request.history, request.images, request.webTools, request.phoneTaskHandler)
        } catch (e: CancellationException) {
            emit(GenerationEvent.Stopped(request.requestId))
            throw e
        }
        if (stoppedRequestId == request.requestId) {
            emit(GenerationEvent.Stopped(request.requestId))
            return@flow
        }
        when (outcome) {
            is CloudCallOutcome.Success ->
                emit(GenerationEvent.Done(request.requestId, outcome.text,
                    cloudElapsedMs = outcome.elapsedMs, cloudAttempts = outcome.attempts))
            is CloudCallOutcome.Failure ->
                emit(GenerationEvent.Failed(request.requestId, outcome.error.userMessage,
                    cloudElapsedMs = outcome.elapsedMs, cloudAttempts = outcome.attempts,
                    errorType = outcome.error::class.simpleName))
        }
    }

    override fun requestStop(requestId: Long) {
        stoppedRequestId = requestId
        // قطع المقبس فعليًا إن كان العميل يدعم الإيقاف الأصلي.
        (client as? StoppableCloudClient)?.requestStop()
    }
}
