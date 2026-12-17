package com.musa.ai.ui.settings

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import android.provider.Settings
import com.musa.ai.ui.home.AppAppearanceMode
import com.musa.ai.ui.home.DefaultCloudModels
import com.musa.ai.ui.home.DefaultConnections
import com.musa.ai.ui.home.DefaultDownloadableModels
import com.musa.ai.ui.home.DefaultExtensions
import com.musa.ai.ui.home.DefaultToolOptions
import com.musa.ai.ui.home.DownloadableModelEntry
import com.musa.ai.ui.home.MemoryNoteEntry
import com.musa.ai.ui.home.ModelDownloadStatus
import com.musa.ai.ui.home.PhoneControlLevel
import java.io.File

data class PersistedSettingsSnapshot(
    val activeLocalModelId: String? = "offline_light",
    val selectedCloudModelId: String = DefaultCloudModels.first().id,
    val isPhoneControlEnabled: Boolean = true,
    val phoneControlLevel: PhoneControlLevel = PhoneControlLevel.ASK_EVERY_STEP,
    val isMemoryEnabled: Boolean = true,
    val memoryEntries: List<MemoryNoteEntry> = emptyList(),
    val connectedConnectionIds: Set<String> = DefaultConnections.filter { it.isConnected }.map { it.id }.toSet(),
    val enabledExtensionIds: Set<String> = DefaultExtensions.filter { it.isEnabled }.map { it.id }.toSet(),
    val enabledToolIds: Set<String> = DefaultToolOptions.filter { it.isEnabled }.map { it.id }.toSet(),
    val appearanceMode: AppAppearanceMode = AppAppearanceMode.DARK,
    val isVoiceRepliesEnabled: Boolean = true,
    val isNotificationsEnabled: Boolean = true
)

/* --- 1. مخزن الإعدادات الفعلي (SharedPreferences بتسلسل خفيف بدون مكتبات خارجية) --- */

interface MusaSettingsStore {
    fun load(): PersistedSettingsSnapshot
    fun save(snapshot: PersistedSettingsSnapshot)
}

class InMemorySettingsStore(
    initial: PersistedSettingsSnapshot = PersistedSettingsSnapshot()
) : MusaSettingsStore {
    private var snapshot: PersistedSettingsSnapshot = initial
    override fun load(): PersistedSettingsSnapshot = snapshot
    override fun save(snapshot: PersistedSettingsSnapshot) {
        this.snapshot = snapshot
    }
}

class SharedPrefsSettingsStore(
    context: Context
) : MusaSettingsStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("musa_settings_v2", Context.MODE_PRIVATE)

    override fun load(): PersistedSettingsSnapshot {
        val defaults = PersistedSettingsSnapshot()
        val levelName = prefs.getString("phone_control_level", defaults.phoneControlLevel.name)
        val appearanceName = prefs.getString("appearance_mode", defaults.appearanceMode.name)
        val rawMemories = prefs.getString("memory_entries_blob", "") ?: ""

        return PersistedSettingsSnapshot(
            activeLocalModelId = prefs.getString("active_local_model_id", defaults.activeLocalModelId),
            selectedCloudModelId = prefs.getString("selected_cloud_model_id", defaults.selectedCloudModelId)
                ?: defaults.selectedCloudModelId,
            isPhoneControlEnabled = prefs.getBoolean("phone_control_enabled", defaults.isPhoneControlEnabled),
            phoneControlLevel = PhoneControlLevel.entries.firstOrNull { it.name == levelName }
                ?: defaults.phoneControlLevel,
            isMemoryEnabled = prefs.getBoolean("memory_enabled", defaults.isMemoryEnabled),
            memoryEntries = decodeMemories(rawMemories),
            connectedConnectionIds = prefs.getStringSet("connected_connection_ids", defaults.connectedConnectionIds)
                ?.toSet() ?: defaults.connectedConnectionIds,
            enabledExtensionIds = prefs.getStringSet("enabled_extension_ids", defaults.enabledExtensionIds)
                ?.toSet() ?: defaults.enabledExtensionIds,
            enabledToolIds = prefs.getStringSet("enabled_tool_ids", defaults.enabledToolIds)
                ?.toSet() ?: defaults.enabledToolIds,
            appearanceMode = AppAppearanceMode.entries.firstOrNull { it.name == appearanceName }
                ?: defaults.appearanceMode,
            isVoiceRepliesEnabled = prefs.getBoolean("voice_replies_enabled", defaults.isVoiceRepliesEnabled),
            isNotificationsEnabled = prefs.getBoolean("notifications_enabled", defaults.isNotificationsEnabled)
        )
    }

    override fun save(snapshot: PersistedSettingsSnapshot) {
        prefs.edit()
            .putString("active_local_model_id", snapshot.activeLocalModelId)
            .putString("selected_cloud_model_id", snapshot.selectedCloudModelId)
            .putBoolean("phone_control_enabled", snapshot.isPhoneControlEnabled)
            .putString("phone_control_level", snapshot.phoneControlLevel.name)
            .putBoolean("memory_enabled", snapshot.isMemoryEnabled)
            .putString("memory_entries_blob", encodeMemories(snapshot.memoryEntries))
            .putStringSet("connected_connection_ids", snapshot.connectedConnectionIds.toSet())
            .putStringSet("enabled_extension_ids", snapshot.enabledExtensionIds.toSet())
            .putStringSet("enabled_tool_ids", snapshot.enabledToolIds.toSet())
            .putString("appearance_mode", snapshot.appearanceMode.name)
            .putBoolean("voice_replies_enabled", snapshot.isVoiceRepliesEnabled)
            .putBoolean("notifications_enabled", snapshot.isNotificationsEnabled)
            .apply()
    }

    companion object {
        private const val FIELD_SEP = "\u001F"
        private const val RECORD_SEP = "\u001E"

        fun encodeMemories(entries: List<MemoryNoteEntry>): String =
            entries.joinToString(RECORD_SEP) { entry ->
                listOf(
                    entry.id.replace(FIELD_SEP, " ").replace(RECORD_SEP, " "),
                    entry.content.replace(FIELD_SEP, " ").replace(RECORD_SEP, " "),
                    entry.timeLabel.replace(FIELD_SEP, " ").replace(RECORD_SEP, " ")
                ).joinToString(FIELD_SEP)
            }

        fun decodeMemories(raw: String): List<MemoryNoteEntry> {
            if (raw.isBlank()) return emptyList()
            return raw.split(RECORD_SEP).mapNotNull { record ->
                val parts = record.split(FIELD_SEP)
                if (parts.size < 3 || parts[0].isBlank()) null
                else MemoryNoteEntry(id = parts[0], content = parts[1], timeLabel = parts[2])
            }
        }
    }
}

/* --- 2. مدير النماذج المحمّلة على الجهاز (فحص التخزين + تحميل + تفعيل + حذف الملفات) --- */

sealed interface ModelDownloadResult {
    data object Success : ModelDownloadResult
    data class Failed(val reasonArabic: String) : ModelDownloadResult
}

interface LocalModelManager {
    fun listInstalledModelIds(): Set<String>
    fun hasEnoughStorageFor(modelId: String): Boolean
    suspend fun downloadModel(
        modelId: String,
        onProgress: (Int) -> Unit
    ): ModelDownloadResult
    fun deleteModel(modelId: String): Boolean
}

class InMemoryLocalModelManager(
    initialInstalledIds: Set<String> = setOf("offline_light"),
    var simulateLowStorage: Boolean = false
) : LocalModelManager {
    private val installed = initialInstalledIds.toMutableSet()

    override fun listInstalledModelIds(): Set<String> = installed.toSet()

    override fun hasEnoughStorageFor(modelId: String): Boolean = !simulateLowStorage

    override suspend fun downloadModel(
        modelId: String,
        onProgress: (Int) -> Unit
    ): ModelDownloadResult {
        if (!hasEnoughStorageFor(modelId)) {
            return ModelDownloadResult.Failed("المساحة المتوفرة على الهاتف غير كافية لتحميل النموذج.")
        }
        onProgress(35)
        onProgress(80)
        installed.add(modelId)
        onProgress(100)
        return ModelDownloadResult.Success
    }

    override fun deleteModel(modelId: String): Boolean = installed.remove(modelId)
}

class FileBasedLocalModelManager(
    private val context: Context,
    private val downloader: (suspend (modelId: String, targetFile: File, onProgress: (Int) -> Unit) -> Unit)? = null
) : LocalModelManager {

    private val modelsDir: File
        get() = File(context.filesDir, "musa_models").apply { if (!exists()) mkdirs() }

    private fun modelFile(modelId: String): File = File(modelsDir, "$modelId.litertlm")

    private fun requiredBytesFor(modelId: String): Long = when (modelId) {
        "offline_light" -> 700L * 1024L * 1024L
        "offline_balanced" -> 1_600L * 1024L * 1024L
        "offline_pro" -> 3_000L * 1024L * 1024L
        else -> 512L * 1024L * 1024L
    }

    override fun listInstalledModelIds(): Set<String> {
        return DefaultDownloadableModels
            .map { it.id }
            .filter { id ->
                val f = modelFile(id)
                f.exists() && f.length() > 0L
            }
            .toSet()
    }

    override fun hasEnoughStorageFor(modelId: String): Boolean {
        return runCatching {
            val stat = StatFs(modelsDir.absolutePath)
            stat.availableBytes >= requiredBytesFor(modelId)
        }.getOrDefault(false)
    }

    override suspend fun downloadModel(
        modelId: String,
        onProgress: (Int) -> Unit
    ): ModelDownloadResult {
        val target = modelFile(modelId)
        // منع إعادة التحميل غير المقصودة إذا كان الملف موجودًا وسليمًا بالفعل
        if (target.exists() && target.length() > 0L) {
            onProgress(100)
            return ModelDownloadResult.Success
        }
        if (!hasEnoughStorageFor(modelId)) {
            return ModelDownloadResult.Failed("المساحة المتوفرة على الهاتف غير كافية لتحميل النموذج.")
        }

        val downloaderFn = downloader
            ?: return ModelDownloadResult.Failed(
                "تحميل النماذج الحقيقي يتم من قائمة النماذج في الإعدادات، وهذا المسار غير مربوط برابط تحميل."
            )
        val tempFile = File(modelsDir, "$modelId.part")
        return runCatching {
            downloaderFn.invoke(modelId, tempFile, onProgress)
            if (target.exists()) target.delete()
            check(tempFile.renameTo(target)) { "فشل حفظ ملف النموذج بعد التحميل." }
            ModelDownloadResult.Success
        }.getOrElse { error ->
            tempFile.delete()
            ModelDownloadResult.Failed(error.message ?: "تعذّر تحميل النموذج، حاول مرة أخرى.")
        }
    }

    override fun deleteModel(modelId: String): Boolean {
        val target = modelFile(modelId)
        return !target.exists() || target.delete()
    }
}

/* --- 3. فاحص قدرات الجهاز والاتصال وإعدادات النظام --- */

interface DeviceCapabilityChecker {
    fun isMeteredConnection(): Boolean
    fun isConnectionSupported(connectionId: String): Boolean
    fun openAccessibilitySettings(): Boolean
}

class FakeDeviceCapabilityChecker(
    var metered: Boolean = false,
    var unsupportedConnectionIds: Set<String> = emptySet()
) : DeviceCapabilityChecker {
    var accessibilityOpenedCount = 0
    override fun isMeteredConnection(): Boolean = metered
    override fun isConnectionSupported(connectionId: String): Boolean = connectionId !in unsupportedConnectionIds
    override fun openAccessibilitySettings(): Boolean {
        accessibilityOpenedCount++
        return true
    }
}

class AndroidDeviceCapabilityChecker(
    private val context: Context
) : DeviceCapabilityChecker {

    override fun isMeteredConnection(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(false)
    }

    override fun isConnectionSupported(connectionId: String): Boolean = true

    override fun openAccessibilitySettings(): Boolean {
        return runCatching {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}

fun buildDownloadableModelsState(
    installedIds: Set<String>,
    activeLocalModelId: String?,
    downloadingProgress: Map<String, Int> = emptyMap()
): List<DownloadableModelEntry> {
    val resolvedActiveId = activeLocalModelId?.takeIf { it in installedIds }
        ?: installedIds.firstOrNull()

    return DefaultDownloadableModels.map { base ->
        val progress = downloadingProgress[base.id]
        val status = when {
            progress != null -> ModelDownloadStatus.DOWNLOADING
            base.id in installedIds -> ModelDownloadStatus.DOWNLOADED
            else -> ModelDownloadStatus.NOT_DOWNLOADED
        }
        base.copy(
            status = status,
            downloadProgressPercent = when (status) {
                ModelDownloadStatus.DOWNLOADED -> 100
                ModelDownloadStatus.DOWNLOADING -> progress ?: 0
                ModelDownloadStatus.NOT_DOWNLOADED -> 0
                ModelDownloadStatus.PAUSED -> 0
            },
            isActive = status == ModelDownloadStatus.DOWNLOADED && base.id == resolvedActiveId
        )
    }
}