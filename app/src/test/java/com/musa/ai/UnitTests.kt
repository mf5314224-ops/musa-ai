package com.musa.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun catalogHasThreeModels() {
        assertEquals(3, ModelCatalog.ALL.size)
    }

    @Test
    fun defaultModelIsQwen06B() {
        assertEquals("qwen3-0.6b-nothink", ModelCatalog.DEFAULT.id)
        assertFalse(ModelCatalog.DEFAULT.requiresToken)
    }

    @Test
    fun allUrlsAreHttpsHuggingFaceResolveLinks() {
        for (model in ModelCatalog.ALL) {
            assertTrue(model.id, model.url.startsWith("https://huggingface.co/"))
            assertTrue(model.id, "/resolve/main/" in model.url)
            assertTrue(model.id, model.url.endsWith(".litertlm"))
            assertTrue(model.id, model.fileName.endsWith(".litertlm"))
            assertTrue(model.id, model.sizeBytes > 0)
        }
    }

    @Test
    fun onlyGemmaRequiresToken() {
        assertTrue(ModelCatalog.GEMMA4_E2B.requiresToken)
        assertFalse(ModelCatalog.QWEN_06B.requiresToken)
        assertFalse(ModelCatalog.QWEN_17B.requiresToken)
    }

    @Test
    fun byIdFallsBackToDefault() {
        assertEquals(ModelCatalog.DEFAULT, ModelCatalog.byId("does-not-exist"))
        assertEquals(ModelCatalog.QWEN_17B, ModelCatalog.byId("qwen3-1.7b"))
    }

    @Test
    fun sizesAreOrderedSmallToLarge() {
        val sizes = ModelCatalog.ALL.map { it.sizeBytes }
        assertEquals(sizes.sorted(), sizes)
    }
}

class TextUtilsTest {

    @Test
    fun stripThinkBlocks_removesCompleteBlock() {
        val input = "أولاً <think>تفكير داخلي طويل</think> الإجابة النهائية."
        assertEquals("أولاً  الإجابة النهائية.", stripThinkBlocks(input))
    }

    @Test
    fun stripThinkBlocks_removesUnclosedBlock() {
        val input = "بداية <think>تفكير لم يكتمل"
        assertEquals("بداية", stripThinkBlocks(input))
    }

    @Test
    fun stripThinkBlocks_leavesPlainTextUntouched() {
        val input = "إجابة عادية بدون أي تفكير."
        assertEquals(input, stripThinkBlocks(input))
    }
}

class MusaToolsTest {

    private val tools = MusaTools()

    @Test
    fun calculate_addSubtractMultiplyDivide() {
        assertEquals(7.0, tools.calculate(3.0, "+", 4.0), 0.0)
        assertEquals(5.0, tools.calculate(9.0, "-", 4.0), 0.0)
        assertEquals(42.0, tools.calculate(6.0, "*", 7.0), 0.0)
        assertEquals(4.0, tools.calculate(20.0, "/", 5.0), 0.0)
    }

    @Test
    fun percentage_fifteenPercentOf850() {
        assertEquals(127.5, tools.percentage(15.0, 850.0), 0.001)
    }

    @Test
    fun now_returnsNonEmptyTimestamp() {
        assertTrue(tools.now().isNotBlank())
        assertTrue(tools.now().length >= 10)
    }
}

class GeminiCloudClientTest {

    @Test
    fun buildRequestJson_containsPromptAndSystemPrompt() {
        val json = GeminiCloudClient.buildRequestJson(
            "ما هي عاصمة مصر؟",
            listOf("user" to "مرحباً", "model" to "أهلاً بيك")
        )
        assertTrue(json.contains("ما هي عاصمة مصر؟"))
        assertTrue(json.contains("مرحباً"))
        assertTrue(json.contains("موسى"))
        assertTrue(json.contains("generationConfig"))
    }

    @Test
    fun parseReply_extractsText() {
        val json = """
            {"candidates":[{"content":{"parts":[{"text":"القاهرة هي العاصمة."}],"role":"model"}}]}
        """.trimIndent()
        assertEquals("القاهرة هي العاصمة.", GeminiCloudClient.parseReply(json))
    }

    @Test
    fun parseReply_emptyOnNoCandidates() {
        assertEquals("", GeminiCloudClient.parseReply("""{"candidates":[]}"""))
    }
}
