package com.musa.ai

import com.musa.ai.cloud.OpenAiCompatibleCloudClient
import com.musa.ai.connectors.ModelTools
import com.musa.ai.connectors.WebConnectors
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Model-driven tool calling (2026-12-25): the cloud model decides
 * when to use get_weather / search_wikipedia in any phrasing.
 * Pure JVM: request construction + response parsing + round-trip
 * message construction. Live execution is WebConnectors.answer,
 * already proven on Mahmoud's phone.
 */
class ModelToolCallingTest {

    private val both = setOf("get_weather", "search_wikipedia")

    // ------------------------------------------------------------ Gemini

    @Test
    fun geminiRequestContainsFunctionDeclarations() {
        val body = JSONObject(
            GeminiCloudClient.buildRequestJson("الجو عامل إيه في قوص؟", emptyList(), webTools = both)
        )
        val declarations = body.getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations")
        assertEquals(2, declarations.length())
        val names = (0 until declarations.length())
            .map { declarations.getJSONObject(it).getString("name") }
        assertEquals(listOf("get_weather", "search_wikipedia"), names)
        val weatherParams = declarations.getJSONObject(0)
            .getJSONObject("parameters").getJSONObject("properties")
        assertTrue(weatherParams.has("city"))
    }

    @Test
    fun geminiRequestWithoutToolsHasNoDeclarations() {
        val body = JSONObject(
            GeminiCloudClient.buildRequestJson("اهلا", emptyList())
        )
        assertFalse(body.has("tools"))
    }

    @Test
    fun geminiFunctionCallResponseParses() {
        val reply = """
            {"candidates":[{"content":{"role":"model","parts":[
              {"functionCall":{"name":"get_weather","args":{"city":"قوص"}}}
            ]}}]}
        """.trimIndent()
        val calls = GeminiCloudClient.parseFunctionCalls(reply)
        assertEquals(1, calls.size)
        assertEquals("get_weather", calls[0].name)
        assertEquals("قوص", calls[0].argument)
        // Plain text reply = no calls, model answered itself.
        val text = """{"candidates":[{"content":{"parts":[{"text":"اهلا"}]}}]}"""
        assertTrue(GeminiCloudClient.parseFunctionCalls(text).isEmpty())
        assertEquals("اهلا", GeminiCloudClient.parseReply(text))
    }

    @Test
    fun geminiRoundTripConstruction() {
        val reply = """
            {"candidates":[{"content":{"role":"model","parts":[
              {"functionCall":{"name":"search_wikipedia","args":{"topic":"الأهرامات"}}}
            ]}}]}
        """.trimIndent()
        // Model content echoed verbatim, then functionResponse part.
        val echoed = GeminiCloudClient.modelContentOf(reply)
        assertEquals("model", echoed!!.getString("role"))
        val part = GeminiCloudClient.functionResponsePart(
            "search_wikipedia", "الأهرامات: ملخص حقيقي"
        ).getJSONObject("functionResponse")
        assertEquals("search_wikipedia", part.getString("name"))
        assertEquals(
            "الأهرامات: ملخص حقيقي",
            part.getJSONObject("response").getString("result")
        )
    }

    // ------------------------------------------------- OpenAI-compatible

    @Test
    fun openAiRequestContainsTools() {
        val body = JSONObject(
            OpenAiCompatibleCloudClient.buildRequestJson(
                "some-model", "هات معلومة عن الأهرامات", emptyList(), webTools = both
            )
        )
        val tools = body.getJSONArray("tools")
        assertEquals(2, tools.length())
        assertEquals("auto", body.getString("tool_choice"))
        val fn = tools.getJSONObject(1).getJSONObject("function")
        assertEquals("search_wikipedia", fn.getString("name"))
        assertTrue(
            fn.getJSONObject("parameters").getJSONObject("properties").has("topic")
        )
        val plain = JSONObject(
            OpenAiCompatibleCloudClient.buildRequestJson("m", "اهلا", emptyList())
        )
        assertFalse(plain.has("tools"))
    }

    @Test
    fun openAiToolCallsParseAndRoundTrip() {
        val reply = """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"call_1","type":"function","function":{
                "name":"get_weather","arguments":"{\"city\":\"أسوان\"}"}}]}}]}
        """.trimIndent()
        val calls = OpenAiCompatibleCloudClient.parseToolCalls(reply)
        assertEquals(1, calls.size)
        assertEquals("call_1", calls[0].id)
        assertEquals("get_weather", calls[0].name)
        assertEquals("أسوان", calls[0].argument)
        val echoed = OpenAiCompatibleCloudClient.assistantMessageOf(reply)
        assertTrue(echoed!!.has("tool_calls"))
        val result = OpenAiCompatibleCloudClient.toolResultMessage("call_1", "13°")
        assertEquals("tool", result.getString("role"))
        assertEquals("call_1", result.getString("tool_call_id"))
        assertEquals("13°", result.getString("content"))
        // Plain reply parses as text, no calls.
        val text = """{"choices":[{"message":{"content":"اهلا"}}]}"""
        assertTrue(OpenAiCompatibleCloudClient.parseToolCalls(text).isEmpty())
        assertEquals("اهلا", OpenAiCompatibleCloudClient.parseReply(text))
    }

    // ------------------------------------------------------------ registry

    @Test
    fun toolRegistryMapsToLiveConnectors() {
        val weather = ModelTools.queryFor("get_weather", "قوص قنا")
        assertTrue(weather is WebConnectors.Query.Weather)
        assertEquals("قوص قنا", (weather as WebConnectors.Query.Weather).city)
        val wiki = ModelTools.queryFor("search_wikipedia", "الأهرامات")
        assertTrue(wiki is WebConnectors.Query.Wikipedia)
        assertNull(ModelTools.queryFor("delete_everything", "x"))
        assertNull(ModelTools.queryFor("get_weather", "  "))
    }

    @Test
    fun extensionTogglesGateTools() {
        assertEquals(both + ModelTools.RUN_PHONE_TASK, ModelTools.enabled { true })
        assertEquals(
            setOf("get_weather"),
            ModelTools.enabled { it == "ext_weather" }
        )
        assertTrue(ModelTools.enabled { false }.isEmpty())
    }
}
