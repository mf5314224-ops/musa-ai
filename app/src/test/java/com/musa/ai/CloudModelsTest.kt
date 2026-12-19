package com.musa.ai

import com.musa.ai.cloud.CloudCallOutcome
import com.musa.ai.cloud.CloudError
import com.musa.ai.cloud.CloudModels
import com.musa.ai.cloud.GeminiCloudModelClient
import com.musa.ai.cloud.classifyCloudFailure
import com.musa.ai.cloud.extractHttpCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * C-033 — cloud-model unit tests (JUnit, no network, no Android).
 *
 * Covers only pure logic: the registry filter, the error classifier,
 * the request/reply JSON helpers, and the Gemini client wrapper with
 * an injected fake transport (so 401 / 429 / 5xx / offline are
 * simulated, never sent). Nothing here touches HttpURLConnection,
 * prefs, or the ViewModel, so it runs on the JVM.
 *
 * NOT covered here (needs the device, parent runs it): picking a cloud
 * model in the picker and getting a real answer; the missing-key notice
 * on the phone; a real 429 / offline turn end-to-end.
 */
class CloudModelsTest {

    // ---- Registry: only the three confirmed ids, Live excluded ----

    @Test
    fun registryHasExactlyThreeTextChatModels() {
        // Gemini-only view stays the three confirmed ids.
        val models = CloudModels.textChatModels(hasApiKey = true)
        assertEquals(3, models.size)
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-2.5-flash", "gemini-3.8-flash"),
            models.map { it.id }
        )
    }

    @Test
    fun registryIsFreeOnlyAcrossProviders() {
        val all = CloudModels.availableModels(true, true, true)
        assertEquals(10, all.size)
        assertTrue(all.all { it.free })
        // OpenRouter entries must carry the free marker; no paid id.
        assertTrue(
            all.filter { it.provider == com.musa.ai.cloud.CloudProvider.OPENROUTER }
                .all { it.id == "openrouter/free" || it.id.endsWith(":free") }
        )
        assertEquals(
            listOf("openai/gpt-oss-120b", "openai/gpt-oss-20b"),
            CloudModels.modelsFor(com.musa.ai.cloud.CloudProvider.GROQ, true).map { it.id }
        )
        // A provider without a key offers nothing.
        assertTrue(CloudModels.modelsFor(com.musa.ai.cloud.CloudProvider.GROQ, false).isEmpty())
        assertEquals(3, CloudModels.availableModels(true, false, false).size)
    }

    @Test
    fun defaultIsFlashLite() {
        assertEquals("gemini-3.5-flash-lite", CloudModels.DEFAULT_ID)
        assertEquals(CloudModels.FLASH_LITE, CloudModels.DEFAULT)
    }

    @Test
    fun textChatModelsHiddenWithoutKey() {
        assertTrue(CloudModels.textChatModels(hasApiKey = false).isEmpty())
    }

    @Test
    fun liveVoiceModelExcludedFromTextChat() {
        assertEquals("gemini-3.8-live", CloudModels.LIVE_MODEL_ID)
        assertEquals(null, CloudModels.byId("gemini-3.8-live"))
        assertFalse(CloudModels.isTextChatModel("gemini-3.8-live"))
        assertFalse(
            CloudModels.textChatModels(hasApiKey = true).any { it.id == "gemini-3.8-live" }
        )
    }

    @Test
    fun unknownIdIsNotATextChatModel() {
        assertEquals(null, CloudModels.byId("gemini-4-neon"))
        assertFalse(CloudModels.isTextChatModel("gemini-4-neon"))
        assertFalse(CloudModels.isTextChatModel(""))
    }

    // ---- Request / reply JSON (same helpers the client wraps) ----

    @Test
    fun buildRequestJson_containsPromptHistoryAndRoles() {
        val json = GeminiCloudClient.buildRequestJson(
            "كيف أطبخ البيتزا؟",
            listOf("user" to "مرحباً", "model" to "أهلاً بيك")
        )
        assertTrue(json.contains("كيف أطبخ البيتزا؟"))
        assertTrue(json.contains("مرحباً"))
        assertTrue(json.contains("\"role\":\"user\""))
        assertTrue(json.contains("\"role\":\"model\""))
        assertTrue(json.contains("generationConfig"))
    }

    @Test
    fun parseReply_concatenatesPartsAndTrims() {
        val json = """
            {"candidates":[{"content":{"parts":[{"text":"أولاً: "},{"text":"سخّن الفرن."}],"role":"model"}}]}
        """.trimIndent()
        assertEquals("أولاً: سخّن الفرن.", GeminiCloudClient.parseReply(json))
    }

    @Test
    fun parseReply_emptyWhenNoParts() {
        assertEquals("", GeminiCloudClient.parseReply("""{"candidates":[{"content":{}}]}"""))
    }

    // ---- Error classification ----

    @Test
    fun classify401And403AreInvalidKey() {
        assertEquals(CloudError.InvalidKey, classifyCloudFailure(401, null))
        assertEquals(CloudError.InvalidKey, classifyCloudFailure(403, null))
        assertTrue(CloudError.InvalidKey.userMessage.contains("الإعدادات"))
    }

    @Test
    fun classify429IsRateLimited() {
        assertEquals(CloudError.RateLimited, classifyCloudFailure(429, null))
    }

    @Test
    fun classify5xxIsServerError() {
        assertEquals(CloudError.ServerError, classifyCloudFailure(500, null))
        assertEquals(CloudError.ServerError, classifyCloudFailure(503, null))
    }

    @Test
    fun classifyOtherCodesAreUnknown() {
        assertEquals(CloudError.InvalidModel, classifyCloudFailure(400, null))
        assertEquals(CloudError.InvalidModel, classifyCloudFailure(404, null))
        assertEquals(CloudError.Unknown, classifyCloudFailure(418, null))
    }

    @Test
    fun classifyNoHttpCode_unknownHostIsNoInternet() {
        assertEquals(
            CloudError.NoInternet,
            classifyCloudFailure(null, UnknownHostException("generativelanguage.googleapis.com"))
        )
    }

    @Test
    fun classifyNoHttpCode_timeoutIsServerError() {
        assertEquals(
            CloudError.ServerError,
            classifyCloudFailure(null, SocketTimeoutException("Read timed out"))
        )
    }

    @Test
    fun classifyNullNullIsUnknown() {
        assertEquals(CloudError.Unknown, classifyCloudFailure(null, null))
    }

    @Test
    fun extractHttpCode_prefersTypedException() {
        assertEquals(
            401,
            extractHttpCode(GeminiHttpException(401, "خطأ من Gemini (HTTP 401)."))
        )
    }

    @Test
    fun extractHttpCode_fallsBackToLegacyMessageFormat() {
        val legacy = IllegalStateException("خطأ من Gemini (HTTP 429). تأكد من المفتاح والإنترنت.")
        assertEquals(429, extractHttpCode(legacy))
        assertEquals(CloudError.RateLimited, classifyCloudFailure(null, legacy))
    }

    @Test
    fun missingKeyMessageAsksForSettings() {
        assertEquals("أدخل مفتاح Gemini في الإعدادات.", CloudModels.MISSING_KEY_MESSAGE)
        assertEquals(CloudError.MissingKey.userMessage, CloudModels.MISSING_KEY_MESSAGE)
    }

    // ---- Client wrapper with a fake transport (no network) ----

    private fun failingClient(
        failures: List<Result<String>>,
        calls: MutableList<String>
    ): GeminiCloudModelClient {
        var index = 0
        return GeminiCloudModelClient { _, _, _, model ->
            calls.add(model)
            val result = failures[minOf(index, failures.lastIndex)]
            index++
            result
        }
    }

    @Test
    fun clientSuccess_returnsTextInOneAttempt() = runBlocking {
        val calls = mutableListOf<String>()
        val client = GeminiCloudModelClient { _, _, _, model ->
            calls.add(model)
            Result.success("سخّن الفرن على 220 درجة.")
        }
        val outcome = client.generate(
            "key", "gemini-3.5-flash-lite", "كيف أطبخ البيتزا؟", emptyList()
        )
        assertTrue(outcome is CloudCallOutcome.Success)
        outcome as CloudCallOutcome.Success
        assertEquals("سخّن الفرن على 220 درجة.", outcome.text)
        assertEquals("gemini-3.5-flash-lite", outcome.modelId)
        assertEquals(1, outcome.attempts)
        assertEquals(listOf("gemini-3.5-flash-lite"), calls)
        assertTrue(outcome.elapsedMs >= 0)
    }

    @Test
    fun client401_isInvalidKeyWithNoRetry() = runBlocking {
        val calls = mutableListOf<String>()
        val client = failingClient(
            listOf(Result.failure(GeminiHttpException(401, "خطأ من Gemini (HTTP 401)."))),
            calls
        )
        val outcome = client.generate("bad-key", "gemini-3.5-flash-lite", "سؤال", emptyList())
        assertTrue(outcome is CloudCallOutcome.Failure)
        outcome as CloudCallOutcome.Failure
        assertEquals(CloudError.InvalidKey, outcome.error)
        assertEquals(1, outcome.attempts)
        assertEquals(1, calls.size)
    }

    @Test
    fun client429_isRateLimitedWithNoRetry() = runBlocking {
        val calls = mutableListOf<String>()
        val client = failingClient(
            listOf(Result.failure(GeminiHttpException(429, "خطأ من Gemini (HTTP 429)."))),
            calls
        )
        val outcome = client.generate("key", "gemini-2.5-flash", "سؤال", emptyList())
        assertTrue(outcome is CloudCallOutcome.Failure)
        outcome as CloudCallOutcome.Failure
        assertEquals(CloudError.RateLimited, outcome.error)
        assertEquals(1, outcome.attempts)
    }

    @Test
    fun client500_retriesOnceThenFails() = runBlocking {
        val calls = mutableListOf<String>()
        val client = failingClient(
            listOf(Result.failure(GeminiHttpException(500, "خطأ من Gemini (HTTP 500)."))),
            calls
        )
        val outcome = client.generate("key", "gemini-3.8-flash", "سؤال", emptyList())
        assertTrue(outcome is CloudCallOutcome.Failure)
        outcome as CloudCallOutcome.Failure
        assertEquals(CloudError.ServerError, outcome.error)
        assertEquals(2, outcome.attempts)
        assertEquals(2, calls.size)
    }

    @Test
    fun client500_succeedsOnRetry() = runBlocking {
        var calls = 0
        val client = GeminiCloudModelClient { _, _, _, _ ->
            calls++
            if (calls == 1) {
                Result.failure(GeminiHttpException(503, "خطأ من Gemini (HTTP 503)."))
            } else {
                Result.success("تم.")
            }
        }
        val outcome = client.generate("key", "gemini-3.5-flash-lite", "سؤال", emptyList())
        assertTrue(outcome is CloudCallOutcome.Success)
        outcome as CloudCallOutcome.Success
        assertEquals(2, outcome.attempts)
        assertEquals(2, calls)
    }

    @Test
    fun clientOffline_isNoInternetWithNoRetry() = runBlocking {
        val calls = mutableListOf<String>()
        val client = failingClient(
            listOf(Result.failure(UnknownHostException("generativelanguage.googleapis.com"))),
            calls
        )
        val outcome = client.generate("key", "gemini-3.5-flash-lite", "سؤال", emptyList())
        assertTrue(outcome is CloudCallOutcome.Failure)
        outcome as CloudCallOutcome.Failure
        assertEquals(CloudError.NoInternet, outcome.error)
        assertEquals(1, outcome.attempts)
    }

    @Test
    fun clientBlankKey_neverCallsTransport() = runBlocking {
        val calls = mutableListOf<String>()
        val client = failingClient(listOf(Result.success("x")), calls)
        val outcome = client.generate("", "gemini-3.5-flash-lite", "سؤال", emptyList())
        assertTrue(outcome is CloudCallOutcome.Failure)
        outcome as CloudCallOutcome.Failure
        assertEquals(CloudError.MissingKey, outcome.error)
        assertEquals(0, outcome.attempts)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun clientUnknownModel_neverCallsTransport() = runBlocking {
        val calls = mutableListOf<String>()
        val client = failingClient(listOf(Result.success("x")), calls)
        val outcome = client.generate("key", "gemini-3.8-live", "سؤال", emptyList())
        assertTrue(outcome is CloudCallOutcome.Failure)
        outcome as CloudCallOutcome.Failure
        assertEquals(CloudError.InvalidModel, outcome.error)
        assertEquals(0, outcome.attempts)
        assertTrue(calls.isEmpty())
    }
}
