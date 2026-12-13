package com.musa.ai
/** Gemini 112 audit catalog + guards. Status honest: DONE/PARTIAL/MISSING. */
enum class F112Status { DONE, PARTIAL, MISSING }
data class F112(val id:Int,val group:String,val title:String,val status:F112Status,val evidence:String)
object All112 {
 val items: List<F112> = buildList {
  fun g(range:IntRange,group:String,status:F112Status,ev:String){ for(i in range) add(F112(i,group,"feature-$i",status,ev)) }
  g(1..10,"CI/Linux/perf",F112Status.PARTIAL,"build green 292; emulator tap fails")
  g(11..24,"LiquidGlass/chat",F112Status.PARTIAL,"BlueprintGlass liquid; screenshots approved")
  g(25..36,"buttons/a11y",F112Status.PARTIAL,"48dp+testTags+double guard; UI tests partial")
  g(37..48,"agent",F112Status.PARTIAL,"loop+tiers; evidence gate added here")
  g(49..57,"OCR",F112Status.PARTIAL,"70% gate; device proof pending")
  g(58..65,"voice",F112Status.PARTIAL,"VoiceScreen+router; barge-in missing")
  g(66..75,"models",F112Status.PARTIAL,"catalog+cloud free; model guard added here")
  g(76..82,"debate",F112Status.PARTIAL,"in-app debate; budget 18")
  g(83..90,"live window",F112Status.PARTIAL,"PiP/minimise; true stream pending")
  g(91..98,"memory/Room",F112Status.PARTIAL,"history/memory; export partial")
  g(99..105,"tools/MCP",F112Status.PARTIAL,"plugins; MCP allowlist partial")
  g(106..112,"settings/security/tests",F112Status.PARTIAL,"licenses assets; keystore partial")
 }
}
object ModelGuard {
 fun check(cloudEnabled:Boolean,hasCloudKey:Boolean,downloadedIds:Set<String>,selectedId:String):String? = when {
  cloudEnabled && !hasCloudKey -> "فعّل السحابة بمفتاح Gemini من الإعدادات، أو نزّل نموذجًا محليًا."
  !cloudEnabled && selectedId !in downloadedIds -> "النموذج المختار غير منزّل. نزّله من شاشة النماذج أو فعّل السحابة."
  else -> null
 }
}
object AnswerContract {
 const val SYSTEM = "أجب بوضوح وباختصار: الخلاصة أولًا، ثم الخطوات مرقمة، ثم النتيجة. لا تدّعِ نجاح مهمة دون دليل."
 fun clean(raw:String):String = raw.trim().replace(Regex("\n{3,}"),"\n\n")
 fun isClear(text:String):Boolean = text.isNotBlank() && text.length>=2
}
object AgentEvidence {
 fun verdict(claimedSuccess:Boolean,evidence:String?):Boolean = !claimedSuccess || !evidence.isNullOrBlank()
 fun label(claimedSuccess:Boolean,evidence:String?):String =
  if(verdict(claimedSuccess,evidence)) "تم بدليل" else "غير مؤكد — لا يوجد دليل"
}
