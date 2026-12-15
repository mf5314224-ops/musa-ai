package com.musa.ai.ui.settings

import android.content.Context
import android.net.Uri
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.home.AgentCouncilMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class AgentCouncilSnapshot(
    val messages: List<AgentCouncilMessage>,
    val sourceLabel: String,
    val errorMessage: String? = null
)

interface AgentCouncilRepository {
    suspend fun loadMessages(): AgentCouncilSnapshot
    suspend fun attachChatFileUri(uriString: String, displayName: String?): AgentCouncilSnapshot
    suspend fun postUserMessage(senderName: String, text: String): AgentCouncilSnapshot
}

/**
 * محلّل خفيف بـ Kotlin صرف (يعمل على الجهاز واختبارات JVM بدون org.json أو مكتبات خارجية)
 * يدعم أسطر JSONL، ومصفوفات JSON البسيطة، وأسطر الدردشة النصية [الوقت] الاسم: الرسالة.
 */
object AgentCouncilParser {

    private val secretPatterns: List<Regex> = listOf(
        Regex("""(?i)bearer\s+[A-Za-z0-9._\-]{12,}"""),
        Regex("""AIza[0-9A-Za-z_\-]{20,}"""),
        Regex("""sk-[A-Za-z0-9_\-]{16,}"""),
        Regex("""ghp_[A-Za-z0-9]{20,}"""),
        Regex("""(?i)(password|passwd|secret|auth_key)\s*[:=]\s*\S+""")
    )

    private val bracketedLineRegex =
        Regex("""^\[([^\]]{1,24})\]\s*([^:]{1,40})\s*:\s*(.+)$""")
    private val simpleColonLineRegex =
        Regex("""^([^:]{1,40})\s*:\s*(.+)$""")

    fun redactSecrets(input: String): String {
        var sanitized = input
        for (pattern in secretPatterns) {
            sanitized = sanitized.replace(pattern, "[مخفي للأمان]")
        }
        return sanitized
            .replace("\u0627\u0644\u062d\u0627\u0636\u0646\u0629", "")
            .replace("\u062d\u0627\u0636\u0646\u0629", "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
    }

    fun parseRawContent(rawText: String, maxMessages: Int = 200): List<AgentCouncilMessage> {
        if (rawText.isBlank()) return emptyList()

        val normalizedLines = rawText
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "[" && it != "]" }
            .toList()

        val parsed = mutableListOf<AgentCouncilMessage>()
        normalizedLines.forEachIndexed { index, rawLine ->
            val line = rawLine.removeSuffix(",").trim()
            val message = if (line.startsWith("{") && line.endsWith("}")) {
                parseJsonObjectLine(line, index)
            } else {
                parsePlainTextLine(line, index)
            }
            if (message != null && message.content.isNotBlank()) {
                parsed += message
            }
        }
        return if (parsed.size > maxMessages) parsed.takeLast(maxMessages) else parsed
    }

    private fun parseJsonObjectLine(line: String, index: Int): AgentCouncilMessage? {
        val sender = extractJsonString(line, listOf("sender", "agent", "from", "author", "name"))
            ?: "وكيل"
        val role = extractJsonString(line, listOf("role", "channel", "tag")).orEmpty()
        val body = extractJsonString(line, listOf("text", "message", "content", "body"))
            ?: return null
        val time = extractJsonString(line, listOf("time", "timestamp", "created_at", "at"))
            ?: "الآن"
        val id = extractJsonString(line, listOf("id")) ?: "council-$index"
        val cleanSender = redactSecrets(sender).ifBlank { "وكيل" }
        val isUser = cleanSender == SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL ||
            cleanSender.equals("user", ignoreCase = true) ||
            role.equals("user", ignoreCase = true)

        return AgentCouncilMessage(
            id = id,
            senderName = if (isUser) SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL else cleanSender,
            senderRole = redactSecrets(role),
            content = redactSecrets(body),
            timeLabel = time.take(24),
            isFromUser = isUser
        )
    }

    private fun parsePlainTextLine(line: String, index: Int): AgentCouncilMessage? {
        val bracketMatch = bracketedLineRegex.matchEntire(line)
        if (bracketMatch != null) {
            val time = bracketMatch.groupValues[1].trim()
            val sender = redactSecrets(bracketMatch.groupValues[2].trim()).ifBlank { "وكيل" }
            val body = redactSecrets(bracketMatch.groupValues[3].trim())
            val isUser = sender == SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL
            return AgentCouncilMessage(
                id = "council-$index",
                senderName = sender,
                content = body,
                timeLabel = time,
                isFromUser = isUser
            )
        }

        val colonMatch = simpleColonLineRegex.matchEntire(line)
        if (colonMatch != null) {
            val sender = redactSecrets(colonMatch.groupValues[1].trim()).ifBlank { "وكيل" }
            val body = redactSecrets(colonMatch.groupValues[2].trim())
            val isUser = sender == SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL
            return AgentCouncilMessage(
                id = "council-$index",
                senderName = sender,
                content = body,
                timeLabel = "الآن",
                isFromUser = isUser
            )
        }

        return AgentCouncilMessage(
            id = "council-$index",
            senderName = "مجلس الوكلاء",
            content = redactSecrets(line),
            timeLabel = "الآن",
            isFromUser = false
        )
    }

    private fun extractJsonString(json: String, keys: List<String>): String? {
        for (key in keys) {
            val regex = Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""")
            val match = regex.find(json) ?: continue
            val unescaped = match.groupValues[1]
                .replace("\\n", "\n")
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
            if (unescaped.isNotBlank()) return unescaped
        }
        return null
    }

    fun formatAsJsonLine(message: AgentCouncilMessage): String {
        fun esc(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")

        return """{"id":"${esc(message.id)}","sender":"${esc(message.senderName)}","role":"${esc(message.senderRole)}","text":"${esc(message.content)}","time":"${esc(message.timeLabel)}"}"""
    }
}

/**
 * مخزن تجريبي للذاكرة للاختبارات الحتمية السريعة.
 */
class InMemoryAgentCouncilRepository(
    initialMessages: List<AgentCouncilMessage> = DefaultSampleCouncilMessages,
    private var sourceLabel: String = "دردشة الوكلاء على الهاتف"
) : AgentCouncilRepository {

    private val messages = initialMessages.toMutableList()
    var refreshCallCount: Int = 0
        private set

    override suspend fun loadMessages(): AgentCouncilSnapshot {
        refreshCallCount++
        return AgentCouncilSnapshot(
            messages = messages.toList(),
            sourceLabel = sourceLabel
        )
    }

    override suspend fun attachChatFileUri(uriString: String, displayName: String?): AgentCouncilSnapshot {
        sourceLabel = displayName?.ifBlank { null } ?: "ملف مختار من الهاتف"
        return loadMessages()
    }

    override suspend fun postUserMessage(senderName: String, text: String): AgentCouncilSnapshot {
        val clean = AgentCouncilParser.redactSecrets(text)
        if (clean.isNotBlank()) {
            messages += AgentCouncilMessage(
                id = "user-${UUID.randomUUID().toString().take(8)}",
                senderName = senderName.ifBlank { SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL },
                senderRole = "توجيه",
                content = clean,
                timeLabel = "الآن",
                isFromUser = true
            )
        }
        return AgentCouncilSnapshot(
            messages = messages.toList(),
            sourceLabel = sourceLabel
        )
    }
}

/**
 * قارئ فعلي لدردشة الوكلاء داخل الهاتف:
 * 1) يقرأ من ملف اختاره المستخدم (SAF URI) إن وُجد.
 * 2) أو يقرأ من مسار دردشة الوكلاء المحلي داخل ملفات التطبيق أو مجلد مشترك على الهاتف.
 * 3) أو يتحقق عند الطلب فقط من قناة محلية على الجهاز (127.0.0.1) بمهلة 1500ms بدون أي تشغيل خلفي.
 */
class DeviceAgentCouncilRepository(
    private val context: Context,
    private val candidateFiles: List<File> = defaultCandidateFiles(context),
    private val localLoopbackEndpoint: String? = null
) : AgentCouncilRepository {

    private val prefs =
        context.applicationContext.getSharedPreferences("musa_council_prefs", Context.MODE_PRIVATE)

    private val writableLocalFile: File
        get() = File(context.filesDir, "agent_council_chat.jsonl")

    override suspend fun loadMessages(): AgentCouncilSnapshot = withContext(Dispatchers.IO) {
        // 1) ملف اختاره المستخدم من الهاتف سابقًا
        val savedUri = prefs.getString("council_uri", null)
        val savedName = prefs.getString("council_uri_name", null)
        if (!savedUri.isNullOrBlank()) {
            val fromUri = readFromUri(savedUri)
            if (fromUri != null) {
                return@withContext AgentCouncilSnapshot(
                    messages = AgentCouncilParser.parseRawContent(fromUri),
                    sourceLabel = savedName ?: "ملف الدردشة على الهاتف"
                )
            }
            return@withContext AgentCouncilSnapshot(
                messages = emptyList(),
                sourceLabel = savedName ?: "ملف الدردشة على الهاتف",
                errorMessage = "تعذّر قراءة ملف المجلس المختار؛ اختره مرة أخرى."
            )
        }

        // 2) قناة محلية اختيارية على الجهاز (قراءة عند الطلب فقط بمهلة قصيرة)
        if (!localLoopbackEndpoint.isNullOrBlank()) {
            val fromLoopback = readFromLocalEndpoint(localLoopbackEndpoint)
            if (!fromLoopback.isNullOrBlank()) {
                return@withContext AgentCouncilSnapshot(
                    messages = AgentCouncilParser.parseRawContent(fromLoopback),
                    sourceLabel = "القناة المحلية على الهاتف"
                )
            }
        }

        // 3) البحث في الملفات المحلية الموجودة داخل الهاتف
        val existing = candidateFiles.firstOrNull { it.exists() && it.canRead() && it.length() > 0L }
        if (existing != null) {
            val raw = runCatching { existing.readText(Charsets.UTF_8) }.getOrDefault("")
            return@withContext AgentCouncilSnapshot(
                messages = AgentCouncilParser.parseRawContent(raw),
                sourceLabel = existing.name
            )
        }

        // 4) الملف المحلي الافتراضي داخل التطبيق
        if (writableLocalFile.exists() && writableLocalFile.length() > 0L) {
            val raw = runCatching { writableLocalFile.readText(Charsets.UTF_8) }.getOrDefault("")
            return@withContext AgentCouncilSnapshot(
                messages = AgentCouncilParser.parseRawContent(raw),
                sourceLabel = "دردشة الوكلاء على الهاتف"
            )
        }

        AgentCouncilSnapshot(
            messages = emptyList(),
            sourceLabel = "لم يُختر ملف مجلس بعد"
        )
    }

    override suspend fun attachChatFileUri(uriString: String, displayName: String?): AgentCouncilSnapshot =
        withContext(Dispatchers.IO) {
            prefs.edit()
                .putString("council_uri", uriString)
                .putString("council_uri_name", displayName ?: "ملف الدردشة")
                .apply()
            loadMessages()
        }

    override suspend fun postUserMessage(senderName: String, text: String): AgentCouncilSnapshot =
        withContext(Dispatchers.IO) {
            val clean = AgentCouncilParser.redactSecrets(text)
            if (clean.isBlank()) return@withContext loadMessages()

            val timeNow = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            val newMessage = AgentCouncilMessage(
                id = "u-${UUID.randomUUID().toString().take(8)}",
                senderName = senderName.ifBlank { SimpleArabicCopy.COUNCIL_USER_SENDER_LABEL },
                senderRole = "توجيه",
                content = clean,
                timeLabel = timeNow,
                isFromUser = true
            )

            val jsonLine = AgentCouncilParser.formatAsJsonLine(newMessage)
            val savedUri = prefs.getString("council_uri", null)
            val appendedToPicked = if (!savedUri.isNullOrBlank()) {
                runCatching {
                    context.contentResolver.openOutputStream(Uri.parse(savedUri), "wa")
                        ?.use { it.write("$jsonLine\n".toByteArray(Charsets.UTF_8)) }
                        ?: error("no output stream")
                    true
                }.getOrDefault(false)
            } else {
                false
            }
            if (!appendedToPicked) {
                runCatching {
                    writableLocalFile.parentFile?.mkdirs()
                    writableLocalFile.appendText("$jsonLine\n", Charsets.UTF_8)
                }
            }

            val current = loadMessages()
            val merged = if (current.messages.any { it.id == newMessage.id }) {
                current.messages
            } else {
                current.messages + newMessage
            }
            current.copy(
                messages = merged,
                errorMessage = if (appendedToPicked) {
                    current.errorMessage
                } else if (!savedUri.isNullOrBlank()) {
                    "حُفظ التوجيه داخل التطبيق فقط؛ ملف المجلس المختار للقراءة فقط ولم يصل للوكلاء."
                } else {
                    "حُفظ التوجيه داخل التطبيق فقط؛ اختر ملف المجلس أولًا لربطه بالوكلاء."
                }
            )
        }

    private fun readFromUri(uriString: String): String? {
        return runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
    }

    private fun readFromLocalEndpoint(endpoint: String): String? {
        return runCatching {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 1_500
                readTimeout = 1_500
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    companion object {
        fun defaultCandidateFiles(context: Context): List<File> = listOf(
            File(context.filesDir, "agent_council_chat.jsonl"),
            File(context.filesDir, "agents_chat.jsonl"),
            File(context.getExternalFilesDir(null), "agent_council_chat.jsonl"),
            File(context.getExternalFilesDir(null), "agents_chat.log")
        )
    }
}

val DefaultSampleCouncilMessages: List<AgentCouncilMessage> = listOf(
    AgentCouncilMessage(
        id = "c-1",
        senderName = "موسى",
        senderRole = "المنسّق",
        content = "تمت مراجعة مهام اليوم على الجهاز وكل الأذونات الأساسية جاهزة.",
        timeLabel = "10:12"
    ),
    AgentCouncilMessage(
        id = "c-2",
        senderName = "المساعد الصوتي",
        senderRole = "المتابعة",
        content = "تم تلخيص آخر ثلاث ملاحظات صوتية وحفظها في المكتبة للرجوع السريع.",
        timeLabel = "10:14"
    ),
    AgentCouncilMessage(
        id = "c-3",
        senderName = "حارس الأمان",
        senderRole = "المراجعة",
        content = "كل الخطوات الخارجية مقفولة بانتظار موافقة المستخدم قبل التنفيذ.",
        timeLabel = "10:15"
    )
)