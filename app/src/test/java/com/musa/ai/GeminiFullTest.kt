package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class GeminiFullTest {
    @Test fun design() {
        assertTrue(GeminiDesign.wcagAa(GeminiDesign.TEXT, GeminiDesign.CANVAS))
        assertFalse(GeminiDesign.blurAllowed(30, true, false))
        assertTrue(GeminiDesign.blurAllowed(31, true, false))
        assertEquals(1f, GeminiDesign.pressScale(true, true)) }
    @Test fun ocr() {
        val low = OcrBox("إعدادات", 60, 0, 0, 100, 40)
        assertTrue(GeminiOcr.uniqueMatch(listOf(low), "اعدادات").isFailure)
        val a = OcrBox("حفظ", 85, 0, 0, 50, 40); val b = OcrBox("حفظ", 85, 60, 0, 110, 40)
        assertTrue(GeminiOcr.uniqueMatch(listOf(a, b), "حفظ").isFailure)
        val win = OcrBox("حفظ", 95, 60, 0, 110, 40)
        assertEquals(95, GeminiOcr.uniqueMatch(listOf(a, win), "حفظ").getOrThrow().confidence) }
    @Test fun agent() {
        assertTrue(GeminiAgent.verified("a", "b", "shot"))
        assertFalse(GeminiAgent.verified("a", "a", "shot"))
        assertFalse(GeminiAgent.mayMutate(true, false))
        assertTrue(GeminiAgent.claim("tap_element", "a", "a", null).contains("لم يثبت")) }
    @Test fun security() {
        assertEquals("••••1234", GeminiSecurity.mask("abcdef1234"))
        assertFalse(GeminiSecurity.redact("api_key=secret123").contains("secret123")) }
    @Test fun misc() {
        assertTrue(GeminiArabic.matches("الذاكرة", "ذَاكِرَة موسى"))
        assertTrue(GeminiStream.shouldFlush(0, 40, false))
        assertTrue(GeminiDebate.withinBudget(2, 18))
        assertFalse(GeminiExport.safeAttachment("../x.txt", 10))
        assertEquals("speaker", GeminiVoice.route(true, true))
        assertTrue(GeminiMcp.status("read_file", true, false).contains("غير موصول"))
        assertEquals(112, GeminiAcceptance.featureCount)
        assertFalse(GeminiAcceptance.go(true, true, true, false, true, true)) }
}
