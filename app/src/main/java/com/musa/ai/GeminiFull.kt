package com.musa.ai
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
/** Gemini full-restructure rules, adapted to the real repo toolchain
 * (AGP 8.11.1 / Kotlin 2.4.0 / JDK 21 / Gradle 8.13 — Gemini's proposed
 * downgrades would break LiteRT-LM metadata and are NOT applied).
 * Pure logic only: no Android imports, unit-testable, zero dead buttons. */
object GeminiDesign {
    const val CANVAS = 0xFF050A14L; const val GLASS1 = 0xA3131E30L
    const val GLASS2 = 0xC2162134L; const val GLASS3 = 0xD61A263DL
    const val ACCENT = 0xFF00E8FFL; const val TEXT = 0xFFF1F5F9L
    const val TEXT2 = 0xFF94A3B8L; const val SUCCESS = 0xFF10B981L
    const val WARNING = 0xFFFBBF24L; const val ERROR = 0xFFFB7185L
    const val MIN_TOUCH_DP = 48; const val GRID_DP = 4
    const val CARD_RADIUS_DP = 16; const val BUBBLE_RADIUS_DP = 20
    const val SHEET_RADIUS_DP = 20; const val CHIP_RADIUS_DP = 12
    fun blurAllowed(api: Int, userEnabled: Boolean, reducedMotion: Boolean) =
        api >= 31 && userEnabled && !reducedMotion
    fun pressScale(reducedMotion: Boolean, primary: Boolean) =
        if (reducedMotion) 1f else if (primary) 0.97f else 0.92f
    private fun lum(argb: Long): Double {
        fun ch(v: Long): Double { val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch((argb shr 16) and 0xFF) +
               0.7152 * ch((argb shr 8) and 0xFF) + 0.0722 * ch(argb and 0xFF)
    }
    fun contrast(a: Long, b: Long): Double {
        val (hi, lo) = max(lum(a), lum(b)) to min(lum(a), lum(b))
        return (hi + 0.05) / (lo + 0.05)
    }
    fun wcagAa(fg: Long, bg: Long) = contrast(fg, bg) >= 4.5
}
object GeminiArabic {
    fun norm(s: String): String = s.trim().lowercase()
        .replace(Regex("[\\u064B-\\u0652\\u0640]"), "")
        .replace('أ','ا').replace('إ','ا').replace('آ','ا')
        .replace('ة','ه').replace('ى','ي').replace('ؤ','و').replace('ئ','ي')
    fun matches(query: String, text: String) =
        query.isBlank() || norm(text).contains(norm(query).removePrefix("ال"))
}
data class OcrBox(val text: String, val confidence: Int,
                  val left: Int, val top: Int, val right: Int, val bottom: Int)
object GeminiOcr {
    const val MIN_CONFIDENCE = 70
    /** F052/F056: reject <70% and tied-ambiguous matches, never blind-tap. */
    fun uniqueMatch(boxes: List<OcrBox>, query: String): Result<OcrBox> {
        val q = GeminiArabic.norm(query)
        if (q.isBlank()) return Result.failure(IllegalArgumentException("استعلام فارغ"))
        val c = boxes.filter { it.confidence >= MIN_CONFIDENCE &&
            (GeminiArabic.norm(it.text).contains(q) || q.contains(GeminiArabic.norm(it.text))) }
            .sortedByDescending { it.confidence }
        if (c.isEmpty()) return Result.failure(
            IllegalStateException("لا مطابقة OCR بثقة >=70%"))
        if (c.size >= 2 && c[0].confidence == c[1].confidence) return Result.failure(
            IllegalStateException("مطابقة OCR غامضة بنفس الثقة"))
        return Result.success(c[0])
    }
}
object GeminiAgent {
    val tools5 = listOf("read_screen","open_app","tap_element","input_text","navigate_system")
    const val MAX_STEPS = 10; const val TIMEOUT_MS = 45_000L
    fun verified(before: String, after: String, evidence: String?) =
        before.isNotBlank() && before != after && !evidence.isNullOrBlank()
    fun claim(tool: String, before: String, after: String, evidence: String?) =
        if (verified(before, after, evidence)) "تم: $tool — الدليل: $evidence"
        else "لم يثبت التنفيذ: $tool — لا ادعاء نجاح بدون دليل"
    /** F045: mutating actions need explicit user approval token. */
    fun mayMutate(mutating: Boolean, approved: Boolean) = !mutating || approved
}
object GeminiSecurity {
    fun mask(secret: String) =
        if (secret.length <= 4) "••••" else "••••" + secret.takeLast(4)
    fun redact(s: String) = s
        .replace(Regex("(?i)(api[_-]?key|token|password)\\s*[:=]\\s*\\S+"), "$1=•••")
        .replace(Regex("sk-[A-Za-z0-9_-]{8,}"), "sk-•••")
    val forbiddenDeps = listOf("com.google.dagger:hilt",
        "com.squareup.retrofit2", "androidx.datastore")
}
object GeminiAnswer {
    const val SYSTEM = "أجب بوضوح: الخلاصة، ما تم، الدليل، الخطوة التالية. " +
        "لا تدّعِ نجاحًا بدون دليل."
    fun noModelMessage(downloaded: Boolean, hasCloudKey: Boolean): String? =
        if (downloaded || hasCloudKey) null
        else "لا يوجد نموذج محمّل ولا مفتاح سحابي. حمّل نموذجًا أو أضف مفتاحًا من الإعدادات."
}
object GeminiStream {
    const val COALESCE_MS = 40L
    fun shouldFlush(lastMs: Long, nowMs: Long, finished: Boolean) =
        finished || nowMs - lastMs >= COALESCE_MS
}
object GeminiDebate {
    const val MAX_ROUNDS = 2; const val MAX_CALLS = 18
    fun withinBudget(rounds: Int, calls: Int) =
        rounds in 0..MAX_ROUNDS && calls in 0..MAX_CALLS
}
object GeminiExport {
    fun name(ext: String, ts: Long) = "musa-chat-$ts." + ext.lowercase()
    fun mime(ext: String) = when (ext.lowercase()) {
        "md" -> "text/markdown"; "json" -> "application/json"; else -> "text/plain" }
    fun safeAttachment(name: String, sizeBytes: Long, maxBytes: Long = 10_000_000L) =
        sizeBytes in 1..maxBytes && !name.contains("..") &&
        name.substringAfterLast('.', "").lowercase() in
            setOf("txt","md","json","pdf","png","jpg","jpeg")
}
object GeminiVoice {
    /** F058-65 speaker routing decision (actual AudioManager call in VoiceScreen). */
    fun route(useSpeaker: Boolean, hasHeadset: Boolean) = when {
        useSpeaker -> "speaker"; hasHeadset -> "headset"; else -> "earpiece" }
    fun bargeInNotice(canRestart: Boolean) =
        if (canRestart) "سمعتك، بسمعك دلوقتي" else "توقفت، اضغط الميكروفون للمتابعة"
}
object GeminiMcp {
    val allowlist = setOf("read_file","list_directory","search_files")
    fun status(tool: String, allowed: Boolean, liveTransport: Boolean) = when {
        tool !in allowlist || !allowed -> "مرفوض: خارج القائمة المسموحة"
        !liveTransport -> "غير موصول: لا نقل MCP حي بعد"
        else -> "جاهز" }
}
object GeminiAcceptance {
    /** F112 final gate: every item must be true, no partial pass. */
    fun go(ciGreen: Boolean, unitTests: Boolean, emulator: Boolean,
           deviceProof: Boolean, noDeadButtons: Boolean, wcag: Boolean) =
        ciGreen && unitTests && emulator && deviceProof && noDeadButtons && wcag
    val groups = listOf("F001-F010 CI/أداء","F011-F024 زجاج/محادثة",
        "F025-F036 أزرار/وصول","F037-F048 وكيل/ReAct","F049-F057 إدراك/OCR",
        "F058-F065 صوت","F066-F075 نماذج","F076-F082 مناظرة",
        "F083-F090 نافذة حية","F091-F098 ذاكرة/Room","F099-F105 أدوات/MCP",
        "F106-F112 إعدادات/أمان/قبول")
    val featureCount = 112
}
