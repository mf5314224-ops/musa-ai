package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class All112dTest {
 @Test fun arabicNorm(){ assertTrue(ArabicNormalize.matches("الذاكرة","ذَاكِرَة موسى")); assertFalse(ArabicNormalize.matches("صوت","ذاكرة")) }
 @Test fun agentEvidence(){ assertTrue(AgentTools5.verified("a","b","shot")); assertFalse(AgentTools5.verified("a","a","shot")) }
 @Test fun mask(){ assertEquals("••••1234",SecurityNote.mask("abcdef1234")) }
 @Test fun exportFile(){ assertEquals("musa-chat-5.json",ExportFile.name("json",5)); assertEquals("text/markdown",ExportFile.mime("md")) }
 @Test fun mcpHonest(){ assertTrue(McpClientPlan.status("read_file",true,false).contains("غير موصول")) }
 @Test fun voiceRestart(){ assertTrue(VoiceRestart.afterBargeIn(true).contains("بسمعك")) }
}
