package com.musa.ai.memory

import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * Phase 2.1 — pure text / vector helpers for the three-tier memory.
 *
 * Everything in this file is pure Kotlin with no Android dependency, so
 * it is unit-testable on the JVM.
 *
 * Arabic handling: alef forms (أ إ آ ٱ) collapse to ا, ة to ه, ى/ئ to ي,
 * ؤ to و, and diacritics/tatweel are stripped, so "أحمد" and "احمد"
 * match each other and a tip triggered by one spelling fires for the other.
 */

/** Dimension of the hashed bag-of-words vectors (Tier 3). */
const val VECTOR_DIM = 128

private val ARABIC_STOPWORDS = setOf(
    "في", "من", "الى", "علي", "ان", "ما", "لا", "هل", "هو", "هي",
    "كان", "يكون", "مع", "بعد", "قبل", "عند", "هذا", "هذه", "ذلك",
    "لكن", "او", "ثم", "كما", "قد", "لم", "لن", "اذا", "كل", "اي",
    "ان", "انا", "نحن", "انت", "انتم", "هم", "هن", "ايضا", "غير",
    "بين", "حتي", "علي", "عن", "الي", "اذا"
)

/**
 * Normalize Arabic (and Latin) text for matching: unify alef forms,
 * ة→ه, ى/ئ→ي, ؤ→و, strip diacritics and tatweel, lowercase, and
 * collapse whitespace.
 */
fun normalizeArabic(text: String): String {
    val sb = StringBuilder()
    for (ch in text) {
        val mapped = when (ch) {
            'أ', 'إ', 'آ', 'ٱ' -> 'ا'
            'ة' -> 'ه'
            'ى', 'ئ' -> 'ي'
            'ؤ' -> 'و'
            else -> ch
        }
        // Arabic diacritics (064B–0652), tatweel (0640), superscript alef (0670).
        if (mapped in '\u064B'..'\u0652' || mapped == '\u0640' || mapped == '\u0670') continue
        sb.append(mapped)
    }
    return sb.toString().lowercase().split(Regex("\\s+")).joinToString(" ").trim()
}

/** Split normalized text into tokens, dropping stopwords and 1-letter tokens. */
fun tokenize(text: String): List<String> {
    val normalized = normalizeArabic(text)
    if (normalized.isBlank()) return emptyList()
    return normalized.split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= 2 && it !in ARABIC_STOPWORDS }
}

/** Distinctive keywords of a text (for tip triggers): first tokens, in order. */
fun extractKeywords(text: String, maxKeywords: Int = 5): List<String> =
    tokenize(text).distinct().take(maxKeywords)

/**
 * Does a tip with space-separated [triggerKeywords] match [prompt]?
 * True when any normalized keyword appears as a substring of the
 * normalized prompt.
 */
fun tipMatches(triggerKeywords: String, prompt: String): Boolean {
    val normalizedPrompt = normalizeArabic(prompt)
    if (normalizedPrompt.isBlank()) return false
    val keywords = normalizeArabic(triggerKeywords)
        .split(Regex("\\s+"))
        .filter { it.length >= 2 }
    if (keywords.isEmpty()) return false
    return keywords.any { keyword -> keyword in normalizedPrompt }
}

/**
 * Heuristic: does the user message correct the previous model reply?
 * Egyptian Arabic correction markers: "لا " at the start, or "غلط" /
 * "الصح" / "المفروض" anywhere.
 */
fun isCorrectionMessage(text: String): Boolean {
    val normalized = normalizeArabic(text)
    return normalized.startsWith("لا ") ||
        "غلط" in normalized ||
        "الصح" in normalized ||
        "المفروض" in normalized
}

/**
 * Tier 3 vector: a 128-dim hashed bag-of-words vector. Each normalized
 * token is hashed with SHA-256, the bucket is (first 4 hash bytes as an
 * int) mod 128, the bucket count is incremented, and the vector is
 * L2-normalized. This is an honest lightweight vector store: no model,
 * no network, no embedding download — just a hash trick that makes
 * "same words" score near 1.0 and unrelated texts score near 0.
 */
fun hashedVector(text: String, dim: Int = VECTOR_DIM): FloatArray {
    val vector = FloatArray(dim)
    for (token in tokenize(text)) {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.UTF_8))
        var hash = 0
        for (i in 0..3) hash = (hash shl 8) or (digest[i].toInt() and 0xFF)
        val index = (hash and Int.MAX_VALUE) % dim
        vector[index] += 1.0f
    }
    var normSq = 0.0
    for (value in vector) normSq += (value * value).toDouble()
    val norm = sqrt(normSq)
    if (norm > 0.0) {
        for (i in vector.indices) vector[i] = (vector[i] / norm).toFloat()
    }
    return vector
}

/** Cosine similarity in [0, 1] for non-negative vectors; 0 when either is zero. */
fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    val size = minOf(a.size, b.size)
    for (i in 0 until size) {
        dot += a[i].toDouble() * b[i].toDouble()
        normA += a[i].toDouble() * a[i].toDouble()
        normB += b[i].toDouble() * b[i].toDouble()
    }
    if (normA == 0.0 || normB == 0.0) return 0.0
    return dot / (sqrt(normA) * sqrt(normB))
}

/** Store a vector as comma-separated floats in Room. */
fun vectorToJson(vector: FloatArray): String =
    vector.joinToString(",") { it.toString() }

/** Parse a stored vector; malformed parts become 0. */
fun vectorFromJson(json: String, dim: Int = VECTOR_DIM): FloatArray {
    val out = FloatArray(dim)
    if (json.isBlank()) return out
    val parts = json.split(",")
    for (i in parts.indices) {
        if (i >= dim) break
        out[i] = parts[i].toFloatOrNull() ?: 0f
    }
    return out
}
