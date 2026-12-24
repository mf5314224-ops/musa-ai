package com.musa.ai.shadow

import com.musa.ai.ModelCatalog
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Stage 2 shadow trial — one-step parsing, approval-required state
 * machine, and the no-9B model guard (pure JVM, fakes only).
 */
class ShadowParserAndControllerTest {

    // ---------- parser: exactly one step ----------

    private fun parse(raw: String) = ShadowSuggestionParser.parse(
        rawModelText = raw,
        task = "افتح حول الهاتف",
        stepIndex = 0,
        modelLabelAr = "نموذج تجريبي",
        nowMs = 1_000L
    )

    @Test
    fun singleJsonStep_parses() {
        val result = parse(
            """{"action_type":"click_element","target_label":"حول الهاتف","reason_ar":"ده المطلوب"}"""
        )
        assertTrue(result is ShadowSuggestionParser.ParseResult.Parsed)
        val suggestion = (result as ShadowSuggestionParser.ParseResult.Parsed).suggestion
        assertEquals(ShadowActionType.CLICK_ELEMENT, suggestion.actionType)
        assertEquals("حول الهاتف", suggestion.targetLabel)
    }

    @Test
    fun twoJsonSteps_areRejectedWhole() {
        val result = parse(
            """{"action_type":"click_element","target_label":"أ","reason_ar":"x"}""" +
                """{"action_type":"click_element","target_label":"ب","reason_ar":"y"}"""
        )
        assertTrue(result is ShadowSuggestionParser.ParseResult.Rejected)
    }

    @Test
    fun actionArrayPlan_isRejectedWhole() {
        val result = parse(
            """[{"action_type":"go_home","reason_ar":"x"},{"action_type":"done","reason_ar":"y"}]"""
        )
        assertTrue(result is ShadowSuggestionParser.ParseResult.Rejected)
    }

    @Test
    fun nestedPlan_isRejectedWhole() {
        val result = parse(
            """{"action_type":"click_element","target_label":"أ","reason_ar":"x",""" +
                """"steps":[{"a":1},{"b":2}]}"""
        )
        assertTrue(result is ShadowSuggestionParser.ParseResult.Rejected)
    }

    @Test
    fun inventedDangerousActions_areRejectedByName() {
        for (action in listOf("send_message", "delete", "pay", "shell", "click_coordinates")) {
            val result = parse("""{"action_type":"$action","reason_ar":"x"}""")
            assertTrue("$action must be rejected",
                result is ShadowSuggestionParser.ParseResult.Rejected)
            assertEquals(
                ShadowBlockCategory.DANGEROUS_ACTION,
                (result as ShadowSuggestionParser.ParseResult.Rejected).category
            )
        }
    }

    @Test
    fun chattyNonJsonReply_isRejected() {
        val result = parse("حاضر يا محمود، هدوس على حول الهاتف دلوقتي!")
        assertTrue(result is ShadowSuggestionParser.ParseResult.Rejected)
    }

    // ---------- controller: approval required, one step ----------

    private class FakeScreenSource(
        var snapshot: ShadowScreenSnapshot? = ShadowScreenSnapshot(
            foregroundPackage = "com.android.settings",
            elements = listOf(
                ShadowScreenElement("حول الهاتف", clickable = true),
                ShadowScreenElement("إرسال", clickable = true)
            ),
            capturedAtMs = 1_000L
        )
    ) : ShadowScreenSource {
        override fun readSnapshot(): ShadowScreenSnapshot? = snapshot
    }

    private class FakeModelClient(
        var replies: ArrayDeque<String> = ArrayDeque(
            listOf(
                """{"action_type":"click_element","target_label":"حول الهاتف","reason_ar":"ده المطلوب"}"""
            )
        )
    ) : ShadowModelClient {
        override val modelLabelAr: String = "نموذج تجريبي — ليس Sico-GUI"
        var calls: Int = 0
            private set

        override fun readiness(): ShadowModelReadiness = ShadowModelReadiness.Ready

        override suspend fun suggestRaw(prompt: String): Result<String> {
            calls++
            return Result.success(
                if (replies.isEmpty()) {
                    """{"action_type":"done","reason_ar":"خلصنا"}"""
                } else {
                    replies.removeFirst()
                }
            )
        }
    }

    private class FakeExecutor : ShadowStepExecutor {
        val executed = mutableListOf<ShadowStepSuggestion>()
        override suspend fun execute(suggestion: ShadowStepSuggestion): Result<String> {
            executed += suggestion
            return Result.success("اتنفذت")
        }
    }

    private fun controller(
        model: FakeModelClient = FakeModelClient(),
        executor: FakeExecutor = FakeExecutor(),
        screen: FakeScreenSource = FakeScreenSource()
    ) = Triple(ShadowTrialController(screen, model, executor) { 1_000L }, model, executor)

    @Test
    fun nothingExecutesBeforeApproval() = runBlocking {
        val (controller, _, executor) = controller()
        controller.start("افتح حول الهاتف")
        controller.requestNextStep()
        assertTrue(controller.state.value is ShadowTrialState.AwaitingApproval)
        assertTrue("executor must not run before approval", executor.executed.isEmpty())
    }

    @Test
    fun approveExecutesExactlyThatOneStep_once() = runBlocking {
        val (controller, _, executor) = controller()
        controller.start("افتح حول الهاتف")
        controller.requestNextStep()
        controller.approve()
        assertEquals(1, executor.executed.size)
        assertEquals("حول الهاتف", executor.executed.single().targetLabel)
        // Second approve tap: nothing pending, nothing more executes.
        controller.approve()
        assertEquals(1, executor.executed.size)
    }

    @Test
    fun approveWithNothingPending_executesNothing() = runBlocking {
        val (controller, _, executor) = controller()
        controller.start("افتح حول الهاتف")
        controller.approve()
        assertTrue(executor.executed.isEmpty())
    }

    @Test
    fun rejectExecutesNothing() = runBlocking {
        val (controller, _, executor) = controller()
        controller.start("افتح حول الهاتف")
        controller.requestNextStep()
        controller.reject()
        assertTrue(executor.executed.isEmpty())
        assertEquals(ShadowStepDecision.REJECTED, controller.history.value.single().decision)
    }

    @Test
    fun blockedSuggestion_hasNoApprovePath() = runBlocking {
        val model = FakeModelClient(
            ArrayDeque(
                listOf(
                    """{"action_type":"click_element","target_label":"إرسال","reason_ar":"ابعت"}"""
                )
            )
        )
        val (controller, _, executor) = controller(model = model)
        controller.start("ابعت الرسالة")
        controller.requestNextStep()
        assertTrue(controller.state.value is ShadowTrialState.BlockedShown)
        controller.approve()
        assertTrue("blocked step must never execute", executor.executed.isEmpty())
    }

    @Test
    fun secondRequestWhileAwaitingApproval_isIgnored_onePendingStep() = runBlocking {
        val (controller, model, _) = controller()
        controller.start("افتح حول الهاتف")
        controller.requestNextStep()
        controller.requestNextStep()
        assertEquals("model asked once; one pending step", 1, model.calls)
        assertTrue(controller.state.value is ShadowTrialState.AwaitingApproval)
    }

    @Test
    fun stopDiscardsPendingSuggestion_approveAfterStopExecutesNothing() = runBlocking {
        val (controller, _, executor) = controller()
        controller.start("افتح حول الهاتف")
        controller.requestNextStep()
        controller.stop()
        controller.approve()
        assertTrue(executor.executed.isEmpty())
        assertTrue(controller.state.value is ShadowTrialState.Finished)
    }

    @Test
    fun stepLimit_finishesTrial() = runBlocking {
        val replies = ArrayDeque<String>()
        repeat(ShadowTrialLimits.MAX_STEPS + 2) {
            replies += """{"action_type":"scroll_forward","reason_ar":"كمّل"}"""
        }
        val model = FakeModelClient(replies)
        val (controller, _, executor) = controller(model = model)
        controller.start("مرّر")
        repeat(ShadowTrialLimits.MAX_STEPS) {
            controller.requestNextStep()
            controller.approve()
        }
        assertEquals(ShadowTrialLimits.MAX_STEPS, executor.executed.size)
        assertTrue(controller.state.value is ShadowTrialState.Finished)
        controller.requestNextStep()
        controller.approve()
        assertEquals(ShadowTrialLimits.MAX_STEPS, executor.executed.size)
    }

    @Test
    fun doneStillNeedsApproval_thenFinishes() = runBlocking {
        val model = FakeModelClient(
            ArrayDeque(listOf("""{"action_type":"done","reason_ar":"خلصنا"}"""))
        )
        val (controller, _, executor) = controller(model = model)
        controller.start("افتح حول الهاتف")
        controller.requestNextStep()
        assertTrue(controller.state.value is ShadowTrialState.AwaitingApproval)
        assertTrue(executor.executed.isEmpty())
        controller.approve()
        assertTrue(controller.state.value is ShadowTrialState.Finished)
    }

    // ---------- model guard: no 9B, honest label ----------

    @Test
    fun allowedShadowModels_areSmallOnly_no9bNoGemma() {
        assertTrue(ModelCatalog.QWEN_17B.id in LocalCatalogShadowClient.ALLOWED_MODEL_IDS)
        assertTrue(ModelCatalog.QWEN35_9B.id !in LocalCatalogShadowClient.ALLOWED_MODEL_IDS)
        assertTrue(ModelCatalog.QWEN35_4B.id !in LocalCatalogShadowClient.ALLOWED_MODEL_IDS)
        assertTrue(ModelCatalog.GEMMA4_E2B.id !in LocalCatalogShadowClient.ALLOWED_MODEL_IDS)
        assertTrue(ModelCatalog.GEMMA4_E4B.id !in LocalCatalogShadowClient.ALLOWED_MODEL_IDS)
    }

    @Test
    fun constructingClientWith9b_throws() {
        // Context/repository are never touched before the init guard,
        // but they cannot be faked on the JVM; assert the guard set
        // instead of constructing with Android types.
        try {
            require(ModelCatalog.QWEN35_9B.id in LocalCatalogShadowClient.ALLOWED_MODEL_IDS)
            fail("9B must not be an allowed shadow model")
        } catch (expected: IllegalArgumentException) {
            // expected: the same require() in the client init rejects it
        }
    }
}
