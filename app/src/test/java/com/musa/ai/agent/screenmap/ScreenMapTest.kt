package com.musa.ai.agent.screenmap

import com.musa.ai.agent.LocalPlanExecutor
import com.musa.ai.agent.PlanStep
import com.musa.ai.ui.home.RealAgentActionBridge
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage-1 screen-map (Sico-GUI): pure-JVM tests, no Robolectric —
 * the store has no Android imports by design.
 */
class ScreenMapTest {

    private fun obs(
        pkg: String? = "com.example.app",
        texts: List<String> = listOf("الرئيسية", "بحث", "الإعدادات"),
        action: ScreenAction = ScreenAction(ScreenActionKind.TAP, "بحث"),
        destPkg: String? = "com.example.app",
        destTexts: List<String> = listOf("ابحث هنا", "إلغاء"),
        success: Boolean = true,
        failureCode: String? = null,
        atMs: Long = 1_000L
    ) = ScreenObservation(pkg, texts, action, destPkg, destTexts, success, failureCode, atMs)

    // ------------------------------------------------------ fingerprint

    @Test
    fun fingerprintIsStableAndOrderInsensitive() {
        val a = ScreenFingerprint.of("com.example.app", listOf("بحث", "الرئيسية"))
        val b = ScreenFingerprint.of("com.example.app", listOf("الرئيسية", "بحث", "بحث"))
        assertEquals(a, b)
        assertEquals(16, a!!.length)
    }

    @Test
    fun fingerprintDependsOnPackageAndLabels() {
        val base = ScreenFingerprint.of("com.example.app", listOf("بحث"))
        assertNotEquals(base, ScreenFingerprint.of("com.other.app", listOf("بحث")))
        assertNotEquals(base, ScreenFingerprint.of("com.example.app", listOf("إرسال")))
    }

    @Test
    fun fingerprintNullWhenNothingToFingerprint() {
        assertNull(ScreenFingerprint.of(null, emptyList()))
        assertNull(ScreenFingerprint.of("  ", listOf("", "   ")))
    }

    // --------------------------------------------------------- privacy

    @Test
    fun sanitizeDropsPrivateAndUnstableLabels() {
        val kept = ScreenFingerprint.sanitizeElements(
            listOf(
                "بحث",
                "رسالة طويلة جدًا من صديقك فيها كلام كتير لا ينفع يتخزن هنا أبدًا",
                "mf5314224@example.com",
                "https://example.com/secret",
                "123456",
                "كلمة المرور",
                "12:45",
                "الإعدادات"
            )
        )
        assertEquals(listOf("بحث", "الإعدادات"), kept)
    }

    @Test
    fun typedTextIsNeverStored() {
        val store = ScreenMapStore()
        store.record(
            obs(
                action = ScreenAction(ScreenActionKind.TYPE, "كلام خاص كتبه المستخدم"),
                success = true
            )
        )
        val suggestions = store.suggestionsFor(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات")
        )
        assertEquals(1, suggestions.size)
        assertNull(suggestions[0].action.targetLabel)
        assertFalse(store.plannerHintText("com.example.app",
            listOf("الرئيسية", "بحث", "الإعدادات")).contains("خاص"))
    }

    @Test
    fun recordSkipsObservationWithNoScreenIdentity() {
        val store = ScreenMapStore()
        assertFalse(store.record(obs(pkg = null, texts = emptyList())))
        assertEquals(0, store.stats().screenCount)
    }

    // ---------------------------------------------------- record/query

    @Test
    fun countsSuccessAndFailurePerStep() {
        val store = ScreenMapStore()
        store.record(obs(success = true, atMs = 1_000))
        store.record(obs(success = true, atMs = 2_000))
        store.record(
            obs(success = false, failureCode = "NO_CHANGE",
                destTexts = listOf("الرئيسية", "بحث", "الإعدادات"), atMs = 3_000)
        )
        val s = store.suggestionsFor(
            "com.example.app", listOf("الإعدادات", "بحث", "الرئيسية")
        ).single()
        assertEquals(2, s.successCount)
        assertEquals(1, s.failureCount)
        assertEquals(2.0 / 3.0, s.successRate, 0.001)
        assertFalse(s.avoid)
        // Destination learned from the successes survives the failure.
        assertEquals(listOf("ابحث هنا", "إلغاء"), s.destinationElements)
        assertEquals(3_000L, s.lastSeenMs)
        val stats = store.stats()
        assertEquals(2, stats.screenCount)
        assertEquals(1, stats.edgeCount)
        assertEquals(2, stats.totalSuccess)
        assertEquals(1, stats.totalFailure)
    }

    @Test
    fun mostlyFailingStepIsFlaggedAvoidAndRankedLast() {
        val store = ScreenMapStore()
        repeat(3) {
            store.record(
                obs(
                    action = ScreenAction(ScreenActionKind.TAP, "زر بايظ"),
                    success = false, failureCode = "NOT_FOUND",
                    destTexts = listOf("الرئيسية", "بحث", "الإعدادات"),
                    atMs = 1_000L + it
                )
            )
        }
        store.record(obs(success = true, atMs = 5_000))
        val suggestions = store.suggestionsFor(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات")
        )
        assertEquals(2, suggestions.size)
        assertEquals("بحث", suggestions[0].action.targetLabel)
        assertFalse(suggestions[0].avoid)
        assertEquals("زر بايظ", suggestions[1].action.targetLabel)
        assertTrue(suggestions[1].avoid)
    }

    @Test
    fun goalKeywordsBoostMatchingStep() {
        val store = ScreenMapStore()
        store.record(
            obs(
                action = ScreenAction(ScreenActionKind.TAP, "الملف الشخصي"),
                destTexts = listOf("صورتي", "تعديل"), atMs = 1_000
            )
        )
        store.record(obs(success = true, atMs = 2_000)) // TAP بحث -> ابحث هنا
        val suggestions = store.suggestionsFor(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات"),
            goalKeywords = listOf("ابحث")
        )
        assertEquals("بحث", suggestions[0].action.targetLabel)
    }

    @Test
    fun knownScreensAndScreenFor() {
        val store = ScreenMapStore()
        store.record(obs())
        assertEquals(2, store.knownScreens("com.example.app").size)
        assertTrue(store.knownScreens("com.other.app").isEmpty())
        val node = store.screenFor(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات")
        )
        assertEquals(listOf("الرئيسية", "بحث", "الإعدادات"), node!!.elements)
        assertNull(store.screenFor("com.example.app", listOf("شاشة تانية خالص")))
    }

    @Test
    fun findPathUsesOnlyProvenSteps() {
        val store = ScreenMapStore()
        // A --TAP بحث--> B --TAP إلغاء--> C ; A --TAP اختصار--> C failed.
        store.record(obs(atMs = 1_000))
        store.record(
            obs(
                texts = listOf("ابحث هنا", "إلغاء"),
                action = ScreenAction(ScreenActionKind.TAP, "إلغاء"),
                destTexts = listOf("تم", "رجوع"), atMs = 2_000
            )
        )
        store.record(
            obs(
                action = ScreenAction(ScreenActionKind.TAP, "اختصار"),
                destTexts = listOf("تم", "رجوع"),
                success = false, failureCode = "NO_CHANGE", atMs = 3_000
            )
        )
        val a = ScreenFingerprint.of(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات"))!!
        val c = ScreenFingerprint.of("com.example.app", listOf("تم", "رجوع"))!!
        val path = store.findPath(a, c)
        assertEquals(listOf("بحث", "إلغاء"), path.map { it.targetLabel })
        assertTrue(store.findPath(c, a).isEmpty())
        assertTrue(store.findPath(a, a).isEmpty())
    }

    @Test
    fun plannerHintTextIsCompactAndEmptyWhenUnknown() {
        val store = ScreenMapStore()
        assertEquals("", store.plannerHintText("com.example.app", listOf("بحث")))
        store.record(obs())
        val hint = store.plannerHintText(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات"))
        assertTrue(hint.contains("TAP «بحث»"))
        assertTrue(hint.contains("نجحت 1 من 1"))
    }

    // ----------------------------------------------------- persistence

    @Test
    fun fileStoreRoundTripsAndToleratesCorruptLines() {
        val file = File.createTempFile("screenmap", ".tsv")
        try {
            val first = ScreenMapStore(file)
            first.record(obs(atMs = 1_000))
            first.record(obs(success = false, failureCode = "NO_CHANGE", atMs = 2_000))
            // Simulate a torn/corrupt line appended after a crash.
            file.appendText("GARBAGE\u001Fnot\u001Fa\u001Frecord\n", Charsets.UTF_8)

            val reopened = ScreenMapStore(file)
            val s = reopened.suggestionsFor(
                "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات")
            ).single()
            assertEquals(1, s.successCount)
            assertEquals(1, s.failureCount)
            assertEquals(listOf("ابحث هنا", "إلغاء"), s.destinationElements)

            reopened.clear()
            assertEquals(0, ScreenMapStore(file).stats().screenCount)
        } finally {
            file.delete()
            File(file.parentFile, file.name + ".tmp").delete()
        }
    }

    @Test
    fun storeStaysBoundedByPruningLeastRecentlySeen() {
        val store = ScreenMapStore(maxScreens = 4, maxEdges = 3)
        for (i in 0 until 10) {
            store.record(
                obs(
                    texts = listOf("شاشة رقم $i", "بحث"),
                    action = ScreenAction(ScreenActionKind.TAP, "زر $i"),
                    destTexts = listOf("وجهة $i", "رجوع"),
                    atMs = 1_000L + i
                )
            )
        }
        val stats = store.stats()
        assertTrue(stats.screenCount <= 4)
        assertTrue(stats.edgeCount <= 3)
        // The most recent screen is never the one pruned.
        assertTrue(
            store.screenFor("com.example.app", listOf("شاشة رقم 9", "بحث")) != null
        )
    }

    // ------------------------------------------- executor integration

    private class FakeBridge : RealAgentActionBridge {
        var screen: List<String> = listOf("الرئيسية", "بحث", "الإعدادات")
        var tapResult: Boolean = true
        var screenAfterTap: List<String> = listOf("ابحث هنا", "إلغاء")
        override fun openApp(packageName: String): Boolean = true
        override fun tapAt(x: Float, y: Float): Boolean = true
        override fun typeIntoFirstEditable(text: String): Boolean = false
        override fun readScreenTexts(): List<String> = screen
        override fun currentPackageName(): String = "com.example.app"
        override fun tapByText(text: String): Boolean {
            if (tapResult) screen = screenAfterTap
            return tapResult
        }
    }

    @Test
    fun executorRecordsVerifiedTapSuccess() {
        val store = ScreenMapStore()
        val result = LocalPlanExecutor(FakeBridge(), store)
            .executePlan(listOf(PlanStep.Tap("بحث"), PlanStep.Done))
        assertTrue(result.text.contains("بحث"))
        val s = store.suggestionsFor(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات")
        ).single()
        assertEquals(1, s.successCount)
        assertEquals(listOf("ابحث هنا", "إلغاء"), s.destinationElements)
    }

    @Test
    fun executorRecordsTapFailureAndStillReportsIt() {
        val store = ScreenMapStore()
        val bridge = FakeBridge().apply { tapResult = false }
        val result = LocalPlanExecutor(bridge, store)
            .executePlan(listOf(PlanStep.Tap("مش موجود"), PlanStep.Done))
        assertTrue(result.verificationFailed)
        val s = store.suggestionsFor(
            "com.example.app", listOf("الرئيسية", "بحث", "الإعدادات")
        ).single()
        assertEquals(0, s.successCount)
        assertEquals(1, s.failureCount)
    }

    @Test
    fun executorWithoutRecorderBehavesAsBefore() {
        val bridge = FakeBridge().apply { tapResult = false }
        val result = LocalPlanExecutor(bridge)
            .executePlan(listOf(PlanStep.Tap("مش موجود"), PlanStep.Done))
        assertTrue(result.verificationFailed)
    }
}
