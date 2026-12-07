package com.musa.ai

/**
 * Thinking Output Parser — Patch 1 (2026-12-06).
 *
 * Root cause (Local Inference Audit, build 44, 10 on-device tests):
 * with Thinking ON, LiteRT-LM emits the model's thinking draft as PLAIN
 * TEXT terminated by a literal `</think>` with NO opening `<think>` tag.
 * The old `stripThinkBlocks` only removed `<think>...</think>` pairs, so
 * it stripped nothing and the whole thinking draft leaked into the UI
 * (the garbled physics reply was the draft, not the answer).
 *
 * Two entry points:
 *  - [stripThinkBlocks]: pure function for a COMPLETE text. Removes every
 *    thinking block, including an orphan `</think>` (everything before it
 *    is a leaked draft) and an unclosed `<think>` (everything after it).
 *  - [ThinkStreamParser]: stateful streaming parser. It NEVER shows
 *    thinking to the user, not even for one frame: while the head of the
 *    stream is unclassified it buffers everything, and it holds back a
 *    trailing partial tag so a tag split across two chunks is never shown.
 *
 * The raw model output is kept available on [ThinkStreamParser.rawText]
 * for debugging/logging, but it is never displayed.
 *
 * Known limitation (documented, not hidden): after the first think block
 * has closed and answer text has already been displayed, a SECOND orphan
 * `</think>` cannot retroactively hide that text — the UI shows the final
 * corrected text at stream end ([ThinkStreamParser.finish] returns it),
 * but the earlier text was visible in the meantime. This needs a second
 * orphan close after visible answer text, which the audit never observed.
 */
private const val OPEN_TAG = "<think>"
private const val CLOSE_TAG = "</think>"

/**
 * Approximate char budget for the thinking draft (~512 tokens at ~4
 * chars/token for Arabic/English mix). When the stream stays inside
 * unclassified thinking past this budget without closing the tag, the
 * thinking loop is stuck (the 504.8 s physics case: the whole output
 * budget was consumed inside <think>). The caller aborts and retries
 * once with Thinking OFF instead of waiting it out.
 */
private const val THINKING_CHAR_CAP = 2048

/** Thrown when the thinking draft exceeds its budget without closing — retry with Thinking OFF. */
class ThinkingOverflowException :
    Exception("Thinking exceeded its token budget without producing visible output.")

/**
 * C-038 — the generation ran longer than
 * [com.musa.ai.debate.ThinkingChannelBudget.TOTAL_GENERATION_CAP_MS]
 * (10 minutes, conservative and unmeasured). A HARD failure, never
 * a Thinking-OFF retry: re-running a generation that already burned
 * 10 minutes would only burn the same time again. Callers that
 * catch Throwable (ChatViewModel.streamOnDeviceOnce,
 * generateFullText) surface it as a Failed generation; it is never
 * converted to StreamOutcome.Empty, so no silent retry follows.
 */
class GenerationTotalTimeoutException :
    Exception("Generation exceeded the 10-minute total cap.")

/**
 * Removes every thinking block from a complete [text]:
 *  - `<think>...</think>` pairs are removed; text before/after is kept.
 *  - An orphan `</think>` (no opening tag before it) removes everything
 *    up to and including it — that head is a leaked thinking draft.
 *  - An unclosed `<think>` removes everything from it onward.
 *  - No tags at all: [text] is returned unchanged (trimmed).
 * Multiple thinking blocks are all removed.
 */
fun stripThinkBlocks(text: String): String =
    extractVisible(text, expectThinking = false).trim()

/**
 * Returns the user-visible part of [text], which may be a partial stream.
 *
 * When [expectThinking] is true and no complete tag has been seen yet,
 * the head is unclassified: it may be a thinking draft (the audit-observed
 * leak carries no opening tag), so "" is returned and the caller must
 * buffer. Once the first complete tag arrives the head is classified and
 * the rest streams normally. At stream end the caller must call
 * [ThinkStreamParser.finish], which re-runs this with [expectThinking]
 * false so a tag-free head is flushed as the answer.
 */
private fun extractVisible(text: String, expectThinking: Boolean): String {
    var remaining = text
    val visible = StringBuilder()
    var firstTag = true
    while (true) {
        val openIdx = remaining.indexOf(OPEN_TAG)
        val closeIdx = remaining.indexOf(CLOSE_TAG)
        if (openIdx < 0 && closeIdx < 0) {
            // No complete tag left in the remainder.
            if (firstTag && expectThinking) {
                // Head not classified yet: it may be a thinking draft that
                // will end in </think>. Buffer it — do not show it.
                return ""
            }
            visible.append(remaining)
            return visible.toString()
        }
        if (closeIdx >= 0 && (openIdx < 0 || closeIdx < openIdx)) {
            // Orphan close first: everything before it is thinking.
            remaining = remaining.substring(closeIdx + CLOSE_TAG.length)
            firstTag = false
        } else {
            // Opening tag first: text before it is answer preamble, keep it.
            visible.append(remaining.substring(0, openIdx))
            if (closeIdx < 0) {
                // Unclosed <think>: everything from it on is thinking.
                return visible.toString()
            }
            remaining = remaining.substring(closeIdx + CLOSE_TAG.length)
            firstTag = false
        }
    }
}

/**
 * Length of the longest trailing suffix of [text] that is a proper prefix
 * of a think tag (e.g. "<", "</th", "<think"). Such a suffix may complete
 * into a real tag on the next chunk, so the streamer holds it back.
 */
private fun trailingPartialTagLength(text: String): Int {
    val maxLen = minOf(text.length, CLOSE_TAG.length - 1)
    for (len in maxLen downTo 1) {
        val suffix = text.takeLast(len)
        if ((OPEN_TAG.startsWith(suffix) && suffix.length < OPEN_TAG.length) ||
            (CLOSE_TAG.startsWith(suffix) && suffix.length < CLOSE_TAG.length)
        ) {
            return len
        }
    }
    return 0
}

/**
 * Streaming thinking-output parser. One instance per generation.
 *
 * [feed] returns the FULL user-visible text that is safe to display right
 * now — callers REPLACE the displayed text with it, they do not append.
 * It returns "" while the head is still unclassified (thinking draft
 * buffered) or while only thinking has arrived so far.
 *
 * [finish] must be called at stream end; it flushes a tag-free buffered
 * head as the answer (a model that answers directly with thinking enabled
 * emits no think block, and its answer must never be hidden).
 *
 * @param expectThinking true when this generation asked for thinking on a
 * thinking-capable model. When false, the parser behaves exactly like the
 * old [stripThinkBlocks] safety net (pairs + orphan close + unclosed open).
 */
class ThinkStreamParser(private val expectThinking: Boolean) {

    private val raw = StringBuilder()
    private var finished = false

    /** Raw model output, for debugging/logging only. NEVER display this. */
    val rawText: String
        get() = raw.toString()

    /**
     * The thinking draft only (text before the first `</think>`), or the
     * whole buffered head while thinking is still open, or "" when this
     * generation never asked for thinking. Stored (truncated) in the
     * chat_messages row so a thinking-leak can be diagnosed from the DB.
     * NEVER display this.
     */
    val thinkingText: String
        get() {
            val text = raw.toString()
            val closeIdx = text.indexOf(CLOSE_TAG)
            return when {
                closeIdx >= 0 -> text.substring(0, closeIdx)
                expectThinking -> text
                else -> ""
            }
        }

    /**
     * True when the stream has stayed inside unclassified thinking past
     * the char budget without producing any visible content: the thinking
     * loop is stuck and the caller should abort + retry with Thinking OFF
     * (Refinement C). Once the think tag closes, the answer streams
     * normally and the cap no longer applies.
     */
    val thinkingOverflow: Boolean
        get() = expectThinking && !finished && raw.length > THINKING_CHAR_CAP &&
            !raw.contains(CLOSE_TAG) && visibleText().isEmpty()

    /** Feed one streamed chunk; returns the full safe visible text. */
    fun feed(chunk: String): String {
        if (finished) return visibleText()
        raw.append(chunk)
        return visibleText()
    }

    /** Call at stream end; returns the final user-visible text. */
    fun finish(): String {
        finished = true
        return visibleText()
    }

    /**
     * Current safe visible text. While streaming, a trailing partial tag
     * is held back (it may complete into a real tag on the next chunk);
     * at finish, a partial tag is just literal text.
     */
    fun visibleText(): String {
        val visible = extractVisible(raw.toString(), expectThinking && !finished)
        if (finished) return visible.trim()
        val hold = trailingPartialTagLength(visible)
        return if (hold > 0) visible.dropLast(hold) else visible
    }
}
