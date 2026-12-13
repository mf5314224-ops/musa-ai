package com.musa.ai
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Gemini full, next batch: live MCP transport, export file-save, Keystore keys.
 *  No fake success: every path returns a real Result / honest Arabic error. */

/** Pure JSON-RPC 2.0 for MCP (tools/call, initialize). Testable without network. */
object McpRpc {
    fun request(id: Int, method: String, params: JSONObject): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method)
            .put("params", params).toString()
    fun toolsCall(id: Int, tool: String, arguments: JSONObject): String =
        request(id, "tools/call", JSONObject().put("name", tool).put("arguments", arguments))
    /** Returns result JSON text, or throws with the server's own error message. */
    fun parseResult(body: String): String {
        val root = JSONObject(body)
        root.optJSONObject("error")?.let {
            throw IllegalStateException("MCP error ${it.optInt("code")}: ${it.optString("message")}")
        }
        val result = root.optJSONObject("result")
            ?: throw IllegalStateException("MCP: رد بلا result")
        if (result.optBoolean("isError")) {
            val text = result.optJSONArray("content")?.optJSONObject(0)?.optString("text")
            throw IllegalStateException("MCP tool error: ${text ?: "غير معروف"}")
        }
        return result.toString()
    }
    /** HTTPS only, except loopback for a local MCP server. Cleartext elsewhere refused. */
    fun urlAllowed(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        return u.protocol == "https" ||
            (u.protocol == "http" && u.host in setOf("127.0.0.1", "localhost", "::1"))
    }
}

/** Live MCP client over HTTP POST (Streamable HTTP transport, JSON response). */
class McpHttpClient(private val endpoint: String) {
    private var nextId = 1
    suspend fun call(tool: String, arguments: JSONObject, approved: Boolean): Result<String> {
        if (!McpAllowlist.allowed(tool, approved))
            return Result.failure(SecurityException("أداة MCP غير معتمدة: $tool — تحتاج موافقتك"))
        if (!McpRpc.urlAllowed(endpoint))
            return Result.failure(SecurityException("رابط MCP غير آمن (HTTPS فقط): $endpoint"))
        return withContext(Dispatchers.IO) { runCatching {
            val body = McpRpc.toolsCall(nextId++, tool, arguments)
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = McpAllowlist.timeoutMs(tool).toInt()
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json, text/event-stream")
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (conn.responseCode !in 200..299)
                    throw IllegalStateException("MCP HTTP ${conn.responseCode}: ${text.take(200)}")
                // Streamable HTTP may answer as SSE: take the last data: line.
                val payload = text.lineSequence().filter { it.startsWith("data:") }
                    .lastOrNull()?.removePrefix("data:")?.trim() ?: text
                McpRpc.parseResult(payload)
            } finally { conn.disconnect() }
        } }
    }
}

/** Export to a real file via Storage Access Framework (user picks location). */
object ExportSave {
    fun fileName(kind: String, stamp: Long): String =
        "musa-chat-$stamp." + if (kind == "json") "json" else "md"
    fun mime(kind: String): String = if (kind == "json") "application/json" else "text/markdown"
    /** Launch with ActivityResultContracts.CreateDocument(mime) or startActivityForResult. */
    fun createDocumentIntent(kind: String, stamp: Long): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime(kind)
            putExtra(Intent.EXTRA_TITLE, fileName(kind, stamp))
        }
    fun write(resolver: ContentResolver, uri: Uri, content: String): Result<Int> = runCatching {
        val out = resolver.openOutputStream(uri, "wt")
            ?: throw IllegalStateException("تعذّر فتح ملف التصدير للكتابة")
        out.use { OutputStreamWriter(it, Charsets.UTF_8).use { w -> w.write(content) } }
        content.toByteArray(Charsets.UTF_8).size
    }
}

/** API keys encrypted with an AndroidKeyStore AES-256-GCM key (never leaves device).
 *  Stored value format: base64(iv):base64(ciphertext). Plaintext prefs migrated once. */
object SecureKeyStore {
    private const val ALIAS = "musa_api_keys"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }
    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$iv:$ct"
    }
    fun decrypt(stored: String): String? = runCatching {
        val (ivB64, ctB64) = stored.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(),
            GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    /** Keys that must never sit in plaintext prefs. */
    val SECRET_KEYS = listOf("gemini_key", "hf_token", "openrouter_key", "groq_key")
    /** Pure migration plan: which plaintext keys move to `<key>_enc`. Testable. */
    fun migrationPlan(present: Set<String>): List<Pair<String, String>> =
        SECRET_KEYS.filter { it in present }.map { it to "${it}_enc" }

    /** Migrate plaintext secrets in musa_ai_prefs to Keystore-encrypted values.
     *  Returns migrated key names. Plaintext removed only after encrypt succeeds. */
    fun migrate(context: Context): List<String> {
        val prefs = context.getSharedPreferences("musa_ai_prefs", Context.MODE_PRIVATE)
        val done = mutableListOf<String>()
        for ((plainKey, encKey) in migrationPlan(prefs.all.keys)) {
            val value = prefs.getString(plainKey, "") ?: ""
            if (value.isBlank()) continue
            val enc = runCatching { encrypt(value) }.getOrNull() ?: continue
            prefs.edit().putString(encKey, enc).remove(plainKey).apply()
            done += plainKey
        }
        return done
    }
    /** Read a secret: encrypted first, legacy plaintext only as pre-migration fallback. */
    fun read(context: Context, keyName: String): String {
        val prefs = context.getSharedPreferences("musa_ai_prefs", Context.MODE_PRIVATE)
        prefs.getString("${keyName}_enc", null)?.let { decrypt(it)?.let { v -> return v } }
        return prefs.getString(keyName, "") ?: ""
    }
    fun write(context: Context, keyName: String, value: String) {
        val prefs = context.getSharedPreferences("musa_ai_prefs", Context.MODE_PRIVATE)
        if (value.isBlank()) prefs.edit().remove("${keyName}_enc").remove(keyName).apply()
        else prefs.edit().putString("${keyName}_enc", encrypt(value)).remove(keyName).apply()
    }
}
