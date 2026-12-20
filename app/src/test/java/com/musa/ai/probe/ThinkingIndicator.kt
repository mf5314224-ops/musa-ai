package com.musa.ai.probe

/**
 * C-045 — the thinking-indicator rule as a pure function
 * (unit-testable on the JVM, no Android, no Compose).
 *
 * The rule mirrors the production UI exactly:
 * - `AssistantMessage.kt` — `LoadingIndicator(text = if
 *   (message.isThinking) "بيفكّر…" else "موسى بيكتب…")`, shown
 *   only while `message.isStreaming`.
 * - `TaskProgressCard.kt` — `"بيفكّر…"` when the last message is
 *   streaming AND `isThinking`, `"موسى بيكتب…"` when streaming
 *   without thinking.
 * - `ChatViewModel.kt` — `isThinking` is driven ONLY by
 *   `GenerationUpdate.ThinkingActive`, which `LlmEngine.kt`
 *   fires only when `thinkingOn` (`thinkingEnabled &&
 *   model.thinkingCapable`, the C-043 guard) is true.
 *
 * The [thinkingOn] parameter is the OFF-case guard made explicit:
 * when Thinking is OFF, the indicator must NEVER say "بيفكّر…",
 * even if a stale `isThinking = true` ever arrived — the OFF case
 * is a test input here, not an assumption about the engine. A
 * null return means "no indicator at all" (not streaming).
 */
const val THINKING_INDICATOR_TEXT: String = "بيفكّر…"

/** The writing indicator text, shown while streaming without thinking. */
const val WRITING_INDICATOR_TEXT: String = "موسى بيكتب…"

/**
 * The indicator text for one observed UI state, or null when no
 * indicator shows. [isStreaming] is the message's streaming flag,
 * [isThinking] the message's thinking flag, [thinkingOn] the
 * generation's real thinking flag (toggle ON and a
 * thinking-capable model). The OFF case ([thinkingOn] == false)
 * can never yield [THINKING_INDICATOR_TEXT].
 */
fun thinkingIndicatorText(
    isStreaming: Boolean,
    isThinking: Boolean,
    thinkingOn: Boolean
): String? = when {
    !isStreaming -> null
    thinkingOn && isThinking -> THINKING_INDICATOR_TEXT
    else -> WRITING_INDICATOR_TEXT
}
