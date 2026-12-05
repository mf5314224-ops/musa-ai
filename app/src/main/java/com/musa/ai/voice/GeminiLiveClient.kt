package com.musa.ai.voice

import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Phase 3.0 — Gemini Live full-duplex client (OkHttp WebSocket).
 *
 * Proven facts from the phone-side voice loop (master plan):
 *  - Model `gemini-3.8-live`; AUDIO modality is REQUIRED (text-only is
 *    not supported on this model).
 *  - The API REJECTS `languageCode` inside `inputAudioTranscription` —
 *    it is never sent. The Arabic lock comes from the system
 *    instruction, not from a language field.
 *  - Audio is 16 kHz mono 16-bit PCM, base64, sent as realtime input.
 *
 * Auth follows the existing [com.musa.ai.GeminiCloudClient] pattern:
 * the API key goes in the query string of the same
 * generativelanguage.googleapis.com host. The key is never hardcoded —
 * it comes from the ViewModel (prefs "gemini_key", set in Settings).
 *
 * All networking runs on Dispatchers.IO; nothing here blocks the main
 * thread. One reconnect is attempted on failure; after that the error
 * is reported to the listener and the session ends.
 */
interface GeminiLiveListener {
    fun onSetupComplete()
    fun onAudioChunk(pcmBytes: ByteArray)
    fun onInputTranscription(text: String)
    fun onOutputTranscription(text: String)
    fun onError(message: String)
    fun onClosed()
}

class GeminiLiveClient(
    private val apiKey: String,
    private val listener: GeminiLiveListener,
    private val model: String = LIVE_MODEL
) {

    companion object {
        /** Live model proven for this API version (master plan §3). */
        const val LIVE_MODEL = "gemini-3.8-live"

        /** BidiGenerateContent WebSocket endpoint (v1alpha). */
        const val ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/" +
                "google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"

        const val SAMPLE_RATE_HZ = 16000

        /**
         * System instruction: Egyptian Arabic, always. This is what locks
         * the model to Arabic — there is no languageCode field to send.
         */
        const val SYSTEM_INSTRUCTION =
            "أنت موسى، مساعد ذكي على هاتف المستخدم. رد دائماً باللغة العربية " +
                "باللهجة المصرية، بأسلوب بسيط ومباشر. إجاباتك قصيرة وواضحة، " +
                "وإذا سُئلت عن شيء لا تعرفه قل ذلك بصراحة."
    }

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var webSocket: WebSocket? = null
    private var closedByUs = false
    private var reconnectAttempted = false

    private var firstAudioSentAtMs: Long? = null

    /** Time from the first audio chunk sent to the first audio chunk received, ms. Null until audio arrives. */
    var firstAudioLatencyMs: Long? = null
        private set

    @Volatile
    var isConnected: Boolean = false
        private set

    /** Open the WebSocket and send the setup message on connect. */
    fun connect() {
        closedByUs = false
        scope.launch { openSocket() }
    }

    private fun openSocket() {
        val request = Request.Builder()
            .url("$ENDPOINT?key=$apiKey")
            .build()
        webSocket = httpClient.newWebSocket(request, LiveSocketListener())
    }

    /**
     * Send one 16 kHz mono 16-bit PCM chunk as realtime input.
     * Safe to call from any thread (OkHttp WebSocket.send is thread-safe).
     */
    fun sendAudio(pcmBytes: ByteArray) {
        val socket = webSocket ?: return
        if (firstAudioSentAtMs == null) {
            firstAudioSentAtMs = System.currentTimeMillis()
        }
        val message = JSONObject()
            .put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", Base64.encodeToString(pcmBytes, Base64.NO_WRAP))
                )
            )
            .toString()
        socket.send(message)
    }

    /** Close the socket and stop all client work. Idempotent. */
    fun close() {
        closedByUs = true
        try {
            webSocket?.close(1000, "session ended")
        } catch (e: Exception) {
            // Socket already gone — nothing to close.
        }
        webSocket = null
        isConnected = false
        scope.cancel()
    }

    private fun buildSetupJson(): String {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", SYSTEM_INSTRUCTION))
        )
        val generationConfig = JSONObject().put(
            "responseModalities",
            JSONArray().put("AUDIO")
        )
        // NOTE: inputAudioTranscription is sent EMPTY on purpose — the
        // API rejects languageCode inside it. Arabic comes from the
        // system instruction above.
        val setup = JSONObject()
            .put("model", "models/$model")
            .put("generationConfig", generationConfig)
            .put("systemInstruction", systemInstruction)
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
        return JSONObject().put("setup", setup).toString()
    }

    private inner class LiveSocketListener : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            isConnected = true
            webSocket.send(buildSetupJson())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            try {
                handleMessage(text)
            } catch (e: Exception) {
                listener.onError("تعذّر فهم رسالة من Gemini Live: ${e.message}")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            isConnected = false
            if (!closedByUs && !reconnectAttempted) {
                // One reconnect, then give up and report.
                reconnectAttempted = true
                scope.launch { openSocket() }
            } else if (!closedByUs) {
                listener.onError("انقطع الاتصال بـ Gemini Live: ${t.message ?: "خطأ غير معروف"}")
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            isConnected = false
            if (!closedByUs) listener.onClosed()
        }
    }

    private fun handleMessage(text: String) {
        val root = JSONObject(text)
        if (root.has("setupComplete")) {
            listener.onSetupComplete()
            return
        }
        val serverContent = root.optJSONObject("serverContent") ?: return

        // Model audio: serverContent.modelTurn.parts[].inlineData.data (base64 PCM).
        val modelTurn = serverContent.optJSONObject("modelTurn")
        val parts = modelTurn?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val inlineData = parts.getJSONObject(i).optJSONObject("inlineData")
                val data = inlineData?.optString("data", "")
                if (!data.isNullOrBlank()) {
                    val pcm = Base64.decode(data, Base64.DEFAULT)
                    if (firstAudioLatencyMs == null && firstAudioSentAtMs != null) {
                        firstAudioLatencyMs =
                            System.currentTimeMillis() - firstAudioSentAtMs!!
                    }
                    listener.onAudioChunk(pcm)
                }
            }
        }

        // Transcriptions (input = user speech, output = model speech).
        val inputText = serverContent.optJSONObject("inputTranscription")
            ?.optString("text", "")
        if (!inputText.isNullOrBlank()) {
            listener.onInputTranscription(inputText)
        }
        val outputText = serverContent.optJSONObject("outputTranscription")
            ?.optString("text", "")
        if (!outputText.isNullOrBlank()) {
            listener.onOutputTranscription(outputText)
        }
    }
}
