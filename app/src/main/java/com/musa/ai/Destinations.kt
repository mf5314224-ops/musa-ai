package com.musa.ai
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
/** Batch E: organized 4 destinations (Gemini). Sub-screens map into them, none lost. */
enum class Destination(val label:String){ CHAT("المحادثة"), HISTORY("السجل"), TASKS("المهام والإثبات"), SETTINGS("الإعدادات") }
object DestinationMap {
 fun of(screen:String):Destination = when(screen){
  "memory","history"->Destination.HISTORY
  "agents","dashboard","debate","liveWindow","linux","plugins"->Destination.TASKS
  "settings","download"->Destination.SETTINGS
  else->Destination.CHAT }
 val settingsRows=listOf("مفتاح Gemini API","اختيار النموذج الجاهز","إذن إمكانية الوصول","مسح السجل")
}
@Composable fun DestinationBar(current:Destination,onSelect:(Destination)->Unit){
 NavigationBar(Modifier.fillMaxWidth()){
  Destination.values().forEach{ d->
   NavigationBarItem(selected=d==current,onClick={onSelect(d)},
    icon={ Text(when(d){Destination.CHAT->"💬";Destination.HISTORY->"🕘";Destination.TASKS->"✅";Destination.SETTINGS->"⚙️"}) },
    label={Text(d.label)},modifier=Modifier.heightIn(min=48.dp))
  }
 }
}
