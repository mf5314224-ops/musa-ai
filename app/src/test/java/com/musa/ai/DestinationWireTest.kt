package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class DestinationWireTest {
 @Test fun four(){ assertEquals(4,Destination.values().size) }
 @Test fun map(){ assertEquals(Destination.TASKS,DestinationMap.of("agents")); assertEquals(Destination.SETTINGS,DestinationMap.of("settings")) }
}
