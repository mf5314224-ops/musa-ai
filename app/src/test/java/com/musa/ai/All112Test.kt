package com.musa.ai
import org.junit.Assert.*
import org.junit.Test
class All112Test {
 @Test fun catalog112(){ assertEquals(112,All112.items.size); assertEquals((1..112).toList(),All112.items.map{it.id}) }
 @Test fun modelGuard(){ assertNotNull(ModelGuard.check(false,false,emptySet(),"qwen")); assertNull(ModelGuard.check(false,false,setOf("qwen"),"qwen")); assertNotNull(ModelGuard.check(true,false,emptySet(),"qwen")) }
 @Test fun answer(){ assertEquals("أ\n\nب",AnswerContract.clean(" أ\n\n\nب ")); assertTrue(AnswerContract.isClear("تمام")) }
 @Test fun evidence(){ assertFalse(AgentEvidence.verdict(true,null)); assertTrue(AgentEvidence.verdict(true,"screenshot")) }
}
