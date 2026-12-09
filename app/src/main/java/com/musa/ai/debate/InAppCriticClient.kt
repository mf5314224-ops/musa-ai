package com.musa.ai.debate

import com.musa.ai.ConversationMode
import com.musa.ai.GenerationConfig
import com.musa.ai.GenerationUpdate
import com.musa.ai.LlmEngineRepository
import com.musa.ai.ModelInfo
import com.musa.ai.cloud.CloudCallOutcome
import com.musa.ai.cloud.CloudError
import com.musa.ai.cloud.CloudModelClient
import com.musa.ai.cloud.CloudModels
import com.musa.ai.cloud.GeminiCloudModelClient
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

// ============================================================================
// Round 7 — InAppCriticClient: Debate WITHOUT a middleman server.
// ----------------------------------------------------------------------------
// Owner decision 2026-12-09: implement all three debate transports;
// this is option 3 (in-app). The orchestrator already talks to critics
// through the [CriticClient] interface, so NO orchestrator change is
// needed: this class replaces MiddlemanCriticClient at install time.
//
// Roles in one round (ping-pong Qwen <-> Gemini):
//   proposal  = on-device Qwen via LocalModelProposalGenerator (exists)
//   "gemini"  = cloud Gemini direct REST via GeminiCloudModelClient,
//               using the owner's key already in Settings prefs
//               (musa_ai_prefs / gemini_key). Key is read per call via
//               [apiKeyProvider], never stored/logged here.
//   "chatgpt" = SLOT REUSED for the on-device Qwen critic (no ChatGPT,
//               no server). CritiqueResult.critic is reported honestly
//               as "local-qwen"; the orchestrator's merge/log still call
//               the slot chatGptPosition — relabel in UI/log (see notes).
//
// Cost guard: Gemini free tier returns no USD cost, so costUsd stays
// null (never invented). That means DebateConfig MUST set
// stopOnUnknownCost=false for in-app mode, otherwise
// DebateCostTracker.shouldAllowCloudCall() blocks every call after
// round 1. The real guard here is a hard cloud-request budget:
// [maxCloudRequestsPerRun] (default 18, under the ~20/day/project/model
// free quota; owner picks). When the budget is spent, critique
// throws MiddlemanException("429 ...") so the orchestrator's existing
// retry/backoff + NO_CRITIQUE recording handles it; the loop itself
// still ends ONLY on Mahmoud's explicit stop (standing rule).
// Local Qwen calls cost nothing and are not budgeted.
// ============================================================================

/** Parses a critic reply. Pure + unit-testable. */
object CritiqueParser {
    /**
     * Expected reply: one JSON object
     * {"verdict":"APPROVE|REVISE|REJECT","critique":"...","suggestions":["..."]}
     * Models often wrap JSON in prose/fences, so we extract the first
     * {...} block. Unparseable reply => REVISE with the raw text as the
     * critique (never silently APPROVE).
     */
    fun parse(raw: String): Triple<String, String, List<String>> {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start in 0 until end) {
            try {
                val json = JSONObject(raw.substring(start, end + 1))
                val verdict = json.optString("verdict", "REVISE").uppercase()
                    .takeIf { it in setOf("APPROVE", "REVISE", "REJECT") } ?: "REVISE"
                val suggestions = mutableListOf<String>()
                json.optJSONArray("suggestions")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optString(i).takeIf { it.isNotBlank() }?.let(suggestions::add)
                    }
                }
                return Triple(verdict, json.optString("critique", raw.trim()), suggestions)
            } catch (_: Exception) {
                // fall through to raw-text REVISE
            }
        }
        return Triple("REVISE", raw.trim().take(2000), emptyList())
    }

    fun prompt(criticRole: String, item: DebateItem, round: Int, proposal: String): String =
        """
        You are the $criticRole critic in Musa's engineering council, round $round.
        Item ${item.id}: ${item.title}. ${item.description}
        Proposal to judge:
        $proposal
        Reply with ONE JSON object only, no markdown fence:
        {"verdict":"APPROVE|REVISE|REJECT","critique":"short reason","suggestions":["concrete change"]}
        A suggestion that is a code edit must use exactly: EDIT <relativePath> :: <oldText> => <newText>
        """.trimIndent()
}

class InAppCriticClient(
    /** Reads the owner's Gemini key from prefs per call; "" = not entered. */
    private val apiKeyProvider: () -> String,
    private val repository: LlmEngineRepository,
    /** Loaded on-device model, or null. App layer owns selection. */
    private val modelProvider: () -> ModelInfo?,
    private val cloudClient: CloudModelClient = GeminiCloudModelClient(),
    /** Hard cap on cloud calls per app run; owner-picked. 0 = cloud off.
     *  Default 18 stays under the observed 20/day/project/model free quota. */
    val maxCloudRequestsPerRun: Int = 18
) : CriticClient {

    private val cloudCalls = AtomicInteger(0)

    fun cloudCallsUsed(): Int = cloudCalls.get()

    override suspend fun critique(
        critic: String,
        model: String,
        item: DebateItem,
        round: Int,
        proposal: String,
        temperature: Double
    ): CritiqueResult = when (critic) {
        "gemini" -> geminiCritique(model, item, round, proposal)
        // Orchestrator's second slot; in-app it is the local Qwen critic.
        "chatgpt" -> localCritique(item, round, proposal)
        else -> throw MiddlemanException("Unknown critic slot: $critic")
    }

    private suspend fun geminiCritique(
        model: String, item: DebateItem, round: Int, proposal: String
    ): CritiqueResult {
        val key = apiKeyProvider()
        if (key.isBlank()) {
            // 4xx-style: orchestrator fails this critic fast, round
            // records NO_CRITIQUE; UI must tell owner to enter key.
            throw MiddlemanException("400 Gemini key missing in Settings")
        }
        if (cloudCalls.incrementAndGet() > maxCloudRequestsPerRun) {
            throw MiddlemanException(
                "429 in-app cloud budget spent ($maxCloudRequestsPerRun calls/run)"
            )
        }
        val modelId = CloudModels.byId(model)?.id ?: CloudModels.DEFAULT_ID
        return when (val outcome = cloudClient.generate(
            apiKey = key,
            modelId = modelId,
            prompt = CritiqueParser.prompt("Gemini architect/performance", item, round, proposal),
            history = emptyList()
        )) {
            is CloudCallOutcome.Success -> {
                val (verdict, critique, suggestions) = CritiqueParser.parse(outcome.text)
                CritiqueResult(
                    critic = "gemini", model = modelId, verdict = verdict,
                    critique = critique, suggestions = suggestions,
                    costUsd = null, // free tier: unknown, never invented
                    promptTokens = null, completionTokens = null,
                    requestId = null
                )
            }
            is CloudCallOutcome.Failure -> throw MiddlemanException(
                when (outcome.error) {
                    CloudError.RateLimited -> "429 Gemini rate limited"
                    CloudError.ServerError -> "503 Gemini server error"
                    CloudError.NoInternet -> "503 no internet for Gemini"
                    else -> "400 Gemini: ${outcome.error.userMessage}"
                }
            )
        }
    }

    private suspend fun localCritique(
        item: DebateItem, round: Int, proposal: String
    ): CritiqueResult {
        val model = modelProvider()
            ?: throw MiddlemanException("400 no local model selected for Qwen critic")
        if (!repository.isLoaded(model.id)) {
            throw MiddlemanException("400 local model ${model.id} not loaded")
        }
        var finalText = ""
        repository.generateFlow(
            model = model,
            prompt = CritiqueParser.prompt("local Qwen product/UX", item, round, proposal),
            thinkingEnabled = false,
            mode = ConversationMode.CHAT,
            generationConfig = GenerationConfig.STAGE_1
        ).collect { update ->
            when (update) {
                is GenerationUpdate.Token -> finalText = update.fullText
                is GenerationUpdate.Done -> finalText = update.finalText.ifEmpty { finalText }
                is GenerationUpdate.ThinkingActive -> { /* thinking off */ }
            }
        }
        if (finalText.isBlank()) {
            throw MiddlemanException("503 local Qwen critic returned empty reply")
        }
        val (verdict, critique, suggestions) = CritiqueParser.parse(finalText)
        return CritiqueResult(
            critic = "local-qwen", model = model.id, verdict = verdict,
            critique = critique, suggestions = suggestions,
            costUsd = 0.0, // on-device: truly zero
            promptTokens = null, completionTokens = null, requestId = null
        )
    }
}
