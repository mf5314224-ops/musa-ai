package com.musa.ai
/** All112 batch B: pure, testable cores for missing features. No fake success. */
object McpAllowlist {
    private val readOnly = setOf("read_file","list_directory","search_files","fetch","read_screen")
    fun allowed(tool:String, approved:Boolean):Boolean =
        tool in readOnly || approved
    fun timeoutMs(tool:String):Long = if (tool in readOnly) 15_000 else 60_000
}
object Exporter {
    fun markdown(title:String, lines:List<Pair<String,String>>):String =
        "# $title\n\n" + lines.joinToString("\n\n") { "**${it.first}:** ${it.second}" }
    fun jsonEscape(s:String):String = s.replace("\\","\\\\").replace("\"","\\\"")
        .replace("\n","\\n").replace("\r","\\r").replace("\t","\\t")
    fun json(title:String, lines:List<Pair<String,String>>):String =
        "{\"title\":\"${jsonEscape(title)}\",\"items\":[" +
        lines.joinToString(",") { "{\"role\":\"${jsonEscape(it.first)}\",\"text\":\"${jsonEscape(it.second)}\"}" } + "]}"
}
object DebateBudget {
    const val MAX_ROUNDS = 2
    fun canStart(round:Int, callsUsed:Int, budget:Int=18):Boolean =
        round in 1..MAX_ROUNDS && callsUsed < budget
}
enum class VoiceState { IDLE, LISTENING, SPEAKING, BARGE_IN }
object VoiceBargeIn {
    fun next(state:VoiceState, userSpoke:Boolean, ttsDone:Boolean):VoiceState = when {
        state==VoiceState.SPEAKING && userSpoke -> VoiceState.BARGE_IN
        state==VoiceState.BARGE_IN -> VoiceState.LISTENING
        state==VoiceState.SPEAKING && ttsDone -> VoiceState.IDLE
        else -> state
    }
    /** Barge-in must stop TTS immediately. */
    fun stopTts(next:VoiceState):Boolean = next==VoiceState.BARGE_IN
}
object PipStreamState {
    /** Honest: true video stream only when Shizuku/virtual display proven. */
    fun label(shizukuReady:Boolean, virtualDisplay:Boolean):String =
        if (shizukuReady && virtualDisplay) "بث حي" else "لقطات قريبة من الحية — البث الكامل يحتاج Shizuku"
}
object ToolAudit {
    fun line(tool:String, ok:Boolean, ms:Long):String =
        "${System.currentTimeMillis()} $tool ok=$ok ms=$ms"
    fun shellAllowed(cmd:String):Boolean =
        cmd.isNotBlank() && !cmd.contains("rm -rf") && !cmd.contains("mkfs") && !cmd.contains(":(){")
}
