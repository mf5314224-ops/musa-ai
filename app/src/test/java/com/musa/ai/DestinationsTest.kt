package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class DestinationsTest{
 @Test fun four(){assertEquals(4,Destination.values().size)}
 @Test fun map(){assertEquals(Destination.TASKS,DestinationMap.of("agents"));assertEquals(Destination.SETTINGS,DestinationMap.of("settings"));assertEquals(Destination.CHAT,DestinationMap.of("chat"))}
 @Test fun rows(){assertEquals(4,DestinationMap.settingsRows.size)}
}
