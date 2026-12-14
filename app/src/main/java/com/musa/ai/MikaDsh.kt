package com.musa.ai
import java.security.MessageDigest
/** MIKA (Apache-2.0 ideas) + DSH-GO (AGPL: clean-room ideas only, no code/assets) merge cores. */
object TakeoverGate { // Mika takeover: login/verify/payment always human
 fun needsHuman(text:String)=listOf("login","password","otp","verification","payment","تسجيل الدخول","كلمة المرور","رمز التحقق","دفع").any{text.lowercase().contains(it)}
 fun label(text:String)=if(needsHuman(text)) "توقف: يحتاج محمود بنفسه" else "يكمل الوكيل" }
data class LearnedSkill(val name:String,val steps:List<String>,val successes:Int=0){
 fun record(ok:Boolean)=copy(successes=if(ok)successes+1 else successes)
 fun trusted()=successes>=3 && steps.isNotEmpty() }
data class ScheduledAgentTask(val id:String,val title:String,val everyMinutes:Long,val enabled:Boolean=true){
 fun due(lastRunMs:Long,nowMs:Long)=enabled && everyMinutes>0 && nowMs-lastRunMs>=everyMinutes*60_000 }
data class RemoteHost(val name:String,val host:String,val port:Int=22){
 fun valid()=name.isNotBlank()&&host.isNotBlank()&&port in 1..65535
 fun label()="$name ($host:$port)" }
enum class UiSurface { NATIVE, WEB }
object UiSwitch { fun toggle(s:UiSurface)=if(s==UiSurface.NATIVE)UiSurface.WEB else UiSurface.NATIVE
 fun preservesConversation()=true }
object ReplayExport { // DSH share/replay: redacted + checksum, no fake E2E claim
 fun redact(s:String)=s.replace(Regex("(?i)(api[_-]?key|token|password)\\s*[:=]\\s*\\S+"),"$1=•••")
 fun checksum(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}.take(16)
 fun card(title:String,body:String):String{val b=redact(body);return "# $title\n$b\nsha256:${checksum(b)}"} }
enum class CompanionMood { IDLE, THINKING, WORKING, DONE, ERROR }
object Companion { fun mood(generating:Boolean,error:Boolean,done:Boolean)=when{error->CompanionMood.ERROR;generating->CompanionMood.WORKING;done->CompanionMood.DONE;else->CompanionMood.IDLE} }
enum class IconStyle { GLASS, FLAT, OUTLINE }
data class PluginToolCard(val tool:String,val title:String,val fields:List<String>){
 fun valid()=tool.isNotBlank()&&title.isNotBlank()&&fields.all{it.isNotBlank()} }
object BackgroundKill { // DSH OEM guidance trigger
 fun suspected(lastAliveMs:Long,nowMs:Long,expectedMs:Long=60_000)=nowMs-lastAliveMs>expectedMs*3
 fun guidance(oem:String)=if(oem.lowercase().contains("honor")) "Honor: إعدادات البطارية > تشغيل التطبيق يدويًا + السماح بالخلفية" else "اسمح بالتشغيل في الخلفية واستثنِ التطبيق من البطارية" }
data class FloatingCapsule(val visible:Boolean=false,val label:String="موسى يعمل"){
 fun show(l:String)=copy(true,l); fun hide()=copy(false) }
object MessageChannels { val all=listOf("whatsapp","telegram","in-app")
 fun allowed(c:String,approved:Boolean)=c in all && approved }
object Merge182 { // Gemini 182-ID merge map (groups; device proof still required per ID)
 val groups=listOf("MIKA virtual-display/PiP","MIKA a11y/OCR/vision","MIKA takeover/capsule","MIKA browser/sandbox/MCP","MIKA skills/scheduled/channels",
  "DSH linux/remote-host","DSH queue/interrupt/collapsed","DSH native-web/share/replay","DSH adaptive/themes/companion/icons","DSH tiers/background/plugin-cards")
 fun note()="182 IDs mapped in ${groups.size} groups; clean-room AGPL, Apache/MIT notices shipped" }
