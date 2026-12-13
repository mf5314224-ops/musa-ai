package com.musa.ai
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class GeminiNextTest {
    @Test fun mcpRequest() {
        val r = JSONObject(McpRpc.toolsCall(3, "read_file", JSONObject().put("path", "/x")))
        assertEquals("2.0", r.getString("jsonrpc")); assertEquals("tools/call", r.getString("method"))
        assertEquals("read_file", r.getJSONObject("params").getString("name"))
    }
    @Test fun mcpParse() {
        assertTrue(McpRpc.parseResult("""{"result":{"content":[{"type":"text","text":"ok"}]}}""").contains("ok"))
        assertThrows(IllegalStateException::class.java) {
            McpRpc.parseResult("""{"error":{"code":-32601,"message":"no method"}}""") }
        assertThrows(IllegalStateException::class.java) {
            McpRpc.parseResult("""{"result":{"isError":true,"content":[{"type":"text","text":"boom"}]}}""") }
    }
    @Test fun mcpUrlGate() {
        assertTrue(McpRpc.urlAllowed("https://example.com/mcp"))
        assertTrue(McpRpc.urlAllowed("http://127.0.0.1:8080/mcp"))
        assertFalse(McpRpc.urlAllowed("http://example.com/mcp"))
        assertFalse(McpRpc.urlAllowed("not a url"))
    }
    @Test fun exportSave() {
        assertEquals("musa-chat-5.md", ExportSave.fileName("md", 5))
        assertEquals("application/json", ExportSave.mime("json"))
    }
    @Test fun keyMigrationPlan() {
        assertEquals(listOf("gemini_key" to "gemini_key_enc"),
            SecureKeyStore.migrationPlan(setOf("gemini_key", "dark_mode")))
        assertTrue(SecureKeyStore.migrationPlan(setOf("dark_mode")).isEmpty())
    }
}
