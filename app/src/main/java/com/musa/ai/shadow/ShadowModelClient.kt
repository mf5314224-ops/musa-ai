package com.musa.ai.shadow

import android.content.Context
import com.musa.ai.ConversationMode
import com.musa.ai.GenerationUpdate
import com.musa.ai.LlmEngineRepository
import com.musa.ai.ModelCatalog
import com.musa.ai.ModelInfo
import com.musa.ai.ModelManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The model behind the shadow trial: suggest text in, suggestion text
 * out. Implementations must be ON-PHONE ONLY. There is deliberately no
 * screenshot parameter and no network type anywhere in this interface,
 * so "no screenshots to a server" holds by construction.
 *
 * A future verified Sico-GUI 2B `.litertlm` would implement this same
 * interface; today that file does not exist (see [ShadowModels] doc),
 * so the only implementation is the closest existing local model.
 */
interface ShadowModelClient {
    /** Honest identity shown to Mahmoud before every approval. */
    val modelLabelAr: String

    fun readiness(): ShadowModelReadiness

    /** Returns the model's raw reply text, or a failure with an Arabic reason. */
    suspend fun suggestRaw(prompt: String): Result<String>
}

sealed class ShadowModelReadiness {
    data object Ready : ShadowModelReadiness()
    data class NotReady(val reasonAr: String) : ShadowModelReadiness()
}

/**
 * Closest local path that exists today: Qwen3 1.7B from the existing
 * catalog (932MB, no token), run through the existing LiteRT-LM
 * [LlmEngineRepository] in CHAT mode (no tools registered, so the model
 * cannot execute anything itself), thinking off, text input only.
 *
 * This is NOT Sico-GUI and NOT vision: it reads accessibility-tree
 * text. The label says so, in Arabic, everywhere it is shown.
 *
 * Safety choices:
 *  - Only small catalog models are accepted ([ALLOWED_MODEL_IDS]).
 *    A 9B model is rejected in init — no 9B on the phone, per the
 *    study and Mahmoud's order. Gemma is not offered here either.
 *  - The client never loads or swaps models by itself. If Qwen3 1.7B
 *    is not downloaded or not the currently loaded model, it reports
 *    NotReady with instructions instead of silently replacing the
 *    model Mahmoud chose.
 *  - The shadow conversation is isolated: a fresh session before and
 *    after each suggestion, so screen text never leaks into the main
 *    chat context (and chat context never leaks into the trial).
 *    Trade-off, stated honestly: this resets the local model's chat
 *    memory; the visible chat history in the app is untouched.
 */
class LocalCatalogShadowClient(
    private val context: Context,
    private val repository: LlmEngineRepository,
    private val model: ModelInfo = ModelCatalog.QWEN_17B
) : ShadowModelClient {

    init {
        require(model.id in ALLOWED_MODEL_IDS) {
            "Shadow trial accepts only small local models $ALLOWED_MODEL_IDS, got ${model.id}. " +
                "No 9B on the phone."
        }
    }

    override val modelLabelAr: String =
        "نموذج محلي ${model.displayName} — يقرأ نص عناصر الشاشة فقط، " +
            "ليس Sico-GUI ولا يرى صورة الشاشة"

    override fun readiness(): ShadowModelReadiness {
        if (!ModelManager.isDownloaded(context, model)) {
            return ShadowModelReadiness.NotReady(
                "نموذج ${model.displayName} (${model.sizeLabel}) لسه مش منزّل على التليفون. " +
                    "نزّله من الإعدادات الأول، وبعدين جرّب."
            )
        }
        if (!repository.isLoaded(model.id)) {
            return ShadowModelReadiness.NotReady(
                "نموذج ${model.displayName} مش هو النموذج الشغال دلوقتي. " +
                    "اختاره من فوق في المحادثة الأول — مش هنبدّل النموذج من وراك."
            )
        }
        return ShadowModelReadiness.Ready
    }

    override suspend fun suggestRaw(prompt: String): Result<String> {
        val readiness = readiness()
        if (readiness is ShadowModelReadiness.NotReady) {
            return Result.failure(IllegalStateException(readiness.reasonAr))
        }
        return try {
            repository.newSession()
            try {
                val done = withTimeoutOrNull(SUGGEST_TIMEOUT_MS) {
                    repository.generateFlow(
                        model = model,
                        prompt = prompt,
                        thinkingEnabled = false,
                        mode = ConversationMode.CHAT
                    ).first { it is GenerationUpdate.Done } as GenerationUpdate.Done
                } ?: return Result.failure(
                    IllegalStateException("النموذج المحلي اتأخر زيادة — وقفنا الاقتراح بأمان، مفيش تنفيذ.")
                )
                val text = done.finalText.trim()
                if (text.isEmpty()) {
                    Result.failure(
                        IllegalStateException("النموذج المحلي رد رد فاضي — مفيش خطوة مقترحة.")
                    )
                } else {
                    Result.success(text)
                }
            } finally {
                // Isolate: screen text must not stay in chat context.
                runCatching { repository.newSession() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(
                IllegalStateException("النموذج المحلي فشل: ${e.message ?: e.javaClass.simpleName}")
            )
        }
    }

    companion object {
        /**
         * Stage-2 scope is the ~2B class only. Qwen3 1.7B is the
         * closest existing catalog model; 0.6B is the faster/weaker
         * fallback. 4B needs a separate decision from Mahmoud after
         * the 2B-class trial; 9B is never allowed here.
         */
        val ALLOWED_MODEL_IDS: Set<String> = setOf(
            ModelCatalog.QWEN_17B.id,
            ModelCatalog.QWEN_06B.id
        )

        const val SUGGEST_TIMEOUT_MS: Long = 120_000L
    }
}
