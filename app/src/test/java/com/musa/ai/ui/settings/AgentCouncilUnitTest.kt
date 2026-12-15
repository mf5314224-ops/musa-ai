package com.musa.ai.ui.settings

import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.InMemoryWorkspaceStore
import com.musa.ai.ui.home.MusaHomeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AgentCouncilUnitTest {

    @Test
    fun parserReadsJsonlAndPlainTextAndRedactsSecretsAndForbiddenWords() {
        val raw = """
            {"id":"1","sender":"موسى","role":"المنسّق","text":"تم فحص المفتاح AIzaSyD1234567890abcdefghijk","time":"09:00"}
            [09:02] حارس الأمان: تم رفض إرسال Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9 من الحاضنة
            المساعد الصوتي: جاهز لتلخيص ملاحظات اليوم
        """.trimIndent()

        val parsed = AgentCouncilParser.parseRawContent(raw)
        assertEquals(3, parsed.size)

        assertEquals("موسى", parsed[0].senderName)
        assertFalse(parsed[0].content.contains("AIzaSyD"))
        assertTrue(parsed[0].content.contains("[مخفي للأمان]"))

        assertEquals("حارس الأمان", parsed[1].senderName)
        assertEquals("09:02", parsed[1].timeLabel)
        assertFalse(parsed[1].content.contains("eyJhbGci"))
        assertFalse(parsed[1].content.contains("الحاضنة"))

        assertEquals("المساعد الصوتي", parsed[2].senderName)
        assertEquals("جاهز لتلخيص ملاحظات اليوم", parsed[2].content)
    }

    @Test
    fun controllerLoadsRefreshesAttachesFileAndPostsDirectiveToAgentCouncil() = runTest {
        val councilRepo = InMemoryAgentCouncilRepository()
        val vm = MusaHomeViewModel(
            workspaceStore = InMemoryWorkspaceStore(),
            settingsStore = InMemorySettingsStore(),
            localModelManager = InMemoryLocalModelManager(),
            capabilityChecker = FakeDeviceCapabilityChecker(),
            councilRepository = councilRepo,
            scope = CoroutineScope(UnconfinedTestDispatcher())
        )

        // قراءة عند الطلب
        vm.settings.loadAgentCouncil()
        assertEquals(3, vm.homeUiState.value.councilMessages.size)
        assertEquals(1, councilRepo.refreshCallCount)

        // ربط ملف دردشة مختار من الهاتف
        vm.settings.attachAgentCouncilFile("content://docs/council.jsonl", "council.jsonl")
        assertEquals("council.jsonl", vm.homeUiState.value.councilSourceLabel)

        // إرسال توجيه من المستخدم إلى مجلس الوكلاء مع إخفاء أي سر
        vm.settings.postToAgentCouncil("توقفوا عن استخدام sk-secret1234567890abcdef")
        val last = vm.homeUiState.value.councilMessages.last()
        assertTrue(last.isFromUser)
        assertEquals(SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL, last.senderName)
        assertFalse(last.content.contains("sk-secret"))
        assertTrue(last.content.contains("[مخفي للأمان]"))
    }
}