package com.musa.ai

import com.musa.ai.agent.HybridRouter
import com.musa.ai.cloud.OpenAiCompatibleCloudClient
import com.musa.ai.connectors.ModelTools
import com.musa.ai.connectors.PhoneTaskGuard
import com.musa.ai.connectors.PhoneTaskHandler
import com.musa.ai.connectors.PhoneTaskOutcome
import com.musa.ai.connectors.PhoneTaskRequest
import com.musa.ai.privacy.PiiRedactor
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * run_phone_task + local guard + hybrid routing + secret redaction
 * + compressed local prompts (Gemini's conditional approval,
 * 2026-12-25). Pure JVM: declarations, guard decisions, routing
 * logic, redaction, prompt shape. Live execution stays the
 * existing plan/approval/verify flow on Mahmoud's phone.
 */
class PhoneTaskToolTest {

    private val allTools = setOf(
        "get_weather", "search_wikipedia", ModelTools.RUN_PHONE_TASK
    )

    private fun request(
        goal: String,
        hint: String = "",
        category: String = "other",
        params: String = ""
    ) = PhoneTaskRequest(goal, hint, category, params)

    // ------------------------------------------------------ declaration

    @Test
    fun geminiDeclarationHasStructuredParamsAndNegativeRule() {
        val body = JSONObject(
            GeminiCloudClient.buildRequestJson(
                "افتح واتساب", emptyList(), webTools = allTools
            )
        )
        val declarations = body.getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations")
        assertEquals(3, declarations.length())
        val phone = declarations.getJSONObject(2)
        assertEquals("run_phone_task", phone.getString("name"))
        val description = phone.getString("description")
        // Negative rule: explanation questions / quoted text never execute.
        assertTrue(description.contains("NEVER call this for an informational"))
        assertTrue(description.contains("quoted"))
        val params = phone.getJSONObject("parameters")
        val properties = params.getJSONObject("properties")
        for (name in listOf("goal", "target_app_hint", "action_category", "params")) {
            assertTrue("missing param $name", properties.has(name))
        }
        val required = params.getJSONArray("required")
        assertEquals(1, required.length())
        assertEquals("goal", required.getString(0))
        val categories = properties.getJSONObject("action_category")
            .getJSONArray("enum")
        val categoryNames = (0 until categories.length())
            .map { categories.getString(it) }
        assertTrue("send_message" in categoryNames)
        assertTrue("delete" in categoryNames)
        assertTrue("pay" in categoryNames)
    }

    @Test
    fun openAiDeclarationHasStructuredParams() {
        val body = JSONObject(
            OpenAiCompatibleCloudClient.buildRequestJson(
                "some-model", "افتح واتساب", emptyList(), webTools = allTools
            )
        )
        val tools = body.getJSONArray("tools")
        assertEquals(3, tools.length())
        val fn = tools.getJSONObject(2).getJSONObject("function")
        assertEquals("run_phone_task", fn.getString("name"))
        val properties = fn.getJSONObject("parameters")
            .getJSONObject("properties")
        assertTrue(properties.has("goal"))
        assertTrue(properties.has("target_app_hint"))
        assertTrue(properties.has("action_category"))
        assertTrue(properties.has("params"))
    }

    @Test
    fun structuredArgsParseFromBothClients() {
        val geminiReply = """
            {"candidates":[{"content":{"role":"model","parts":[
              {"functionCall":{"name":"run_phone_task","args":{
                "goal":"افتح واتساب وابعت لأحمد إني جاي",
                "target_app_hint":"واتساب",
                "action_category":"send_message",
                "params":"المستلم: أحمد"}}}]
            }}]}
        """.trimIndent()
        val geminiCalls = GeminiCloudClient.parseFunctionCalls(geminiReply)
        assertEquals(1, geminiCalls.size)
        assertEquals("واتساب", geminiCalls[0].args["target_app_hint"])
        assertEquals("send_message", geminiCalls[0].args["action_category"])
        val parsed = PhoneTaskRequest.fromArgs(geminiCalls[0].args)
        assertEquals("افتح واتساب وابعت لأحمد إني جاي", parsed!!.goal)

        val openAiReply = """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"call_9","type":"function","function":{
                "name":"run_phone_task",
                "arguments":"{\"goal\":\"احذف الصورة\",\"action_category\":\"delete\"}"}}]}}]}
        """.trimIndent()
        val openAiCalls = OpenAiCompatibleCloudClient.parseToolCalls(openAiReply)
        assertEquals(1, openAiCalls.size)
        assertEquals("احذف الصورة", openAiCalls[0].args["goal"])
        assertEquals("delete", openAiCalls[0].args["action_category"])
        // Empty goal = no request, never a guessed task.
        assertEquals(null, PhoneTaskRequest.fromArgs(mapOf("goal" to "  ")))
    }

    // ------------------------------------------------------------ guard

    @Test
    fun onePhoneTaskPerMessageCap() = runBlocking {
        var runs = 0
        val handler = PhoneTaskHandler { _, _ ->
            runs++
            PhoneTaskOutcome.Completed("تم")
        }
        val guard = PhoneTaskGuard()
        val args = mapOf("goal" to "افتح الكاميرا")
        val first = ModelTools.execute(
            ModelTools.RUN_PHONE_TASK, args, guard, handler
        )
        assertFalse(first.endLoop)
        val second = ModelTools.execute(
            ModelTools.RUN_PHONE_TASK, args, guard, handler
        )
        assertTrue(second.endLoop)
        assertTrue(second.resultText.contains("ALREADY_RAN_ONCE"))
        assertTrue(second.resultText.contains("do_not_retry"))
        assertEquals(1, runs)
    }

    @Test
    fun denialEndsLoopDecisively() = runBlocking {
        val guard = PhoneTaskGuard()
        val outcome = ModelTools.execute(
            ModelTools.RUN_PHONE_TASK,
            mapOf("goal" to "ابعت رسالة واتساب"),
            guard,
            PhoneTaskHandler { _, _ -> PhoneTaskOutcome.DeniedByUser }
        )
        assertTrue(outcome.endLoop)
        assertTrue(outcome.resultText.contains("DENIED_BY_USER"))
        assertTrue(outcome.resultText.contains("do_not_retry"))
        assertEquals("تمام، لغيت الخطوة ومتنفذتش.", outcome.userText)
    }

    @Test
    fun awaitingApprovalEndsLoop() = runBlocking {
        val guard = PhoneTaskGuard()
        val outcome = ModelTools.execute(
            ModelTools.RUN_PHONE_TASK,
            mapOf("goal" to "احذف كل الصور"),
            guard,
            PhoneTaskHandler { _, _ ->
                PhoneTaskOutcome.AwaitingApproval("الخطوة الجاية محتاجة موافقتك. أكمل؟")
            }
        )
        assertTrue(outcome.endLoop)
        assertTrue(outcome.resultText.contains("AWAITING_USER_APPROVAL"))
        assertTrue(outcome.resultText.contains("do_not_retry"))
    }

    @Test
    fun localRiskOverridesModelSafeClaim() {
        // Model claims open_app + "safe"; local rules say HIGH.
        assertEquals(
            PhoneTaskGuard.Risk.HIGH,
            PhoneTaskGuard.classifyRisk(
                request(
                    goal = "افتح واتساب وابعت لأحمد إني جاي",
                    hint = "واتساب", category = "open_app", params = "safe"
                )
            )
        )
        assertEquals(
            PhoneTaskGuard.Risk.HIGH,
            PhoneTaskGuard.classifyRisk(
                request("امسح المحادثة", category = "other", params = "safe")
            )
        )
        assertEquals(
            PhoneTaskGuard.Risk.HIGH,
            PhoneTaskGuard.classifyRisk(
                request("ادفع الفاتورة", category = "other")
            )
        )
        assertEquals(
            PhoneTaskGuard.Risk.HIGH,
            PhoneTaskGuard.classifyRisk(
                request("غيّر إعدادات الأمان والبصمة", category = "settings")
            )
        )
        assertEquals(
            PhoneTaskGuard.Risk.HIGH,
            PhoneTaskGuard.classifyRisk(
                request("اعمل الحاجة", category = "delete")
            )
        )
        assertEquals(
            PhoneTaskGuard.Risk.NORMAL,
            PhoneTaskGuard.classifyRisk(
                request("افتح الكاميرا", hint = "الكاميرا", category = "open_app")
            )
        )
    }

    @Test
    fun secretRequestBlockedLocallyAndHandlerNotRun() = runBlocking {
        var runs = 0
        val outcome = ModelTools.execute(
            ModelTools.RUN_PHONE_TASK,
            mapOf("goal" to "اكتب كلمة المرور في التطبيق"),
            PhoneTaskGuard(),
            PhoneTaskHandler { _, _ ->
                runs++
                PhoneTaskOutcome.Completed("تم")
            }
        )
        assertTrue(outcome.endLoop)
        assertTrue(outcome.resultText.contains("BLOCKED"))
        assertEquals(0, runs)
    }

    @Test
    fun noHandlerMeansBlockedNotExecuted() = runBlocking {
        val outcome = ModelTools.execute(
            ModelTools.RUN_PHONE_TASK,
            mapOf("goal" to "افتح الكاميرا"),
            PhoneTaskGuard(),
            null
        )
        assertTrue(outcome.endLoop)
        assertTrue(outcome.resultText.contains("BLOCKED"))
    }

    // ----------------------------------------------------- hybrid routing

    @Test
    fun hybridRoutingDecision() {
        assertEquals(
            HybridRouter.Mode.FUNCTION_CALLING,
            HybridRouter.decide(cloudEnabled = true, hasProviderKey = true, online = true)
        )
        // Local model selected.
        assertEquals(
            HybridRouter.Mode.KEYWORD_FALLBACK,
            HybridRouter.decide(cloudEnabled = false, hasProviderKey = true, online = true)
        )
        // Cloud chosen but no key: never silently substitute.
        assertEquals(
            HybridRouter.Mode.KEYWORD_FALLBACK,
            HybridRouter.decide(cloudEnabled = true, hasProviderKey = false, online = true)
        )
        // Offline.
        assertEquals(
            HybridRouter.Mode.KEYWORD_FALLBACK,
            HybridRouter.decide(cloudEnabled = true, hasProviderKey = true, online = false)
        )
    }

    @Test
    fun fallbackAfterCloudFailureOnlyForPhoneTasks() {
        assertTrue(
            HybridRouter.shouldFallbackAfterCloudFailure(
                rateLimitedOrOffline = true,
                looksLikePhoneTask = true,
                phoneControlEnabled = true
            )
        )
        // Plain question hitting 429: honest error, no substitution.
        assertFalse(
            HybridRouter.shouldFallbackAfterCloudFailure(
                rateLimitedOrOffline = true,
                looksLikePhoneTask = false,
                phoneControlEnabled = true
            )
        )
        assertFalse(
            HybridRouter.shouldFallbackAfterCloudFailure(
                rateLimitedOrOffline = false,
                looksLikePhoneTask = true,
                phoneControlEnabled = true
            )
        )
        assertFalse(
            HybridRouter.shouldFallbackAfterCloudFailure(
                rateLimitedOrOffline = true,
                looksLikePhoneTask = true,
                phoneControlEnabled = false
            )
        )
    }

    // --------------------------------------------------- secret redaction

    @Test
    fun otpCodesRedactedBeforeCloud() {
        val redactor = PiiRedactor()
        val after = redactor.redact("رمز التحقق بتاعي 482913 متبعتوش لحد")
        assertFalse(after.text.contains("482913"))
        assertTrue(after.text.contains("OTP_001"))
        assertTrue(after.blockedSecrets.contains("OTP"))
        // Secret value is not stored anywhere, not even the mapping.
        assertFalse(after.mapping.values.any { it.contains("482913") })

        val before = PiiRedactor().redact("الكود ١٢٣٤٥٦ ده رمز التحقق")
        assertFalse(before.text.contains("١٢٣٤٥٦"))
        assertTrue(before.text.contains("OTP_"))

        val english = PiiRedactor().redact("my OTP is 991122")
        assertFalse(english.text.contains("991122"))

        assertTrue(PiiRedactor().containsSecret("رمز التحقق 482913"))
    }

    @Test
    fun ordinaryNumbersAreNotRedactedAsOtp() {
        val result = PiiRedactor().redact("سنة 2026 ورقم الطلب 123456")
        assertTrue(result.text.contains("2026"))
        assertTrue(result.text.contains("123456"))
        assertFalse(result.text.contains("OTP_"))
    }

    @Test
    fun passwordValueRedactedAndNotStored() {
        val result = PiiRedactor().redact("كلمة المرور هي hunter2secret")
        assertFalse(result.text.contains("hunter2secret"))
        assertTrue(result.text.contains("PASSWORD_"))
        assertFalse(result.mapping.values.any { it.contains("hunter2secret") })
    }

    // ----------------------------------------------------- local prompts

    /** Rough token estimate: Arabic words ~1.5 tokens, symbols 1. */
    private fun approxTokens(text: String): Int =
        (text.split(Regex("\\s+")).count { it.isNotBlank() } * 3 + 1) / 2

    @Test
    fun localChatPromptShortAndToolFree() {
        assertTrue(
            "chat prompt ~${approxTokens(LOCAL_CHAT_PROMPT)} tokens",
            approxTokens(LOCAL_CHAT_PROMPT) <= 120
        )
        val lower = LOCAL_CHAT_PROMPT.lowercase()
        for (word in listOf("أداة", "أدوات", "tool", "حساب")) {
            assertFalse("chat prompt mentions $word", word in lower)
        }
        // Two short Egyptian examples.
        assertEquals(2, LOCAL_CHAT_PROMPT.split("مثال:").size - 1)
    }

    @Test
    fun localAgentPromptCompressedWithExamples() {
        assertTrue(
            "agent prompt ~${approxTokens(LOCAL_AGENT_PROMPT)} tokens",
            approxTokens(LOCAL_AGENT_PROMPT) <= 250
        )
        val examples = LOCAL_AGENT_PROMPT.split("مثال:").size - 1
        assertTrue(examples in 2..3)
        // Structured-output examples present.
        assertTrue(LOCAL_AGENT_PROMPT.contains("\"action\""))
        // Separated prompts: chat never equals agent.
        assertFalse(LOCAL_CHAT_PROMPT == LOCAL_AGENT_PROMPT)
    }
}
