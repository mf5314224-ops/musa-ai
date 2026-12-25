package com.musa.ai.connectors

/**
 * Model-driven tool calling (2026-12-25, Mahmoud's verdict): the
 * selected CLOUD model decides itself when to use a live connector,
 * in any phrasing — «الجو عامل إيه عندنا في قوص؟», «هاتلي معلومة
 * عن الأهرامات» — instead of regex routing that only matches the
 * sentence shapes we happened to program. Regex ([WebConnectors
 * .parseQuery]) remains ONLY as the local-model fallback, because
 * small on-device models cannot tool-call reliably.
 *
 * This object is the single registry both cloud clients read:
 * Gemini turns it into functionDeclarations, the OpenAI-compatible
 * client into tools/tool_calls. Execution always goes through the
 * same live [WebConnectors.answer] — no fake data, no new service.
 */
object ModelTools {

    data class ToolDef(
        val name: String,
        val description: String,
        val paramName: String,
        val paramDescription: String,
        /** Extension toggle id in Settings that enables this tool. */
        val extensionId: String
    )

    val ALL: List<ToolDef> = listOf(
        ToolDef(
            name = "get_weather",
            description = "Get the current real weather for a city (live data). " +
                "Use whenever the user asks about weather, temperature, rain, " +
                "heat or cold in a place, in any wording or dialect. " +
                "Never guess weather from memory.",
            paramName = "city",
            paramDescription = "City name, e.g. قوص or القاهرة. City only, " +
                "without the governorate/country if possible.",
            extensionId = "ext_weather"
        ),
        ToolDef(
            name = "search_wikipedia",
            description = "Look up a topic in Arabic Wikipedia and return a " +
                "real summary. Use when the user asks for information about " +
                "a person, place, event or thing and a factual encyclopedia " +
                "summary would help, in any wording.",
            paramName = "topic",
            paramDescription = "Topic to look up, e.g. الأهرامات.",
            extensionId = "ext_wikipedia"
        )
    )

    /** Tools whose Settings extension toggle is on. */
    fun enabled(extensionEnabled: (String) -> Boolean): Set<String> =
        ALL.filter { extensionEnabled(it.extensionId) }.map { it.name }.toSet()

    fun defs(names: Set<String>): List<ToolDef> = ALL.filter { it.name in names }

    /** Map a model tool call to the live connector query, or null. */
    fun queryFor(name: String, argument: String): WebConnectors.Query? {
        val arg = argument.trim()
        if (arg.isEmpty()) return null
        return when (name) {
            "get_weather" -> WebConnectors.Query.Weather(arg)
            "search_wikipedia" -> WebConnectors.Query.Wikipedia(arg)
            else -> null
        }
    }

    /**
     * Execute one model tool call against the live connector.
     * Returns the result text the model will phrase its answer from;
     * failures come back as honest text, never silence.
     */
    suspend fun execute(name: String, argument: String): String {
        val query = queryFor(name, argument)
            ?: return "الأداة «$name» مش متاحة."
        return WebConnectors.answer(query).getOrElse {
            "معرفتش أجيب المعلومة دلوقتي: ${it.message ?: "خطأ في الاتصال"}."
        }
    }

    /** Max tool rounds per turn, both cloud paths. */
    const val MAX_TOOL_ROUNDS = 2
}
