package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class MikaDshTest {
 @Test fun takeover(){ assertTrue(TakeoverGate.needsHuman("enter OTP")); assertFalse(TakeoverGate.needsHuman("open settings")) }
 @Test fun skill(){ assertTrue(LearnedSkill("x",listOf("a"),3).trusted()) }
 @Test fun schedule(){ assertTrue(ScheduledAgentTask("1","t",60).due(0,3_600_000)) }
 @Test fun replay(){ val c=ReplayExport.card("t","token=abc123 hi"); assertFalse(c.contains("abc123")); assertTrue(c.contains("sha256:")) }
 @Test fun misc(){ assertEquals(UiSurface.WEB,UiSwitch.toggle(UiSurface.NATIVE)); assertTrue(RemoteHost("h","1.2.3.4").valid()); assertTrue(BackgroundKill.suspected(0,999_999)) }
}
