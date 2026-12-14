package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class MikaWireTest {
 @Test fun takeoverOnOrderText(){ assertTrue(TakeoverGate.needsHuman("سجل تسجيل الدخول")); assertFalse(TakeoverGate.needsHuman("اسأل عن البطارية")) }
 @Test fun skillTrustAndSchedule(){ var s=LearnedSkill("x",listOf("a")); repeat(3){s=s.record(true)}; assertTrue(s.trusted())
  assertTrue(ScheduledAgentTask("d","t",60).due(0L,3_600_000L)); assertFalse(ScheduledAgentTask("d","t",60,false).due(0L,3_600_000L)) }
 @Test fun hostSurfaceChannel(){ assertTrue(RemoteHost("بيت","192.168.1.5").valid()); assertFalse(RemoteHost("","").valid())
  assertEquals(UiSurface.WEB,UiSwitch.toggle(UiSurface.NATIVE)); assertTrue(UiSwitch.preservesConversation())
  assertFalse(MessageChannels.allowed("whatsapp",false)); assertTrue(MessageChannels.allowed("whatsapp",true)) }
 @Test fun replayRedacted(){ val c=ReplayExport.card("موسى","token=abc123 hello"); assertFalse(c.contains("abc123")); assertTrue(c.contains("sha256:")) }
 @Test fun capsuleCompanionCard(){ assertTrue(FloatingCapsule().show("يعمل").visible); assertFalse(FloatingCapsule(true).hide().visible)
  assertEquals(CompanionMood.ERROR,Companion.mood(true,true,false)); assertTrue(PluginToolCard("t","عنوان",listOf("f")).valid()) }
}
