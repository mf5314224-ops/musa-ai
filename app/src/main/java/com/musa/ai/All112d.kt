package com.musa.ai
/** All112 batch D: remaining pure cores, honest labels, no fake success. */
object ArabicNormalize {
    fun norm(s:String):String = s.trim().lowercase()
        .replace(Regex("[\\u064B-\\u0652\\u0640]"),"")
        .replace('أ','ا').replace('إ','ا').replace('آ','ا')
        .replace('ة','ه').replace('ى','ي').replace('ؤ','و').replace('ئ','ي')
    fun matches(query:String,text:String):Boolean =
        query.isBlank() || norm(text).contains(norm(query).removePrefix("ال"))
}
object AgentTools5 {
    val tools = listOf("read_screen","open_app","tap_element","input_text","navigate_system")
    fun verified(beforeHash:String,afterHash:String,evidence:String?):Boolean =
        beforeHash.isNotBlank() && beforeHash!=afterHash && !evidence.isNullOrBlank()
    fun label(tool:String,beforeHash:String,afterHash:String,evidence:String?):String =
        if (tool in tools && verified(beforeHash,afterHash,evidence)) "تم بدليل: $tool"
        else "غير مؤكد — لا يوجد دليل تغيّر الشاشة"
}
object SecurityNote {
    fun ar():String = "مفاتيح API محفوظة على جهازك فقط ولا تُرسل إلا لمزود الخدمة. لا تشاركها مع أحد."
    fun mask(key:String):String = if (key.length<=4) "••••" else "••••"+key.takeLast(4)
}
object ExportFile {
    fun name(ext:String,ts:Long):String = "musa-chat-$ts."+if(ext=="json")"json" else "md"
    fun mime(ext:String):String = if(ext=="json")"application/json" else "text/markdown"
}
object McpClientPlan {
    /** Honest: no live MCP transport wired yet; gate decides before any call. */
    fun status(tool:String,pluginEnabled:Boolean,approved:Boolean):String =
        McpGate.decide(tool,pluginEnabled,approved)+" — النقل الحي MCP غير موصول بعد"
}
object VoiceRestart {
    fun afterBargeIn(hasPermission:Boolean):String =
        if(hasPermission)"قاطعت موسى — اتكلم دلوقتي، بسمعك." else "قاطعت موسى — اسمح بالميكروفون عشان أكمل سماعك."
}
