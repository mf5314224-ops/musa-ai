package com.musa.ai
/** All112 batch C wiring helpers. Pure + testable, no fake success. */
object McpGate {
    fun decide(tool:String, pluginEnabled:Boolean, approved:Boolean):String = when {
        !pluginEnabled -> "الإضافة غير مفعّلة"
        McpAllowlist.allowed(tool, approved) -> "مسموح — مهلة ${McpAllowlist.timeoutMs(tool)/1000} ثانية"
        else -> "يحتاج موافقتك قبل التنفيذ"
    }
    fun policyAr():String =
        "أدوات MCP للقراءة فقط تعمل تلقائيًا (read_file, list_directory, search_files, fetch, read_screen). " +
        "أي أداة تغيّر شيئًا تحتاج موافقتك، ولكل أداة مهلة قصوى."
}
object ExportShare {
    fun markdown(messages:List<Pair<String,String>>):String =
        Exporter.markdown("محادثة موسى AI", messages)
    fun json(messages:List<Pair<String,String>>):String =
        Exporter.json("محادثة موسى AI", messages)
}
object DebateBudgetLabel {
    /** Owner order: debate is continuous; budget is cloud calls per run, never a round cap. */
    fun label(callsUsed:Int, budget:Int=18):String {
        val left=(budget-callsUsed).coerceAtLeast(0)
        return if (DebateBudget.canStart(1,callsUsed,budget))
            "ميزانية طلبات السحابة: متبقي $left من $budget في هذا التشغيل"
        else "ميزانية طلبات السحابة انتهت في هذا التشغيل ($callsUsed/$budget)"
    }
}
object BargeInLabel {
    fun hint(speaking:Boolean, active:Boolean):String = when {
        speaking -> "موسى يتحدث — اضغط الميكروفون للمقاطعة والتحدث"
        active -> "اضغط الميكروفون مرة أخرى للإيقاف"
        else -> "اضغط الميكروفون وابدأ الكلام"
    }
}
