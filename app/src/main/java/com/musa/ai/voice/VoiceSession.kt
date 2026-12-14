package com.musa.ai.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.musa.ai.VoiceAudioRouter
import com.musa.ai.metrics.MetricsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Voice session state shown on the voice screen. */
enum class VoiceState {
    IDLE, CONNECTING, LISTENING, THINKING, SPEAKING, ERROR
}

data class VoiceLine(val speaker: String, val text: String)

data class VoiceUiState(
    val state: VoiceState = VoiceState.IDLE,
    val transcript: List<VoiceLine> = emptyList(),
    /** First-audio latency of the current session, ms (null until audio arrives). */
    val firstAudioLatencyMs: Long? = null,
    /** Rolling mean of first-audio latency across sessions in this process. */
    val avgFirstAudioLatencyMs: Long? = null,
    val error: String? = null
)

/**
 * Phase 3.0 — one full-duplex voice session.
 *
 * Mic (AudioRecord, 16 kHz mono PCM_16BIT, VOICE_COMMUNICATION) →
 * [GeminiLiveClient] → speaker (AudioTrack, streaming playback).
 *
 * MagicOS quirk, handled honestly: recording only works while the app
 * is in the foreground. The voice screen is foreground-only: it stops
 * the session on pause/back (see VoiceScreen), and this class never
 * tries to record in the background.
 *
 * Recording never auto-starts: the user taps the mic button, which
 * calls [start]; tapping again calls [stop]. [stop] is idempotent and
 * safe to call from onDispose.
 */
class VoiceSession(
    context: Context,
    private val apiKey: String,
    private val metricsStore: MetricsStore? = null
) {

    companion object {
        const val SAMPLE_RATE_HZ = 16000
        /** 100 ms of 16-bit mono audio at 16 kHz. */
        private const val CHUNK_BYTES = 3200
        /** Back to LISTENING this long after the last audio chunk. */
        private const val SPEAKING_TAIL_MS = 1000L
    }

    @Suppress("unused")
    private val appContext: Context = context.applicationContext

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _ui = MutableStateFlow(VoiceUiState())
    val ui: StateFlow<VoiceUiState> = _ui.asStateFlow()

    private var client: GeminiLiveClient? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var recordJob: Job? = null
    private var speakingTailJob: Job? = null

    /** Guard for the record loop: stop() clears it, so a released recorder cannot busy-spin the loop. */
    @Volatile
    private var recording = false

    private val latencyHistory = ArrayDeque<Long>()

    /** Last completed session's first-audio latency, ms (null if none yet). */
    var lastFirstAudioLatencyMs: Long? = null
        private set

    /** True while a session is running (recording and/or connected). */
    val isActive: Boolean
        get() = _ui.value.state != VoiceState.IDLE && _ui.value.state != VoiceState.ERROR

    fun start() {
        if (isActive) return
        if (apiKey.isBlank()) {
            _ui.update {
                it.copy(
                    state = VoiceState.ERROR,
                    error = "لا يوجد مفتاح Gemini — أضفه من الإعدادات أولاً."
                )
            }
            return
        }
        val routed = runCatching { VoiceAudioRouter.route(appContext) }.getOrNull()
        _ui.update { it.copy(state = VoiceState.CONNECTING, error = routed?.takeIf { r -> r.startsWith("تعذّر") }) }
        try {
            audioTrack = buildAudioTrack().apply { play() }
        } catch (e: Exception) {
            runCatching { VoiceAudioRouter.clear(appContext) }
            _ui.update {
                it.copy(state = VoiceState.ERROR, error = "تعذّر تشغيل السماعة: ${e.message}")
            }
            return
        }
        val liveClient = GeminiLiveClient(apiKey, LiveListener())
        client = liveClient
        liveClient.connect()
        recording = true
        recordJob = scope.launch { recordLoop() }
    }

    /** Stop the session cleanly: recorder, socket and player. Idempotent. */
    fun stop() {
        runCatching { VoiceAudioRouter.clear(appContext) }
        recording = false
        recordJob?.cancel()
        recordJob = null
        speakingTailJob?.cancel()
        speakingTailJob = null
        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            // Already stopped.
        }
        try {
            audioRecord?.release()
        } catch (e: Exception) {
        }
        audioRecord = null
        try {
            audioTrack?.stop()
        } catch (e: Exception) {
        }
        try {
            audioTrack?.flush()
        } catch (e: Exception) {
        }
        try {
            audioTrack?.release()
        } catch (e: Exception) {
        }
        audioTrack = null
        val latency = client?.firstAudioLatencyMs
        client?.close()
        client = null
        if (latency != null) {
            lastFirstAudioLatencyMs = latency
            latencyHistory.addLast(latency)
            while (latencyHistory.size > MetricsStore.MAX_SAMPLES) latencyHistory.removeFirst()
            metricsStore?.recordVoiceLatency(latency)
        }
        _ui.update {
            it.copy(
                state = VoiceState.IDLE,
                firstAudioLatencyMs = latency ?: it.firstAudioLatencyMs,
                avgFirstAudioLatencyMs = latencyHistory
                    .takeIf { history -> history.isNotEmpty() }
                    ?.average()?.toLong()
            )
        }
    }

    /** Release everything when the screen is gone for good. */
    fun dispose() {
        stop()
        scope.cancel()
    }

    private fun buildAudioTrack(): AudioTrack {
        val bufferSize = AudioTrack.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_BYTES * 4)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferSize)
            .build()
    }

    private fun recordLoop() {
        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_BYTES * 4)
        val recorder = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
        } catch (e: Exception) {
            _ui.update {
                it.copy(state = VoiceState.ERROR, error = "تعذّر فتح الميكروفون: ${e.message}")
            }
            return
        }
        audioRecord = recorder
        val buffer = ByteArray(CHUNK_BYTES)
        try {
            recorder.startRecording()
            _ui.update { it.copy(state = VoiceState.LISTENING) }
            while (recording) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) {
                    // Error or stopped: exit instead of spinning.
                    if (!recording) break
                    continue
                }
                client?.sendAudio(buffer.copyOf(read))
            }
        } catch (e: Exception) {
            // Cancelled by stop(), or the recorder died: end quietly
            // unless the session is still supposed to be running.
            if (_ui.value.state != VoiceState.IDLE) {
                _ui.update {
                    it.copy(state = VoiceState.ERROR, error = "توقف الميكروفون: ${e.message}")
                }
            }
        }
    }

    private fun appendTranscript(speaker: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _ui.update { state ->
            val lines = state.transcript.toMutableList()
            val last = lines.lastOrNull()
            if (last != null && last.speaker == speaker) {
                lines[lines.lastIndex] = last.copy(text = "${last.text} $clean")
            } else {
                lines.add(VoiceLine(speaker, clean))
            }
            state.copy(transcript = lines)
        }
    }

    private inner class LiveListener : GeminiLiveListener {

        override fun onSetupComplete() {
            _ui.update {
                if (it.state == VoiceState.CONNECTING) it.copy(state = VoiceState.LISTENING)
                else it
            }
        }

        override fun onAudioChunk(pcmBytes: ByteArray) {
            try {
                audioTrack?.write(pcmBytes, 0, pcmBytes.size)
            } catch (e: Exception) {
                // Player died mid-chunk; the session teardown handles it.
            }
            _ui.update {
                it.copy(
                    state = VoiceState.SPEAKING,
                    firstAudioLatencyMs = client?.firstAudioLatencyMs
                        ?: it.firstAudioLatencyMs
                )
            }
            speakingTailJob?.cancel()
            speakingTailJob = scope.launch {
                delay(SPEAKING_TAIL_MS)
                _ui.update {
                    if (it.state == VoiceState.SPEAKING) it.copy(state = VoiceState.LISTENING)
                    else it
                }
            }
        }

        override fun onInputTranscription(text: String) {
            appendTranscript("أنت", text)
            _ui.update {
                if (it.state == VoiceState.LISTENING) it.copy(state = VoiceState.THINKING)
                else it
            }
        }

        override fun onOutputTranscription(text: String) {
            appendTranscript("موسى", text)
        }

        override fun onError(message: String) {
            _ui.update { it.copy(state = VoiceState.ERROR, error = message) }
        }

        override fun onClosed() {
            if (_ui.value.state != VoiceState.IDLE) {
                _ui.update { it.copy(state = VoiceState.IDLE) }
            }
        }
    }
}
