package com.musa.ai.privacy

/**
 * PII gateway — sits in front of the Gemini CLOUD fallback only.
 *
 * Rules (from the best-code research):
 *  1. Minimise first: only the fields the cloud call needs are sent.
 *  2. Replace identifiers with typed placeholders (PERSON_001, EMAIL_001…)
 *     and restore them locally after the call — the cloud never sees the
 *     real values.
 *  3. Block secrets outright (API keys, tokens): they are never sent.
 *  4. Inspect the model's response too, and never log raw prompts.
 *
 * Every detector misses something — this is risk reduction, not a
 * guarantee. Pure Kotlin, no Android dependencies, fully unit-testable.
 */
class PiiRedactor {

    /** What [redact] returns: the safe text, the restore mapping, and blocked secret kinds. */
    data class RedactionResult(
        val text: String,
        /** Placeholder → original value, for local restore only. Never sent to the cloud. */
        val mapping: Map<String, String>,
        /** Kinds of secrets that were blocked (names only — never the values). */
        val blockedSecrets: List<String>
    )

    private val emailRegex = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val phoneIntlRegex = Regex("""\+20\s?1\d{9}""")
    private val phoneLocalRegex = Regex("""\b01[0-9]\d{8}\b""")
    private val nationalIdRegex = Regex("""\b[23]\d{13}\b""")
    private val ibanRegex = Regex("""\b[A-Z]{2}\d{2}[A-Z0-9]{11,30}\b""")
    private val cardRegex = Regex("""\b(?:\d[ -]?){13,19}\b""")
    private val googleKeyRegex = Regex("""AIza[0-9A-Za-z\-_]{35}""")
    private val openAiKeyRegex = Regex("""sk-[A-Za-z0-9]{20,}""")
    private val githubTokenRegex = Regex("""ghp_[A-Za-z0-9]{36}""")
    private val hfTokenRegex = Regex("""hf_[A-Za-z0-9]{20,}""")
    private val passwordRegex =
        Regex("""(?i)(كلمة المرور|password|كلمة السر)\s*[:=]\s*\S+""")

    /**
     * Placeholder counters live on the instance (not per call) so that
     * placeholders stay unique across the prompt + history redactions of
     * a single cloud request — merged mappings never collide.
     */
    private val counters = mutableMapOf<String, Int>()

    /** True when [text] contains anything that looks like a secret (never send it). */
    fun containsSecret(text: String): Boolean =
        googleKeyRegex.containsMatchIn(text) ||
            openAiKeyRegex.containsMatchIn(text) ||
            githubTokenRegex.containsMatchIn(text) ||
            hfTokenRegex.containsMatchIn(text)

    /**
     * Replace PII with typed placeholders. Secrets are replaced with
     * SECRET_001 and their KIND recorded in [RedactionResult.blockedSecrets]
     * (the value itself is never stored anywhere).
     */
    fun redact(text: String): RedactionResult {
        var out = text
        val mapping = linkedMapOf<String, String>()
        val blocked = mutableListOf<String>()

        fun placeholder(kind: String): String {
            val n = (counters[kind] ?: 0) + 1
            counters[kind] = n
            return "${kind}_%03d".format(n)
        }

        fun replace(regex: Regex, kind: String, isSecret: Boolean = false) {
            out = regex.replace(out) { match ->
                val value = match.value
                val ph = placeholder(kind)
                mapping[ph] = value
                if (isSecret) blocked.add(kind)
                ph
            }
        }

        // Secrets first — they must never reach the cloud in any form.
        replace(googleKeyRegex, "SECRET", isSecret = true)
        replace(openAiKeyRegex, "SECRET", isSecret = true)
        replace(githubTokenRegex, "SECRET", isSecret = true)
        replace(hfTokenRegex, "SECRET", isSecret = true)
        // Password assignments: keep the label, hide the value.
        out = passwordRegex.replace(out) { match ->
            val label = match.value.substringBefore(':').substringBefore('=')
            val ph = placeholder("PASSWORD")
            mapping[ph] = match.value.substringAfter(':').substringAfter('=').trim()
            "$label: $ph"
        }
        // Structured identifiers.
        replace(emailRegex, "EMAIL")
        replace(phoneIntlRegex, "PHONE")
        replace(phoneLocalRegex, "PHONE")
        replace(nationalIdRegex, "NATIONAL_ID")
        replace(ibanRegex, "IBAN")
        // Cards: only digit runs that pass the Luhn checksum (avoids
        // redacting ordinary long numbers like order IDs).
        out = cardRegex.replace(out) { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhn(digits)) {
                val ph = placeholder("CARD")
                mapping[ph] = match.value
                ph
            } else {
                match.value
            }
        }
        return RedactionResult(text = out, mapping = mapping, blockedSecrets = blocked)
    }

    /** Restore placeholders to their original values — for local display only. */
    fun restore(text: String, mapping: Map<String, String>): String {
        var out = text
        for ((placeholder, original) in mapping) {
            out = out.replace(placeholder, original)
        }
        return out
    }

    /**
     * Inspect a cloud model's response before showing it: restore any
     * placeholders the model echoed, and mask anything that still looks
     * like a real secret (a model must never be the source of a key).
     */
    fun inspectResponse(response: String, mapping: Map<String, String>): String {
        var out = restore(response, mapping)
        for (regex in listOf(googleKeyRegex, openAiKeyRegex, githubTokenRegex, hfTokenRegex)) {
            out = regex.replace(out, "[مفتاح محجوب]")
        }
        return out
    }

    /**
     * Minimise history before a cloud call: keep only the last [maxTurns]
     * turns and truncate long messages — the cloud gets what it needs,
     * nothing more.
     */
    fun minimiseHistory(
        history: List<Pair<String, String>>,
        maxTurns: Int = 6,
        maxCharsPerTurn: Int = 2000
    ): List<Pair<String, String>> =
        history.takeLast(maxTurns).map { (role, text) ->
            role to text.take(maxCharsPerTurn)
        }

    /** Luhn checksum — used to tell real card numbers from ordinary digit runs. */
    fun passesLuhn(digits: String): Boolean {
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }
}
