package com.musa.ai.data.files

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Gemini Batch3 block 79, adapted to the real repo (2026-12-15):
// no AttachmentAndExportManager / knowledgeDao / KnowledgeDocEntity
// exists, so this is a small honest wrapper: the caller supplies the
// documents it actually has (mapped to RagDoc) and gets back a
// prompt-ready, length-capped Arabic RAG context — or null when
// nothing matches. No DAO is invented here.

/**
 * Search [docs] for [query] with Arabic normalisation (hamza / ة / ى /
 * diacritics) and return the formatted context for prompt injection,
 * capped at [maxChars], or null when there is no hit.
 */
suspend fun searchKnowledgeBase(
    query: String,
    docs: List<RagDoc>,
    maxChars: Int = 1200,
    maxResults: Int = 3
): String? = withContext(Dispatchers.IO) {
    if (query.isBlank() || docs.isEmpty()) {
        null
    } else {
        val hits = ArabicRagSearchEngine.searchKnowledgeDocs(
            query = query,
            docs = docs,
            maxResults = maxResults
        )
        ArabicRagSearchEngine.formatRagContext(hits = hits, maxTotalChars = maxChars)
    }
}
