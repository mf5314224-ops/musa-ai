package com.musa.ai.voice

/**
 * Round 10 — voice order routing (pure, unit-testable).
 *
 * A spoken line becomes an agent order ONLY when it carries an explicit
 * routing phrase (e.g. "ابعت للوكلاء", "قول لمشرف"). Ordinary voice
 * chat is never routed. Sensitive orders are flagged and must be
 * confirmed on screen before anything is written.
 */
object VoiceOrderRouter {

    data class RoutedOrder(
        val target: String,
        val council: Boolean,
        val text: String,
        val sensitive: Boolean
    )

    private val targetPhrases = listOf(
        "مشرف" to "instinct",
        "instinct" to "instinct",
        "جيميناي" to "gemini",
        "gemini" to "gemini",
        "جروك" to "grok",
        "grok" to "grok",
        "المنسق" to "coordinator",
        "المنسّق" to "coordinator",
        "المجلس" to "auto",
        "مجلس" to "auto",
        "الوكلاء" to "auto",
        "موسى" to "muse"
    )

    private val routingVerbs = listOf(
        "ابعت", "ابعث", "قول", "قل", "أمر", "امر", "اطلب", "كلف", "كلّف"
    )

    private val sensitiveWords = listOf(
        "ابعت رسالة", "ابعث رسالة", "واتساب", "احذف", "امسح", "ادفع",
        "اشتري", "كلمة السر", "باسورد", "توكن", "delete", "pay", "send message"
    )

    fun route(spoken: String): RoutedOrder? {
        val text = spoken.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        val targetHit = targetPhrases.firstOrNull { (phrase, _) -> phrase in lower }
            ?: return null
        if (routingVerbs.none { it in lower }) return null
        val council = "المجلس" in lower || "مجلس" in lower
        // Order text = what follows the target phrase when present.
        val idx = lower.indexOf(targetHit.first)
        val after = text.substring(idx + targetHit.first.length)
            .trim(' ', ':', '،', ',')
        val orderText = after.ifBlank { text }
        if (orderText.length < 3) return null
        return RoutedOrder(
            target = targetHit.second,
            council = council,
            text = orderText,
            sensitive = sensitiveWords.any { it in lower }
        )
    }
}
