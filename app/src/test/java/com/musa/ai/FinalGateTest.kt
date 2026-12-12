package com.musa.ai

import com.musa.ai.cloud.CloudModels
import com.musa.ai.cloud.CloudProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Final-gate invariants (staged 2026-12-11, NOT yet uploaded).
 *
 * Pure logic only — no Android, no network, no files. Every symbol
 * below was verified in the staged sources before writing this:
 *  - [ModelCatalog] / [ModelInfo]: ci-upload/models5/ModelCatalog.kt
 *    (identical catalog in ~/workspace/musa-ai and in the
 *    per-task-stop/remote2 snapshot): ALL, DEFAULT, byId,
 *    PLACEHOLDER_IDS, isOfferableInPicker.
 *  - [CloudModels] / [CloudProvider]: ci-upload/cloud-models/CloudModels.kt:
 *    TEXT_CHAT_MODELS, LIVE_MODEL_ID, byId, isTextChatModel.
 *
 * Deliberately invariant-based, NOT count/name-based: the older
 * ModelCatalogTest in UnitTests.kt still asserts "3 models, default
 * qwen3-0.6b-nothink" while the staged catalog lists 5 models with
 * DEFAULT = QWEN35_4B — those two assertions are stale and must be
 * fixed or removed before the full suite can be a release gate
 * (see FINAL_TESTS.md §1). These tests pin what must stay true
 * across catalog changes instead of re-pinning today's list.
 *
 * Upload target: app/src/test/java/com/musa/ai/FinalGateTest.kt
 * CI must actually execute it: add
 *   --tests "com.musa.ai.FinalGateTest"
 * to the unit-test step (or run the unfiltered testDebugUnitTest),
 * then confirm the class appears in the test-results artifact.
 */
class FinalGateTest {

    // ---- On-device catalog: the default must always be runnable ----

    @Test
    fun defaultModel_isInCatalog_andNeedsNoToken() {
        // First run must never dead-end on a gated model: the default
        // is listed in ALL and downloads with no HF token.
        assertTrue(ModelCatalog.DEFAULT in ModelCatalog.ALL)
        assertFalse(ModelCatalog.DEFAULT.requiresToken)
    }

    @Test
    fun catalog_idsAndFileNames_areUnique() {
        val ids = ModelCatalog.ALL.map { it.id }
        val files = ModelCatalog.ALL.map { it.fileName }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(files.size, files.toSet().size)
    }

    @Test
    fun catalog_everyUrlIsHttps_andEndsWithItsFileName() {
        // A URL/fileName mismatch downloads the wrong bundle (or a
        // 404 HTML page) and only fails hours later at load time.
        for (model in ModelCatalog.ALL) {
            assertTrue(model.id, model.url.startsWith("https://"))
            assertTrue(model.id, model.url.endsWith("/" + model.fileName))
            assertTrue(model.id, model.sizeBytes > 0)
        }
    }

    @Test
    fun byId_roundTripsEveryModel_andFallsBackToDefault() {
        for (model in ModelCatalog.ALL) {
            assertEquals(model, ModelCatalog.byId(model.id))
        }
        assertEquals(ModelCatalog.DEFAULT, ModelCatalog.byId("does-not-exist"))
        assertEquals(ModelCatalog.DEFAULT, ModelCatalog.byId(""))
    }

    @Test
    fun placeholderIds_areNeverOffered_andNeverInCatalog() {
        // C-038: placeholder providers (ChatGPT/Claude/…) must never
        // appear in the picker as if they were runnable models.
        for (id in ModelCatalog.PLACEHOLDER_IDS) {
            assertFalse(id, ModelCatalog.isOfferableInPicker(id))
            assertTrue(id, ModelCatalog.ALL.none { it.id == id })
        }
        for (model in ModelCatalog.ALL) {
            assertTrue(model.id, ModelCatalog.isOfferableInPicker(model.id))
        }
    }

    // ---- Cloud registry: free-only is a release promise ----

    @Test
    fun cloudRegistry_everyModelIsLabelledFree() {
        assertTrue(CloudModels.TEXT_CHAT_MODELS.isNotEmpty())
        for (model in CloudModels.TEXT_CHAT_MODELS) {
            assertTrue(model.id, model.free)
            assertEquals(model.id, "مجاني", model.freeLabel)
        }
    }

    @Test
    fun cloudRegistry_openRouterIdsCarryFreeSuffix() {
        // The ":free" suffix (or the openrouter/free router) is what
        // makes an OpenRouter call $0; the same id without it is paid.
        val openRouter = CloudModels.TEXT_CHAT_MODELS
            .filter { it.provider == CloudProvider.OPENROUTER }
        for (model in openRouter) {
            assertTrue(
                model.id,
                model.id.endsWith(":free") || model.id == "openrouter/free"
            )
        }
    }

    @Test
    fun cloudRegistry_voiceOnlyLiveModelIsNotTextChat() {
        assertFalse(CloudModels.isTextChatModel(CloudModels.LIVE_MODEL_ID))
        assertEquals(null, CloudModels.byId(CloudModels.LIVE_MODEL_ID))
        assertTrue(CloudModels.isTextChatModel(CloudModels.DEFAULT.id))
    }
}
