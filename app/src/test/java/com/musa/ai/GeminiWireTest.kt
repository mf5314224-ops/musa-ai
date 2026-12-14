package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class GeminiWireTest {
 @Test fun exportName(){ assertEquals("musa-chat-5.md", ExportSave.fileName("md",5)) }
 @Test fun mcpGate(){ assertTrue(McpAllowlist.allowed("list_directory",false)); assertFalse(McpAllowlist.allowed("write_file",false)) }
 @Test fun secretKeys(){ assertEquals(listOf("gemini_key","hf_token","openrouter_key","groq_key"), SecureKeyStore.SECRET_KEYS) }
}
