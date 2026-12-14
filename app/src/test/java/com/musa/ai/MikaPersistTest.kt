package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class MikaPersistTest {
 @Test fun roundTrip(){ val s=MikaDshState(3,false,123456L,"بيت | أ","192.168.1.5",UiSurface.WEB,IconStyle.OUTLINE,true,"يعمل","telegram")
  assertEquals(s,MikaDshCodec.decode(MikaDshCodec.encode(s))) }
 @Test fun defaultsOnCorrupt(){ assertEquals(MikaDshState(),MikaDshCodec.decode(null))
  assertEquals(MikaDshState(),MikaDshCodec.decode(""))
  val d=MikaDshCodec.decode("x|?|y|!!|!!|NOPE|NOPE|?|!!|!!")
  assertEquals(0,d.skillSuccesses); assertEquals(UiSurface.NATIVE,d.surface)
  assertEquals(IconStyle.GLASS,d.iconStyle); assertEquals(MessageChannels.all.first(),d.channel) }
 @Test fun negativesClamped(){ val d=MikaDshCodec.decode("-5|0|-9||||||")
  assertEquals(0,d.skillSuccesses); assertFalse(d.scheduledEnabled); assertEquals(0L,d.scheduledLastRunMs) }
 @Test fun derivedCores(){ val s=MikaDshState(skillSuccesses=3,scheduledEnabled=false,capsuleVisible=true)
  assertTrue(s.skill().trusted()); assertFalse(s.scheduled().due(0L,Long.MAX_VALUE/2)); assertTrue(s.capsule().visible) }
 @Test fun approvalNotInCodec(){ // no approval field exists to restore
  assertFalse(MikaDshCodec.encode(MikaDshState(channel="whatsapp")).contains("approved")) }
}
