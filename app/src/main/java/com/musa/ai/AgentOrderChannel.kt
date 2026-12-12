package com.musa.ai

import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * Shared file-channel order writer (Agents screen + voice routing).
 * Same format the phone-side dispatcher already consumes; "source"
 * records whether the order was typed or spoken. No token/key here.
 */
object AgentOrderChannel {

    val agentsDir: File
        get() = File(Environment.getExternalStorageDirectory(), "MusaAI/agents")

    fun writeOrder(
        target: String,
        council: Boolean,
        text: String,
        source: String = "typed"
    ): Boolean {
        if (text.isBlank()) return false
        return try {
            val ordersDir = File(agentsDir, "orders").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val id = "order-$stamp"
            val json = JSONObject()
                .put("id", id)
                .put("target", target)
                .put("mode", if (council) "council" else "direct")
                .put("text", text)
                .put("source", source)
                .put(
                    "created",
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                )
            val tmp = File(ordersDir, "$id.json.tmp")
            tmp.writeText(json.toString())
            tmp.renameTo(File(ordersDir, "$id.json"))
        } catch (e: Exception) {
            false
        }
    }
}
