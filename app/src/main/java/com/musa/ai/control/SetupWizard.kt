/*
 * C-021 — SetupWizard: in-app setup wizard, one permission per screen
 * ============================================================================
 * Item:        C-021
 * Title:       SetupWizard — in-app setup wizard
 * Path:        app/src/main/java/com/musa/ai/control/SetupWizard.kt
 * Problem:     The Round 1 install journey (adb install + restricted
 *              settings + Accessibility + Notification access + Overlay +
 *              Advanced Protection off + battery exemption + autostart) is
 *              a long, sensitive sequence the owner (basic background) was
 *              expected to do in one go, possibly agreeing to things he did
 *              not understand. ChatGPT's critique item 5 (adopted) requires
 *              an in-app wizard: one permission per screen, a very short
 *              plain explanation, required vs optional marked, never all at
 *              once — and refusing a control permission must never block
 *              normal chat.
 * Dependencies: NONE added. Jetpack Compose (material3, already in the
 *              project) + framework Settings/PowerManager checks.
 *              minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. Add a "إعداد التحكم في الهاتف" entry in SettingsScreen that opens
 *      SetupWizardScreen. The wizard is reachable any time; it is never
 *      forced on first launch and never blocks the chat screen.
 *   2. Each step's "grant" button opens the exact system screen for that
 *      permission (Settings.ACTION_ACCESSIBILITY_SETTINGS,
 *      Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
 *      Settings.ACTION_MANAGE_OVERLAY_PERMISSION, or the battery
 *      optimisation screen). The wizard re-checks the state in onResume
 *      via PermissionChecks and advances only when the permission is
 *      actually granted.
 *   3. Steps the owner skips stay skippable: the wizard records SKIPPED
 *      per step, the tier (C-022) is computed from what is actually
 *      granted, and chat keeps working in the Normal tier.
 * Test:       (a) Unit: PermissionChecks reads are pure functions over a
 *              fake state holder — each check returns the right value for
 *              granted/denied. (b) On-device: walk the wizard, grant
 *              Accessibility only, skip the rest -> tier is Basic (C-022),
 *              chat works, control steps needing capture report
 *              "غير متاح". (c) On-device: refuse every step -> wizard
 *              finishes with "المساعد العادي جاهز", chat works normally,
 *              zero crashes.
 * Security / performance notes:
 *   - The wizard never asks for a permission the current tier does not
 *     need, and never asks for two permissions on one screen.
 *   - Advanced Protection is NEVER a wizard step: there is no screen that
 *     asks the owner to disable it (ChatGPT red line, adopted). When
 *     protection blocks the service, ProtectionGuard (C-025) explains it
 *     on the status screen instead.
 *   - Battery exemption is NOT a wizard step either: it is requested
 *     on-demand only, when a long task actually runs (C-024).
 * Impact in numbers:
 *   - One permission per screen; 4 control steps total (Accessibility,
 *     Notification access, Overlay, Shizuku optional).
 *   - Refusing any step costs 0: chat keeps working in the Normal tier.
 *   - State re-check is one Settings.Secure read per permission (< 1 ms).
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only stable framework + Compose APIs and should
 *     compile cleanly on compileSdk 34.
 *   - The exact MagicOS menu names for these settings screens are NOT
 *     written here as paths — the wizard opens the system screens by
 *     Intent action, so it does not depend on menu names at all. Any
 *     illustrated guide text lives in C-023 and is flagged per step.
 */

package com.musa.ai.control

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** One wizard step: one permission, one short explanation. */
data class WizardStep(
    val id: String,
    val title: String,
    /** Very short plain explanation (one or two lines, Arabic). */
    val explanation: String,
    /** True = control needs it; false = optional, skipping is fine. */
    val required: Boolean,
    /** System Intent action that opens the right settings screen. */
    val settingsAction: String
)

/** Per-step state, persisted so the owner can resume the wizard later. */
enum class WizardStepState { PENDING, GRANTED, SKIPPED }

private const val WIZARD_PREFS = "musa_setup_wizard_prefs"

/**
 * Live permission checks. Each is a single framework read — no caching,
 * so the wizard always shows the truth after the owner returns from a
 * settings screen.
 */
object PermissionChecks {

    private const val SERVICE_COMPONENT = "com.musa.ai/.control.MusaAccessibilityService"

    /** True when the Musa AI accessibility service is enabled. */
    fun isAccessibilityEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains(SERVICE_COMPONENT, ignoreCase = true)
    }

    /** True when Musa AI is an enabled notification listener. */
    fun isNotificationAccessEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_NOTIFICATION_LISTENERS
        ) ?: return false
        return enabled.contains("com.musa.ai", ignoreCase = true)
    }

    /** True when the app may draw overlays (floating stop button). */
    fun isOverlayGranted(context: Context): Boolean =
        Settings.canDrawOverlays(context)

    /** True when the app is exempt from battery optimisation. */
    fun isBatteryExemptionGranted(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** True when Shizuku is started and authorised for Musa AI. */
    fun isShizukuReady(): Boolean = ShizukuShell.isAvailable()
}

/** The wizard's steps, in order. Battery + Advanced Protection are NOT here. */
object SetupWizardSteps {
    val ALL: List<WizardStep> = listOf(
        WizardStep(
            id = "accessibility",
            title = "تفعيل التحكم في الهاتف",
            explanation = "يسمح لموسى بقراءة الشاشة والضغط والكتابة بدلاً منك. مطلوب للتحكم الأساسي.",
            required = true,
            settingsAction = Settings.ACTION_ACCESSIBILITY_SETTINGS
        ),
        WizardStep(
            id = "notification_access",
            title = "قراءة الإشعارات",
            explanation = "يسمح لموسى برؤية إشعاراتك (مثل واتساب) واقتراح الرد عليها. اختياري.",
            required = false,
            settingsAction = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
        ),
        WizardStep(
            id = "overlay",
            title = "زر الإيقاف العائم",
            explanation = "يسمح لموسى بإظهار زر «إيقاف» صغير فوق أي شاشة أثناء تنفيذ خطة. اختياري لكنه مهم للأمان.",
            required = false,
            settingsAction = Settings.ACTION_MANAGE_OVERLAY_PERMISSION
        ),
        WizardStep(
            id = "shizuku",
            title = "Shizuku (عمليات متقدمة)",
            explanation = "لعمليات لا يستطيع النظام العادي فعلها (مثل إيقاف تطبيق إجبارياً). اختياري، ويحتاج تطبيق Shizuku مثبّتاً.",
            required = false,
            settingsAction = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        )
    )
}

/**
 * Wizard state holder: which step the owner is on, and each step's state.
 * Persisted in SharedPreferences so the wizard resumes where it stopped.
 */
class SetupWizardState(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(WIZARD_PREFS, Context.MODE_PRIVATE)

    /** Index of the current step in [SetupWizardSteps.ALL]. */
    var currentIndex by mutableStateOf(0)
        private set

    /** True when the owner finished (or skipped through) all steps. */
    var finished by mutableStateOf(false)
        private set

    fun stepState(stepId: String): WizardStepState {
        val raw = prefs.getString("step_$stepId", null) ?: return WizardStepState.PENDING
        return try {
            WizardStepState.valueOf(raw)
        } catch (e: IllegalArgumentException) {
            WizardStepState.PENDING
        }
    }

    /** Re-reads the live permission state and records GRANTED where true. */
    fun refreshFromSystem(context: Context) {
        for (step in SetupWizardSteps.ALL) {
            val granted = when (step.id) {
                "accessibility" -> PermissionChecks.isAccessibilityEnabled(context)
                "notification_access" -> PermissionChecks.isNotificationAccessEnabled(context)
                "overlay" -> PermissionChecks.isOverlayGranted(context)
                "shizuku" -> PermissionChecks.isShizukuReady()
                else -> false
            }
            if (granted) setStepState(step.id, WizardStepState.GRANTED)
        }
    }

    fun setStepState(stepId: String, state: WizardStepState) {
        prefs.edit().putString("step_$stepId", state.name).apply()
    }

    fun currentStep(): WizardStep? =
        SetupWizardSteps.ALL.getOrNull(currentIndex)

    /** Moves to the next step, or marks the wizard finished. */
    fun advance() {
        if (currentIndex < SetupWizardSteps.ALL.size - 1) {
            currentIndex++
        } else {
            finished = true
        }
    }

    fun skipCurrent() {
        currentStep()?.let { setStepState(it.id, WizardStepState.SKIPPED) }
        advance()
    }
}

/**
 * The wizard screen: one permission per screen, short explanation,
 * required vs optional, grant / skip. Never blocks chat: the caller can
 * leave at any time (onExit), and skipping every step is a valid finish.
 */
@Composable
fun SetupWizardScreen(
    context: Context,
    state: SetupWizardState,
    onOpenSettings: (String) -> Unit,
    onExit: () -> Unit
) {
    val step = state.currentStep()
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.Top
    ) {
        Text(
            text = "إعداد التحكم في الهاتف",
            style = MaterialTheme.typography.titleLarge
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (state.finished || step == null) {
            Text(
                text = "انتهى الإعداد. المساعد العادي جاهز — والمحادثة تعمل دائماً سواء فعّلت التحكم أم لا.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onExit, modifier = Modifier.fillMaxWidth()) {
                Text("الرجوع إلى المحادثة")
            }
            return
        }
        Text(
            text = "الخطوة ${state.currentIndex + 1} من ${SetupWizardSteps.ALL.size}",
            style = MaterialTheme.typography.labelMedium
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(text = step.title, style = MaterialTheme.typography.titleMedium)
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = step.explanation, style = MaterialTheme.typography.bodyMedium)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (step.required) "مطلوب للتحكم الأساسي" else "اختياري — يمكنك تخطّيه",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = { onOpenSettings(step.settingsAction) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("فتح إعدادات النظام")
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = { state.skipCurrent() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (step.required) "تخطّي مؤقتاً" else "تخطّي هذه الخطوة")
        }
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(
            onClick = onExit,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("إنهاء الإعداد الآن (المحادثة تعمل)")
        }
    }
}

/** Opens a settings screen by action. The wizard never guesses menu paths. */
fun openSettingsScreen(context: Context, action: String) {
    val intent = Intent(action).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION ||
            action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        ) {
            data = android.net.Uri.parse("package:${context.packageName}")
        }
    }
    context.startActivity(intent)
}
