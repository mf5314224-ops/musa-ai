package com.musa.ai.agent

/**
 * Hybrid routing (Gemini's conditional approval, 2026-12-25):
 *
 * - Cloud model selected + key present + online → FUNCTION_CALLING:
 *   the model itself decides intent and tool use (get_weather /
 *   search_wikipedia / run_phone_task) in any phrasing. Keyword
 *   routing must not intercept the message first.
 * - Local model, missing key, or offline → KEYWORD_FALLBACK: the
 *   existing deterministic routing (Planner.classifyTurn +
 *   MainActivity actionWords + WebConnectors.parseQuery) decides,
 *   exactly as before. It is kept, not deleted.
 * - Cloud fails mid-turn with 429 / no-internet → the caller may
 *   fall back for THIS message via [shouldFallbackAfterCloudFailure],
 *   saying so plainly to the user (never a silent substitution).
 *
 * Greetings and pending-approval yes/no stay deterministic in both
 * modes: they are handled before this router is consulted.
 * Pure logic, no Android imports, unit-tested.
 */
object HybridRouter {

    enum class Mode { FUNCTION_CALLING, KEYWORD_FALLBACK }

    fun decide(
        cloudEnabled: Boolean,
        hasProviderKey: Boolean,
        online: Boolean
    ): Mode =
        if (cloudEnabled && hasProviderKey && online) Mode.FUNCTION_CALLING
        else Mode.KEYWORD_FALLBACK

    /**
     * After a cloud failure, fall back to keyword routing only for
     * rate-limit / offline failures and only when the message
     * actually looks like a phone task — a plain question that hit
     * a 429 gets the honest error, not a local-model substitution.
     */
    fun shouldFallbackAfterCloudFailure(
        rateLimitedOrOffline: Boolean,
        looksLikePhoneTask: Boolean,
        phoneControlEnabled: Boolean
    ): Boolean = rateLimitedOrOffline && looksLikePhoneTask && phoneControlEnabled
}
