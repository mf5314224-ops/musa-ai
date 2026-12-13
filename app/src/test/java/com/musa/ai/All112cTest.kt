package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class All112cTest {
    @Test fun mcpGate() {
        assertTrue(McpGate.decide("read_file", true, false).startsWith("مسموح"))
        assertTrue(McpGate.decide("write_file", true, false).contains("موافقتك"))
        assertTrue(McpGate.decide("read_file", false, true).contains("غير مفعّلة"))
        assertTrue(McpGate.policyAr().contains("MCP"))
    }
    @Test fun export() {
        val md = ExportShare.markdown(listOf("أنت" to "سلام", "موسى" to "أهلاً"))
        assertTrue(md.contains("# محادثة موسى AI")); assertTrue(md.contains("**أنت:** سلام"))
        assertTrue(ExportShare.json(listOf("أنت" to "a\"b")).contains("a\\\"b"))
    }
    @Test fun debateBudgetLabel() {
        assertTrue(DebateBudgetLabel.label(3).contains("متبقي 15"))
        assertTrue(DebateBudgetLabel.label(18).contains("انتهت"))
    }
    @Test fun bargeInHint() {
        assertTrue(BargeInLabel.hint(true,true).contains("للمقاطعة"))
        assertTrue(BargeInLabel.hint(false,false).contains("ابدأ الكلام"))
    }
    @Test fun pipHonest() {
        assertFalse(PipStreamState.label(false,false) == "بث حي")
        assertEquals("بث حي", PipStreamState.label(true,true))
    }
}
