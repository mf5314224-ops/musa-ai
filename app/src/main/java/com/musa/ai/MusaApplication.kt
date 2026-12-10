package com.musa.ai

import android.app.Application
import android.content.Context
import android.util.Log
import com.musa.ai.cloud.CloudModels
import com.musa.ai.data.AgentLedger
import com.musa.ai.debate.DebateConfig
import com.musa.ai.debate.DebateIntegration
import com.musa.ai.debate.InAppCriticClient
import com.musa.ai.debate.LocalModelProposalGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.musa.ai.data.ChatHistoryStore
import com.musa.ai.memory.MemoryStore
import com.musa.ai.metrics.MetricsStore
import com.musa.ai.privacy.PiiRedactor

/**
 * Application class: owns the application-scoped singletons.
 *
 * - [llmRepository]: the one LiteRT-LM engine owner (never a ViewModel).
 * - [agentLedger]: the durable Room ledger for agent runs.
 * - [piiRedactor]: the PII gateway for the cloud fallback.
 * - [memoryStore]: the Phase 2.1 three-tier memory + macros (same Room DB).
 *
 * The AgentRunner itself is built in the ViewModel, because it needs the
 * ViewModel's navigation and model-reply callbacks.
 */
class MusaApplication : Application() {

    val llmRepository: LlmEngineRepository by lazy { LlmEngineRepository(this) }

    val agentLedger: AgentLedger by lazy { AgentLedger(this) }

    val piiRedactor: PiiRedactor by lazy { PiiRedactor() }

    val memoryStore: MemoryStore by lazy { MemoryStore(agentLedger) }

    /** Phase 3.0 — in-app performance metrics (same Room ledger). */
    val metricsStore: MetricsStore by lazy { MetricsStore(agentLedger) }

    /** Fix 1 — durable conversation history (chat_messages table, same Room DB). */
    val chatHistoryStore: ChatHistoryStore by lazy { ChatHistoryStore(agentLedger) }

    /** Debate loop scope: app-lifetime, never cancelled by a screen. */
    private val debateScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        installInAppDebate()
        Thread { runCatching { CaptureCleanup.clean(this) } }.start()
    }

    /**
     * Round 7 — activate Debate in-app (option 3, no middleman):
     * proposal = loaded on-device model, critic "gemini" = cloud
     * Gemini with the Settings key, second critic slot = the same
     * loaded on-device model (labelled local-qwen, never ChatGPT).
     *
     * Installing only CONSTRUCTS the loop; it never starts it. The
     * loop starts only from Mahmoud's explicit «ابدأ المناظرة» tap
     * and stops only by his explicit stop buttons (standing rule).
     *
     * stopOnUnknownCost=false is REQUIRED here: free-tier Gemini
     * returns no USD cost, so true would block every cloud call
     * after round 1. The real guard is the hard request budget
     * (18 cloud calls/run, under the 20/day/project/model quota).
     *
     * A failure here must never crash app launch: the Debate screen
     * then honestly shows «غير مفعّلة بعد» instead.
     */
    private fun installInAppDebate() {
        try {
            val prefs = getSharedPreferences("musa_ai_prefs", Context.MODE_PRIVATE)
            // Only a model that is actually loaded; null = template
            // proposal fallback + local critic NO_CRITIQUE, honestly.
            val modelProvider: () -> ModelInfo? = {
                ModelCatalog.ALL.firstOrNull { llmRepository.isLoaded(it.id) }
            }
            DebateIntegration.install(
                application = this,
                config = DebateConfig(
                    middlemanBaseUrl = "", // unused in in-app mode
                    // Debate critic is Gemini-only: a selected
                    // OpenRouter/Groq chat model must not leak in here.
                    geminiModel = prefs.getString(
                        "selected_cloud_model", CloudModels.DEFAULT_ID
                    )?.takeIf {
                        CloudModels.byId(it)?.provider ==
                            com.musa.ai.cloud.CloudProvider.GEMINI
                    } ?: CloudModels.DEFAULT_ID,
                    // Second slot is the local model in in-app mode.
                    chatGptModel = prefs.getString(
                        "selected_model", ModelCatalog.DEFAULT.id
                    ) ?: ModelCatalog.DEFAULT.id,
                    stopOnUnknownCost = false
                ),
                scope = debateScope,
                proposalGenerator = LocalModelProposalGenerator(
                    repository = llmRepository,
                    modelProvider = modelProvider
                ),
                criticClient = InAppCriticClient(
                    apiKeyProvider = { prefs.getString("gemini_key", "") ?: "" },
                    repository = llmRepository,
                    modelProvider = modelProvider,
                    maxCloudRequestsPerRun = 18
                )
            )
        } catch (e: Exception) {
            Log.e("MusaApplication", "Debate install failed; debate stays inactive", e)
        }
    }
}
