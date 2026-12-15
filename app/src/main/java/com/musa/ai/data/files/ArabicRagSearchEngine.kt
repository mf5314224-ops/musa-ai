package com.musa.ai.data.files

// Gemini Batch3 block 78, adapted to the real repo (2026-12-15):
// - com.musa.ai.core.util.ArabicTextUtils and com.musa.ai.data.local.*
//   entities (KnowledgeDocEntity / ConversationEntity) do not exist in the
//   real code, so normalisation lives here as [ArabicNormalizer] and the
//   inputs are self-contained [RagDoc] / [RagConversation] values the
//   caller maps from whatever storage it actually has (Room, files, prefs).
// - Scoring keeps Gemini's intent: title weight > body term-frequency
//   (capped), multiplied by query-term coverage; snippet is the best
//   matching line window from the ORIGINAL (unnormalised) text.

/** One searchable local document. [normalizedText] may be precomputed. */
data class RagDoc(
    val id: String,
    val name: String,
    val text: String,
    val normalizedText: String = ""
)

/** One searchable past conversation (title + preview only). */
data class RagConversation(
    val id: String,
    val title: String,
    val preview: String = "",
    val updatedAt: Long = 0L,
    val normalizedTitle: String = ""
)

data class RagSearchHit(
    val docId: String,
    val docName: String,
    val score: Double,
    val matchedTerms: List<String>,
    val snippet: String
)

data class ConversationSearchHit(
    val conversation: RagConversation,
    val score: Double
)

/**
 * تطبيع عربي للمطابقة: إزالة التشكيل والتطويل، توحيد الألفات
 * (أ إ آ ٱ ← ا)، الألف المقصورة (ى ← ي)، التاء المربوطة (ة ← ه)،
 * والهمزات على واو/ياء (ؤ ← و، ئ ← ي)، ثم حروف صغيرة ومسافات موحّدة.
 */
object ArabicNormalizer {

    fun normalizeForMatch(raw: String): String {
        if (raw.isBlank()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                // التشكيل (فتحة/ضمة/كسرة/شدة/سكون/تنوين) + الألف الخنجرية + التطويل
                ch in '\u064B'..'\u0652' || ch == '\u0670' || ch == '\u0640' -> Unit
                ch == 'أ' || ch == 'إ' || ch == 'آ' || ch == 'ٱ' -> sb.append('ا')
                ch == 'ى' || ch == 'ئ' -> sb.append('ي')
                ch == 'ة' -> sb.append('ه')
                ch == 'ؤ' -> sb.append('و')
                ch.isLetterOrDigit() -> sb.append(ch.lowercaseChar())
                else -> sb.append(' ')
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }
}

/**
 * محرك بحث محلي سريع للمستندات والمحادثات (RAG) بالعربية المطبّعة:
 * - يطبّع الهمزات والتاء المربوطة والألف المقصورة والتشكيل والتطويل.
 * - يستبعد كلمات التوقف العربية الشائعة لرفع دقة الترتيب.
 * - يمنح وزنًا أعلى لمطابقة العنوان، ويستخرج أفضل مقتطف نصي حول
 *   الكلمات المطابقة من النص الأصلي.
 */
object ArabicRagSearchEngine {

    // بصيغتها بعد التطبيع (إلى ← الي، على ← علي، أو ← او، أنا ← انا...)
    private val ARABIC_STOP_WORDS = setOf(
        "في", "من", "الي", "علي", "عن", "مع", "هل", "ما", "ماذا", "كيف",
        "او", "ثم", "هذا", "هذه", "التي", "الذي", "كان", "كانت", "انا", "انت", "هو", "هي"
    )

    fun tokenizeNormalizedQuery(rawQuery: String): List<String> {
        val norm = ArabicNormalizer.normalizeForMatch(rawQuery)
        if (norm.isBlank()) return emptyList()
        val allTokens = norm.split(" ")
            .map { it.trim() }
            .filter { it.length >= 2 }
            .distinct()
        val filtered = allTokens.filterNot { ARABIC_STOP_WORDS.contains(it) }
        return if (filtered.isNotEmpty()) filtered else allTokens
    }

    fun searchKnowledgeDocs(
        query: String,
        docs: List<RagDoc>,
        maxResults: Int = 3,
        snippetWindowChars: Int = 260
    ): List<RagSearchHit> {
        val tokens = tokenizeNormalizedQuery(query)
        if (tokens.isEmpty() || docs.isEmpty()) return emptyList()

        return docs.mapNotNull { doc ->
            val normTitle = ArabicNormalizer.normalizeForMatch(doc.name)
            val normBody = doc.normalizedText.ifBlank {
                ArabicNormalizer.normalizeForMatch(doc.text)
            }

            var score = 0.0
            val matched = mutableListOf<String>()
            for (term in tokens) {
                val titleMatch = normTitle.contains(term)
                val bodyFreq = countOccurrences(normBody, term, cap = 8)
                if (titleMatch || bodyFreq > 0) {
                    matched.add(term)
                    if (titleMatch) score += 3.0
                    score += bodyFreq * 1.2 // TF: تكرار المصطلح في الجسم
                }
            }
            if (matched.isEmpty()) return@mapNotNull null

            // مكافأة تغطية كل مصطلحات السؤال
            val coverageRatio = matched.size.toDouble() / tokens.size.toDouble()
            val finalScore = score * (1.0 + coverageRatio)
            val snippet = extractBestSnippet(doc.text, matched, snippetWindowChars)

            RagSearchHit(
                docId = doc.id,
                docName = doc.name,
                score = finalScore,
                matchedTerms = matched,
                snippet = snippet
            )
        }
            .sortedByDescending { it.score }
            .take(maxResults.coerceAtLeast(1))
    }

    /** سياق جاهز للحقن في البرومبت، أو null عند غياب أي نتيجة. */
    fun formatRagContext(hits: List<RagSearchHit>, maxTotalChars: Int = 1_200): String? {
        if (hits.isEmpty()) return null
        val sb = StringBuilder()
        for (hit in hits) {
            if (sb.length >= maxTotalChars) break
            sb.appendLine("[مصدر محلي: ${hit.docName} | تطابق=${hit.matchedTerms.size}]")
            val remaining = (maxTotalChars - sb.length).coerceAtLeast(120)
            sb.appendLine(hit.snippet.take(remaining))
            sb.appendLine()
        }
        return sb.toString().trim().ifBlank { null }
    }

    fun rankConversations(
        query: String,
        conversations: List<RagConversation>
    ): List<ConversationSearchHit> {
        val tokens = tokenizeNormalizedQuery(query)
        if (tokens.isEmpty()) return conversations.map { ConversationSearchHit(it, 1.0) }

        return conversations.mapNotNull { conv ->
            val normTitle = conv.normalizedTitle.ifBlank {
                ArabicNormalizer.normalizeForMatch(conv.title)
            }
            val normPreview = ArabicNormalizer.normalizeForMatch(conv.preview)
            var score = 0.0
            for (t in tokens) {
                if (normTitle.contains(t)) score += 3.5
                if (normPreview.contains(t)) score += 1.5
            }
            if (score > 0.0) ConversationSearchHit(conv, score) else null
        }.sortedWith(
            compareByDescending<ConversationSearchHit> { it.score }
                .thenByDescending { it.conversation.updatedAt }
        )
    }

    private fun countOccurrences(haystack: String, needle: String, cap: Int): Int {
        if (needle.isEmpty() || haystack.isEmpty()) return 0
        var count = 0
        var idx = haystack.indexOf(needle)
        while (idx >= 0 && count < cap) {
            count++
            idx = haystack.indexOf(needle, idx + needle.length)
        }
        return count
    }

    private fun extractBestSnippet(
        rawText: String,
        matchedNormalizedTerms: List<String>,
        maxLen: Int
    ): String {
        if (rawText.length <= maxLen) return rawText.trim()
        val lines = rawText.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return rawText.trim().take(maxLen)
        val bestLineIndex = lines.indices.maxByOrNull { i ->
            val normLine = ArabicNormalizer.normalizeForMatch(lines[i])
            matchedNormalizedTerms.count { normLine.contains(it) }
        } ?: 0

        val startIdx = (bestLineIndex - 1).coerceAtLeast(0)
        val endIdx = (bestLineIndex + 2).coerceAtMost(lines.lastIndex)
        return lines.subList(startIdx, endIdx + 1).joinToString("\n").trim().take(maxLen)
    }
}
