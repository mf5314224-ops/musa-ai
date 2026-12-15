package com.musa.ai.shizuku

/**
 * Gemini gap-closure f13 (block 26): ShizukuDiagnosticManager.
 * Adaptations vs Gemini verbatim:
 * - Generated BuildConfig dropped: staged buildFeatures has only
 *   compose=true (AGP8+ generates no BuildConfig class then), so
 *   debuggable/versionCode now come from PackageManager/ApplicationInfo.
 *   This avoids forcing a gradle change for this file.
 * - ensureBound: bind timeout now unbinds (verbatim leaked the connection
 *   and a late onServiceConnected could set state after fallback ran);
 *   onServiceDisconnected completes the pending deferred with null.
 * Everything else (status flow, 4-check allowlist gate, local fallback,
 * listener registration) is Gemini verbatim.
 */

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Debug
import android.os.IBinder
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

enum class ShizukuStatus(val labelAr: String) {
    NOT_INSTALLED("Shizuku غير مثبت — يعمل التشخيص المحلي البديل بالكامل"),
    BINDER_DEAD("خدمة Shizuku متوقفة — يعمل التشخيص المحلي البديل"),
    PERMISSION_REQUIRED("Shizuku متاح — بانتظار موافقة الإذن"),
    READY("Shizuku جاهز (4 فحوص قراءة فقط)")
}

data class ShizukuDiagUiState(
    val status: ShizukuStatus = ShizukuStatus.NOT_INSTALLED,
    val isBound: Boolean = false,
    val usedFallback: Boolean = false,
    val lastOutput: String = ""
)

class ShizukuDiagnosticManager(private val context: Context) {

    private val mutex = Mutex()
    private val _state = MutableStateFlow(ShizukuDiagUiState())
    val state: StateFlow<ShizukuDiagUiState> = _state.asStateFlow()

    @Volatile private var boundService: IMusaShizukuDiagService? = null
    @Volatile private var activeConn: ServiceConnection? = null

    private val args: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, MusaShizukuDiagService::class.java.name))
            .daemon(false)
            .processNameSuffix("shizuku_diag")
            .debuggable(
                context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
            )
            .version(appVersionCode())
    }

    private val receivedListener = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val deadListener = Shizuku.OnBinderDeadListener {
        boundService = null
        activeConn = null
        _state.value = _state.value.copy(status = ShizukuStatus.BINDER_DEAD, isBound = false)
    }
    private val permListener = Shizuku.OnRequestPermissionResultListener { code, res ->
        if (code == REQ_CODE) {
            refreshStatus()
            if (res != PackageManager.PERMISSION_GRANTED) {
                _state.value = _state.value.copy(lastOutput = "تم رفض إذن Shizuku؛ يعمل البديل المحلي تلقائيًا.")
            }
        }
    }

    init {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(receivedListener)
            Shizuku.addBinderDeadListener(deadListener)
            Shizuku.addRequestPermissionResultListener(permListener)
        }
        refreshStatus()
    }

    fun refreshStatus(): ShizukuStatus {
        val next = when {
            !isPackageInstalled() -> ShizukuStatus.NOT_INSTALLED
            !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> ShizukuStatus.BINDER_DEAD
            runCatching { Shizuku.isPreV11() }.getOrDefault(true) -> ShizukuStatus.BINDER_DEAD
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false) -> ShizukuStatus.READY
            else -> ShizukuStatus.PERMISSION_REQUIRED
        }
        _state.value = _state.value.copy(status = next)
        return next
    }

    fun requestPermission(): Result<String> {
        return when (val s = refreshStatus()) {
            ShizukuStatus.READY -> Result.success("إذن Shizuku ممنوح بالفعل.")
            ShizukuStatus.PERMISSION_REQUIRED -> runCatching { Shizuku.requestPermission(REQ_CODE) }.map { "تم طلب إذن Shizuku." }
            else -> Result.failure(IllegalStateException(s.labelAr))
        }
    }

    /** ينفّذ الفحص عبر Shizuku إن كان جاهزًا، أو يتراجع تلقائيًا للبديل المحلي الكامل دون أي عطل */
    suspend fun runDiagnosticWithFallback(diagId: String): Result<String> = withContext(Dispatchers.IO) {
        val clean = diagId.trim().lowercase()
        if (!MusaShizukuDiagService.isAllowed(clean)) {
            return@withContext Result.failure(SecurityException("مرفوض أمنيًا: ($clean) خارج قائمة الفحوص المسموحة."))
        }
        if (refreshStatus() == ShizukuStatus.READY) {
            mutex.withLock {
                val svc = ensureBound()
                if (svc != null) {
                    val out = runCatching { svc.runReadOnlyDiagnostic(clean) }.getOrNull()
                    if (!out.isNullOrBlank() && !out.startsWith("DIAG_ERROR:")) {
                        _state.value = _state.value.copy(usedFallback = false, lastOutput = out)
                        return@withContext Result.success(out)
                    }
                    unbind()
                }
            }
        }
        val fallbackOut = runLocalFallbackDiagnostic(clean)
        _state.value = _state.value.copy(usedFallback = true, lastOutput = fallbackOut)
        Result.success(fallbackOut)
    }

    private fun runLocalFallbackDiagnostic(diagId: String): String = when (diagId) {
        "meminfo" -> {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val nativeMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
            "[بديل محلي بدون Shizuku] RAM متاح: ${mi.availMem / (1024L * 1024L)}MB / ${mi.totalMem / (1024L * 1024L)}MB | NativeHeap: ${nativeMb}MB"
        }
        "gfxinfo" -> {
            val dm = context.resources.displayMetrics
            "[بديل محلي بدون Shizuku] الكثافة: ${dm.densityDpi}dpi | للتفاصيل الكاملة شغّل dumpsys gfxinfo عبر ADB أو فعّل Shizuku."
        }
        "accessibility_state" -> {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val active = enabled.contains(context.packageName)
            "[بديل محلي بدون Shizuku] خدمة وصول موسى AI: ${if (active) "مفعّلة" else "معطّلة"}"
        }
        "display_metrics" -> {
            val dm = context.resources.displayMetrics
            "[بديل محلي بدون Shizuku] أبعاد الشاشة: ${dm.widthPixels}x${dm.heightPixels} (${dm.densityDpi}dpi)"
        }
        else -> "غير مدعوم"
    }

    fun unbind() {
        val c = activeConn
        activeConn = null
        boundService = null
        if (c != null) runCatching { Shizuku.unbindUserService(args, c, true) }
        _state.value = _state.value.copy(isBound = false)
    }

    private suspend fun ensureBound(): IMusaShizukuDiagService? {
        boundService?.let { if (it.asBinder().pingBinder()) return it }
        unbind()
        val deferred = CompletableDeferred<IMusaShizukuDiagService?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val iface = service?.let { IMusaShizukuDiagService.Stub.asInterface(it) }
                boundService = iface
                _state.value = _state.value.copy(isBound = iface != null)
                if (!deferred.isCompleted) deferred.complete(iface)
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                boundService = null
                _state.value = _state.value.copy(isBound = false)
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }
        activeConn = conn
        if (runCatching { Shizuku.bindUserService(args, conn) }.isFailure) {
            activeConn = null
            return null
        }
        val bound = withTimeoutOrNull(4_000L) { deferred.await() }
        if (bound == null) unbind()
        return bound
    }

    private fun appVersionCode(): Int = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        info.versionCode
    }.getOrDefault(1)

    private fun isPackageInstalled(): Boolean =
        runCatching { context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0); true }.getOrDefault(false)

    companion object {
        private const val REQ_CODE = 4199
    }
}
