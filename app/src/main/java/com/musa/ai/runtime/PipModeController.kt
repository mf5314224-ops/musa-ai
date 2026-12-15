package com.musa.ai.runtime

import android.app.Activity
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.util.Rational
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class PipActionCommand(val wire: String) {
    TOGGLE_PAUSE("TOGGLE_PAUSE"),
    STOP_AGENT("STOP_AGENT");

    companion object {
        fun fromWire(raw: String?): PipActionCommand? = entries.firstOrNull { it.wire == raw }
    }
}

sealed class PipDecision {
    data object Eligible : PipDecision()
    data class FallbackToCapsule(val reasonAr: String) : PipDecision()
    data object NotNeeded : PipDecision()
}

sealed class PipEnterOutcome {
    data object Entered : PipEnterOutcome()
    data class FallbackCapsule(val reasonAr: String) : PipEnterOutcome()
    data object Skipped : PipEnterOutcome()
}

data class PipUiState(
    val isInPipMode: Boolean = false,
    val isSystemSupported: Boolean = false,
    val isAppOpsAllowed: Boolean = false,
    val isPaused: Boolean = false,
    val activeStatusAr: String = "مستعد",
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
    val lastActionWire: String? = null,
    val fallbackReasonAr: String? = null
)

/**
 * محرك سياسة PiP نقي (يعمل على JVM وAndroid بدون تبعيات إطار العمل):
 * - يقيّد نسبة العرض داخل الحدود الصارمة التي يفرضها أندرويد (0.42 إلى 2.38) لمنع IllegalArgumentException.
 * - يحسم قرار الدخول في PiP أو التراجع الآمن إلى الكبسولة العائمة.
 */
object PipPolicyEngine {

    const val MIN_ASPECT_RATIO = 0.42
    const val MAX_ASPECT_RATIO = 2.38

    fun clampAspectRatio(width: Int, height: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 16 to 9
        val ratio = width.toDouble() / height.toDouble()
        return when {
            ratio < MIN_ASPECT_RATIO -> 42 to 100
            ratio > MAX_ASPECT_RATIO -> 238 to 100
            else -> width to height
        }
    }

    fun evaluateEligibility(
        hasSystemFeature: Boolean,
        isAppOpsAllowed: Boolean,
        isPipEnabledByUser: Boolean,
        hasActiveSession: Boolean
    ): PipDecision {
        if (!hasActiveSession || !isPipEnabledByUser) return PipDecision.NotNeeded
        if (!hasSystemFeature) {
            return PipDecision.FallbackToCapsule("النظام لا يدعم وضع صورة داخل صورة — تم التراجع للكبسولة العائمة.")
        }
        if (!isAppOpsAllowed) {
            return PipDecision.FallbackToCapsule("إذن صورة داخل صورة معطّل في إعدادات النظام — تم التراجع للكبسولة العائمة.")
        }
        return PipDecision.Eligible
    }
}

/**
 * متحكم PiP الفعلي لتطبيق موسى AI (API 26+):
 * - يدعم RemoteAction (إيقاف مؤقت/استئناف + إيقاف فوري للوكيل).
 * - يدعم setAutoEnterEnabled على Android 12+ (API 31+).
 * - محمي بـ RECEIVER_NOT_EXPORTED وPendingIntent.FLAG_IMMUTABLE.
 */
class PipModeController(
    private val context: Context,
    private val onCommand: (PipActionCommand) -> Unit = {}
) {
    val actionIntentName: String = "${context.packageName}.ACTION_MUSA_PIP_CONTROL"

    private val _state = MutableStateFlow(
        PipUiState(
            isSystemSupported = hasPipSystemFeature(),
            isAppOpsAllowed = isPipAllowedByAppOps()
        )
    )
    val state: StateFlow<PipUiState> = _state.asStateFlow()

    private var receiverRegistered = false

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != actionIntentName) return
            val cmd = PipActionCommand.fromWire(intent.getStringExtra(EXTRA_COMMAND)) ?: return
            handleRemoteCommand(cmd)
        }
    }

    fun registerControlReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(actionIntentName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(controlReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(controlReceiver, filter)
        }
        receiverRegistered = true
    }

    fun unregisterControlReceiver() {
        if (!receiverRegistered) return
        runCatching { context.unregisterReceiver(controlReceiver) }
        receiverRegistered = false
    }

    fun hasPipSystemFeature(): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    fun isPipAllowedByAppOps(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun updateLiveStatus(
        statusAr: String,
        completedSteps: Int,
        totalSteps: Int,
        isPaused: Boolean = _state.value.isPaused
    ) {
        _state.update {
            it.copy(
                activeStatusAr = statusAr,
                completedSteps = completedSteps.coerceAtLeast(0),
                totalSteps = totalSteps.coerceAtLeast(0),
                isPaused = isPaused,
                isSystemSupported = hasPipSystemFeature(),
                isAppOpsAllowed = isPipAllowedByAppOps()
            )
        }
    }

    fun onPipModeChanged(isInPipMode: Boolean) {
        _state.update {
            it.copy(
                isInPipMode = isInPipMode,
                fallbackReasonAr = if (isInPipMode) null else it.fallbackReasonAr
            )
        }
    }

    fun buildPipParams(
        width: Int = 16,
        height: Int = 9,
        autoEnter: Boolean = false
    ): PictureInPictureParams {
        val (safeW, safeH) = PipPolicyEngine.clampAspectRatio(width, height)
        val isPaused = _state.value.isPaused

        val toggleAction = RemoteAction(
            Icon.createWithResource(
                context,
                if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
            ),
            if (isPaused) "استئناف" else "إيقاف مؤقت",
            if (isPaused) "استئناف مهمة موسى AI" else "إيقاف مؤقت لمهمة موسى AI",
            buildCommandPendingIntent(PipActionCommand.TOGGLE_PAUSE, requestCode = 4101)
        )

        val stopAction = RemoteAction(
            Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
            "إيقاف",
            "إيقاف فوري للوكيل",
            buildCommandPendingIntent(PipActionCommand.STOP_AGENT, requestCode = 4102)
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(safeW, safeH))
            .setActions(listOf(toggleAction, stopAction))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    fun syncActivityPipParams(activity: Activity, isPipEnabledByUser: Boolean, hasActiveSession: Boolean) {
        if (!hasPipSystemFeature()) return
        val allowAuto = isPipEnabledByUser && hasActiveSession && isPipAllowedByAppOps()
        runCatching {
            activity.setPictureInPictureParams(buildPipParams(autoEnter = allowAuto))
        }
    }

    /**
     * يحاول الدخول الفعلي في PiP، وإذا رفض النظام أو تعذّر الإذن يعيد FallbackCapsule بوضوح.
     */
    fun enterPipIfEligible(
        activity: Activity,
        isPipEnabledByUser: Boolean,
        hasActiveSession: Boolean
    ): PipEnterOutcome {
        val decision = PipPolicyEngine.evaluateEligibility(
            hasSystemFeature = hasPipSystemFeature(),
            isAppOpsAllowed = isPipAllowedByAppOps(),
            isPipEnabledByUser = isPipEnabledByUser,
            hasActiveSession = hasActiveSession
        )
        return when (decision) {
            PipDecision.NotNeeded -> PipEnterOutcome.Skipped
            is PipDecision.FallbackToCapsule -> {
                _state.update { it.copy(isInPipMode = false, fallbackReasonAr = decision.reasonAr) }
                PipEnterOutcome.FallbackCapsule(decision.reasonAr)
            }
            PipDecision.Eligible -> {
                val entered = runCatching {
                    activity.enterPictureInPictureMode(buildPipParams(autoEnter = true))
                }.getOrDefault(false)
                if (entered) {
                    _state.update { it.copy(fallbackReasonAr = null) }
                    PipEnterOutcome.Entered
                } else {
                    val reason = "رفض مدير النوافذ دخول PiP حاليًا — تم التراجع للكبسولة العائمة."
                    _state.update { it.copy(isInPipMode = false, fallbackReasonAr = reason) }
                    PipEnterOutcome.FallbackCapsule(reason)
                }
            }
        }
    }

    internal fun handleRemoteCommand(command: PipActionCommand) {
        when (command) {
            PipActionCommand.TOGGLE_PAUSE -> {
                _state.update {
                    it.copy(
                        isPaused = !it.isPaused,
                        activeStatusAr = if (!it.isPaused) "متوقف مؤقتًا" else "جارٍ التنفيذ",
                        lastActionWire = command.wire
                    )
                }
            }
            PipActionCommand.STOP_AGENT -> {
                _state.update {
                    it.copy(
                        isPaused = false,
                        activeStatusAr = "تم الإيقاف الفوري",
                        lastActionWire = command.wire
                    )
                }
            }
        }
        onCommand(command)
    }

    private fun buildCommandPendingIntent(command: PipActionCommand, requestCode: Int): PendingIntent {
        val intent = Intent(actionIntentName)
            .setPackage(context.packageName)
            .putExtra(EXTRA_COMMAND, command.wire)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    companion object {
        const val EXTRA_COMMAND = "musa_pip_command"
    }
}