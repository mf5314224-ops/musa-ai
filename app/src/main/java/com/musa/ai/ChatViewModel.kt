package com.musa.ai

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class Role { USER, MODEL }
enum class Source { ON_DEVICE, CLOUD }

data class ChatMessage(
    val id: Long,
    val role: Role,
    val text: String,
    val isStreaming: Boolean = false,
    val source: Source = Source.ON_DEVICE,
    val stats: GenStats? = null
)

enum class EngineState { NOT_LOADED, LOADING, READY, ERROR }

sealed class DownloadState {
    object Idle : DownloadState()
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : DownloadState()
    data class Error(val message: String) : DownloadState()
}

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val isGenerating: Boolean = false,
    val engineState: EngineState = EngineState.NOT_LOADED,
    val engineError: String? = null,
    val selectedModel: ModelInfo = ModelCatalog.DEFAULT,
    val downloadedIds: Set<String> = emptySet(),
    val downloadState: DownloadState = DownloadState.Idle,
    val downloadingModelId: String? = null,
    val backend: BackendChoice = BackendChoice.AUTO_GPU,
    val thinkingEnabled: Boolean = false,
    val cloudEnabled: Boolean = false,
    val geminiKey: String = "",
    val hfToken: String = "",
    val showSettings: Boolean = false
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("musa_ai_prefs", Context.MODE_PRIVATE)
    private val engine = LlmEngine(application)
    private var nextId = 1L

    private val _ui = MutableStateFlow(
        ChatUiState(
            selectedModel = ModelCatalog.byId(
                prefs.getString("selected_model", ModelCatalog.DEFAULT.id)
                    ?: ModelCatalog.DEFAULT.id
            ),
            backend = BackendChoice.valueOf(
                prefs.getString("backend", BackendChoice.AUTO_GPU.name)
                    ?: BackendChoice.AUTO_GPU.name
            ),
            thinkingEnabled = prefs.getBoolean("thinking", false),
            cloudEnabled = prefs.getBoolean("cloud_enabled", false),
            geminiKey = prefs.getString("gemini_key", "") ?: "",
            hfToken = prefs.getString("hf_token", "") ?: ""
        )
    )
    val ui: StateFlow<ChatUiState> = _ui.asStateFlow()

    init {
        refreshDownloaded()
    }

    private fun refreshDownloaded() {
        val ctx = getApplication<Application>()
        _ui.update {
            it.copy(downloadedIds = ModelManager.downloadedModels(ctx).map { m -> m.id }.toSet())
        }
    }

    fun setInput(text: String) {
        _ui.update { it.copy(input = text) }
    }

    fun toggleSettings(show: Boolean) {
        _ui.update { it.copy(showSettings = show) }
    }

    fun selectModel(model: ModelInfo) {
        prefs.edit().putString("selected_model", model.id).apply()
        engine.unload()
        _ui.update {
            it.copy(
                selectedModel = model,
                engineState = EngineState.NOT_LOADED,
                engineError = null
            )
        }
    }

    fun setBackend(backend: BackendChoice) {
        prefs.edit().putString("backend", backend.name).apply()
        engine.unload()
        _ui.update { it.copy(backend = backend, engineState = EngineState.NOT_LOADED) }
    }

    fun setThinking(enabled: Boolean) {
        prefs.edit().putBoolean("thinking", enabled).apply()
        engine.newConversation()
        _ui.update { it.copy(thinkingEnabled = enabled) }
    }

    fun setCloud(enabled: Boolean, key: String) {
        prefs.edit().putBoolean("cloud_enabled", enabled).putString("gemini_key", key).apply()
        _ui.update { it.copy(cloudEnabled = enabled, geminiKey = key) }
    }

    fun setHfToken(token: String) {
        prefs.edit().putString("hf_token", token).apply()
        _ui.update { it.copy(hfToken = token) }
    }

    fun deleteModel(model: ModelInfo) {
        val ctx = getApplication<Application>()
        if (_ui.value.selectedModel.id == model.id) engine.unload()
        ModelManager.deleteModel(ctx, model)
        refreshDownloaded()
        _ui.update { it.copy(engineState = EngineState.NOT_LOADED) }
    }

    fun newChat() {
        engine.newConversation()
        _ui.update { it.copy(messages = emptyList()) }
    }

    fun downloadModel(model: ModelInfo) {
        val ctx = getApplication<Application>()
        val state = _ui.value
        if (state.downloadState is DownloadState.Downloading) return
        viewModelScope.launch {
            _ui.update {
                it.copy(
                    downloadState = DownloadState.Downloading(0, model.sizeBytes),
                    downloadingModelId = model.id
                )
            }
            val result = ModelManager.download(
                ctx, model,
                hfToken = _ui.value.hfToken.ifBlank { null }
            ) { downloaded, total ->
                _ui.update {
                    it.copy(downloadState = DownloadState.Downloading(downloaded, total))
                }
            }
            result.onSuccess {
                refreshDownloaded()
                _ui.update {
                    it.copy(downloadState = DownloadState.Idle, downloadingModelId = null)
                }
            }.onFailure { e ->
                _ui.update {
                    it.copy(
                        downloadState = DownloadState.Error(e.message ?: "فشل التحميل"),
                        downloadingModelId = null
                    )
                }
            }
        }
    }

    fun send() {
        val state = _ui.value
        val prompt = state.input.trim()
        if (prompt.isEmpty() || state.isGenerating) return
        val userMsg = ChatMessage(id = nextId++, role = Role.USER, text = prompt)
        _ui.update { it.copy(messages = it.messages + userMsg, input = "", isGenerating = true) }

        if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
            sendViaCloud(prompt)
        } else {
            sendOnDevice(prompt)
        }
    }

    private fun sendViaCloud(prompt: String) {
        val state = _ui.value
        val history = state.messages.dropLast(1)
            .takeLast(10)
            .map { (if (it.role == Role.USER) "user" else "model") to it.text }
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "",
            isStreaming = true, source = Source.CLOUD
        )
        _ui.update { it.copy(messages = it.messages + modelMsg) }
        val startMs = System.currentTimeMillis()
        viewModelScope.launch {
            val result = GeminiCloudClient.generate(state.geminiKey, prompt, history)
            val elapsed = System.currentTimeMillis() - startMs
            result.onSuccess { text ->
                val done = modelMsg.copy(
                    text = text.ifBlank { "لم يصل رد من Gemini." },
                    isStreaming = false,
                    stats = GenStats(elapsed, text.length)
                )
                _ui.update { s ->
                    s.copy(
                        messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                        isGenerating = false
                    )
                }
            }.onFailure { e ->
                val done = modelMsg.copy(
                    text = "تعذّر الوصول إلى Gemini: ${e.message}",
                    isStreaming = false
                )
                _ui.update { s ->
                    s.copy(
                        messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                        isGenerating = false
                    )
                }
            }
        }
    }

    private fun sendOnDevice(prompt: String) {
        val state = _ui.value
        val model = state.selectedModel
        val ctx = getApplication<Application>()
        if (!ModelManager.isDownloaded(ctx, model)) {
            val msg = ChatMessage(
                id = nextId++, role = Role.MODEL,
                text = "النموذج «${model.displayName}» غير محمّل بعد. حمّله أولاً من شاشة النماذج (زر التحميل)."
            )
            _ui.update { it.copy(messages = it.messages + msg, isGenerating = false) }
            return
        }
        val modelMsg = ChatMessage(
            id = nextId++, role = Role.MODEL, text = "",
            isStreaming = true, source = Source.ON_DEVICE
        )
        _ui.update { it.copy(messages = it.messages + modelMsg) }
        viewModelScope.launch {
            if (!engine.isLoaded(model.id)) {
                _ui.update { it.copy(engineState = EngineState.LOADING) }
                val loaded = engine.load(model, state.backend)
                if (loaded.isFailure) {
                    val done = modelMsg.copy(
                        text = "تعذّر تشغيل النموذج: ${loaded.exceptionOrNull()?.message}",
                        isStreaming = false
                    )
                    _ui.update { s ->
                        s.copy(
                            messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                            isGenerating = false,
                            engineState = EngineState.ERROR,
                            engineError = loaded.exceptionOrNull()?.message
                        )
                    }
                    return@launch
                }
                _ui.update { it.copy(engineState = EngineState.READY) }
            }
            engine.generateStreaming(
                model = model,
                prompt = prompt,
                thinkingEnabled = state.thinkingEnabled,
                onToken = { fullText ->
                    _ui.update { s ->
                        s.copy(
                            messages = s.messages.map {
                                if (it.id == modelMsg.id) it.copy(text = fullText) else it
                            }
                        )
                    }
                },
                onDone = { stats ->
                    _ui.update { s ->
                        s.copy(
                            messages = s.messages.map {
                                if (it.id == modelMsg.id) {
                                    it.copy(isStreaming = false, stats = stats)
                                } else it
                            },
                            isGenerating = false
                        )
                    }
                },
                onError = { e ->
                    val done = modelMsg.copy(
                        text = "حدث خطأ أثناء التوليد: ${e.message}",
                        isStreaming = false
                    )
                    _ui.update { s ->
                        s.copy(
                            messages = s.messages.map { if (it.id == modelMsg.id) done else it },
                            isGenerating = false,
                            engineState = EngineState.ERROR,
                            engineError = e.message
                        )
                    }
                }
            )
        }
    }

    override fun onCleared() {
        engine.unload()
        super.onCleared()
    }
}
