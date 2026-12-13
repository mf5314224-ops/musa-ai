package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class All112bTest {
 @Test fun mcpReadOnlyAllowedMutatingNeedsApproval(){
  assertTrue(McpAllowlist.allowed("read_file",false))
  assertFalse(McpAllowlist.allowed("write_file",false))
  assertTrue(McpAllowlist.allowed("write_file",true)) }
 @Test fun exportEscapes(){
  assertTrue(Exporter.json("t\"x",listOf("user" to "a\nb")).contains("\\\""))
  assertTrue(Exporter.markdown("T",listOf("user" to "hi")).startsWith("# T")) }
 @Test fun debateBudgetCaps(){
  assertTrue(DebateBudget.canStart(2,17)); assertFalse(DebateBudget.canStart(3,0))
  assertFalse(DebateBudget.canStart(1,18)) }
 @Test fun bargeInStopsTts(){
  val n=VoiceBargeIn.next(VoiceState.SPEAKING,true,false)
  assertEquals(VoiceState.BARGE_IN,n); assertTrue(VoiceBargeIn.stopTts(n)) }
 @Test fun pipHonestAndShellGuard(){
  assertTrue(PipStreamState.label(false,false).contains("Shizuku"))
  assertFalse(ToolAudit.shellAllowed("rm -rf /")); assertTrue(ToolAudit.shellAllowed("ls")) }
}
