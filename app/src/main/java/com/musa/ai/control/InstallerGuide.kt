/*
 * C-023 — InstallerGuide: permission-status screen + PC installer guide
 * ============================================================================
 * Item:        C-023
 * Title:       InstallerGuide — permission-status screen + installer guide
 * Path:        app/src/main/java/com/musa/ai/control/InstallerGuide.kt
 * Problem:     `adb install -r` is a programmer's command, not an owner's
 *              install flow (ChatGPT critique item 8, adopted). The owner
 *              needs: a simple PC installer / illustrated guide, a
 *              "check phone connection" button, an "install/update Musa AI"
 *              button, and a screen showing each permission's state — with
 *              MagicOS-specific steps that say plainly whether each step
 *              was verified on this device or not. Round 1 §9.3 gave menu
 *              paths from standard Android/MagicOS layouts without
 *              on-device confirmation; this file carries that uncertainty
 *              in the data itself (verified flag per step) instead of
 *              hiding it.
 * Dependencies: NONE added. Jetpack Compose (material3, already in the
 *              project) + framework permission checks (C-021).
 *              minSdk 26, targetSdk 34.
 * Integration steps:
 *   1. Add a "حالة الصلاحيات ودليل التثبيت" entry in SettingsScreen that
 *      opens PermissionStatusScreen. It reads live state via
 *      checkPhoneConnection() every time it opens (no cached states).
 *   2. "تحقق من اتصال الهاتف" runs checkPhoneConnection() and shows one
 *      row per check (Accessibility / overlay / notifications / Shizuku /
 *      capture) with ON/OFF + what to do next.
 *   3. "تثبيت أو تحديث Musa AI" is a callback the app wires: on the
 *      owner's computer it runs the PC installer script (guide data
 *      below); in the app it opens the APK the owner already downloaded.
 *      The app never silently installs anything itself.
 *   4. The illustrated guide is DATA (GuideStep list): the UI renders
 *      each step with its verified/unverified badge. When a step is
 *      verified on the device, flip its flag here and note how.
 * Test:       (a) Unit: every GuideStep has non-blank title + body and an
 *              explicit verified flag; no step claims verified=true
 *              without a verificationNote. (b) On-device: with
 *              Accessibility off, the status screen shows it OFF with the
 *              exact next action; after enabling it and reopening, it
 *              shows ON. (c) On-device: "check phone connection" with
 *              Shizuku not started reports Shizuku OFF (not a crash).
 * Security / performance notes:
 *   - The guide never asks the owner to disable a protection setting.
 *     The Advanced Protection row explains the blocked state (C-025)
 *     and offers manual ADB control — it never offers "turn it off".
 *   - The PC installer script in the guide data installs the APK and
 *     grants only the overlay permission via adb; Accessibility and
 *     Notification access cannot be granted by ADB and are always
 *     manual owner steps.
 *   - Status checks are a handful of framework reads (< 10 ms total);
 *     the screen re-checks on open, never polls.
 * Impact in numbers:
 *   - 1 status screen, 6 live checks, 0 cached states.
 *   - PC installer: 3 adb commands (install + overlay grant + verify).
 *   - Guide: 7 steps, each labelled verified or not — 0 invented paths.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - NO MagicOS menu path in this file is marked verified: the exact
 *     menu names for autostart / app launch / "Allow restricted
 *     settings" on this MagicOS 11 build were never confirmed on the
 *     device (Round 1 §12 item 4, still open). The guide therefore opens
 *     system screens by Intent action wherever possible and flags the
 *     rest as unverified.
 *   - No Gradle build was run in this round and no on-device test was run.
 */

package com.musa.ai.control

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** One illustrated-guide step, with its verification state in the data. */
data class GuideStep(
    val title: String,
    val body: String,
    /** True ONLY when this exact step was confirmed on this device. */
    val verifiedOnDevice: Boolean,
    /** How it was verified, or what still needs checking. */
    val verificationNote: String
)

/** One live permission/connection check, for the status screen. */
data class ConnectionCheck(
    val name: String,
    val granted: Boolean,
    /** What to do next when not granted (plain Arabic). */
    val nextAction: String
)

/** Result of "check phone connection": one row per check. */
data class ConnectionCheckResult(
    val checks: List<ConnectionCheck>,
    val checkedAtMs: Long = System.currentTimeMillis()
) {
    val allGranted: Boolean get() = checks.all { it.granted }
    val grantedCount: Int get() = checks.count { it.granted }
}

/** The installer guide: data the UI shows, never hidden prose. */
object InstallerGuide {

    /** PC installer script (shown to the owner, run on his computer). */
    const val PC_INSTALLER_SCRIPT: String =
        "adb install -r app-debug.apk\n" +
            "adb shell pm grant com.musa.ai android.permission.SYSTEM_ALERT_WINDOW\n" +
            "adb shell dumpsys accessibility | findstr com.musa.ai"

    /** Illustrated install guide. Every step carries its verification flag. */
    val GUIDE_STEPS: List<GuideStep> = listOf(
        GuideStep(
            title = "ثبّت التطبيق من الكمبيوتر",
            body = "من الكمبيوتر، نفّذ: adb install -r app-debug.apk (أو استخدم زر «تثبيت أو تحديث» إن كان متاحاً).",
            verifiedOnDevice = true,
            verificationNote = "نفس أمر التثبيت المستخدم في build52/build61 على هذا الجهاز."
        ),
        GuideStep(
            title = "افتح التطبيق مرة واحدة",
            body = "افتح Musa AI مرة واحدة بعد التثبيت حتى يسجّل خدماته.",
            verifiedOnDevice = true,
            verificationNote = "خطوة عادية بعد كل تثبيت جانبي على هذا الجهاز."
        ),
        GuideStep(
            title = "فعّل «السماح بالإعدادات المقيّدة» إن لزم",
            body = "إن كان زر تفعيل الوصول معطّلاً (رمادياً): افتح معلومات التطبيق من الإعدادات، اضغط ⋮، ثم «السماح بالإعدادات المقيّدة» وأكّد.",
            verifiedOnDevice = false,
            verificationNote = "مسار قياسي في أندرويد 13+؛ لم يُؤكَّد اسمه/مكانه في قائمة MagicOS 11 على هذا الجهاز بعد."
        ),
        GuideStep(
            title = "فعّل الوصول (Accessibility)",
            body = "من معالج الإعداد داخل التطبيق (خطوة واحدة في كل شاشة)، أو: الإعدادات ← إمكانية الوصول ← Musa AI ← تشغيل.",
            verifiedOnDevice = false,
            verificationNote = "المعالج يفتح الشاشة عبر Intent؛ اسم القائمة في MagicOS 11 لم يُؤكَّد على الجهاز بعد."
        ),
        GuideStep(
            title = "فعّل قراءة الإشعارات (اختياري)",
            body = "لقراءة إشعارات واتساب وغيرها والرد عليها: الإعدادات ← الإشعارات ← الوصول للإشعارات ← Musa AI ← تشغيل.",
            verifiedOnDevice = false,
            verificationNote = "اسم القائمة في MagicOS 11 لم يُؤكَّد على الجهاز بعد."
        ),
        GuideStep(
            title = "اسمح بالرسم فوق التطبيقات (زر الإيقاف)",
            body = "لظهور زر «إيقاف» العائم أثناء تنفيذ خطة: الإعدادات ← التطبيقات ← Musa AI ← الرسم فوق التطبيقات ← سماح. أو عبر adb: pm grant للصلاحية.",
            verifiedOnDevice = false,
            verificationNote = "اسم القائمة في MagicOS 11 لم يُؤكَّد على الجهاز بعد؛ أمر adb مؤكد."
        ),
        GuideStep(
            title = "التشغيل التلقائي بعد إعادة التشغيل (اختياري)",
            body = "لتعمل الخدمة بعد إعادة تشغيل الهاتف: الإعدادات ← التطبيقات ← Musa AI ← السماح بالتشغيل التلقائي / العمل في الخلفية.",
            verifiedOnDevice = false,
            verificationNote = "أسماء قوائم MagicOS 11 للتشغيل التلقائي تختلف بين الإصدارات ولم تُؤكَّد على هذا الجهاز."
        )
    )

    /** Runs every live check once and returns one row per check. */
    fun checkPhoneConnection(context: Context): ConnectionCheckResult {
        val accessibilityOn = PermissionChecks.isAccessibilityEnabled(context)
        val overlayOn = PermissionChecks.isOverlayGranted(context)
        val notificationsOn = PermissionChecks.isNotificationAccessEnabled(context)
        val shizukuOn = PermissionChecks.isShizukuReady()
        val captureReady = CaptureSessionResult.isGranted()
        val protection = ProtectionGuard.assess(context)
        val checks = listOf(
            ConnectionCheck(
                "خدمة التحكم (Accessibility)",
                accessibilityOn,
                "افتح معالج الإعداد وفعّل «تفعيل التحكم في الهاتف»."
            ),
            ConnectionCheck(
                "زر الإيقاف العائم (الرسم فوق التطبيقات)",
                overlayOn,
                "من معالج الإعداد: خطوة «زر الإيقاف العائم»."
            ),
            ConnectionCheck(
                "قراءة الإشعارات",
                notificationsOn,
                "من معالج الإعداد: خطوة «قراءة الإشعارات» (اختياري)."
            ),
            ConnectionCheck(
                "Shizuku (عمليات متقدمة)",
                shizukuOn,
                "ثبّت تطبيق Shizuku وشغّله مرة واحدة، ثم وافق على Musa AI فيه (اختياري)."
            ),
            ConnectionCheck(
                "قراءة الشاشة (التقاط)",
                captureReady,
                "فعّل التحكم الموسّع من معالج الإعداد ثم اسمح بالتقاط عند الطلب."
            ),
            ConnectionCheck(
                "حماية الجهاز لا تحجب التحكم",
                !protection.blocksControl,
                "ميزة التحكم غير متاحة مع إعدادات الحماية الحالية — المحادثة تعمل، والتحكم اليدوي عبر ADB بديل متاح."
            )
        )
        return ConnectionCheckResult(checks)
    }
}

/**
 * Permission-status screen: live rows + "check connection" + "install/update"
 * + the illustrated guide with verified/unverified badges. The install
 * action is a callback the app wires (it never installs silently).
 */
@Composable
fun PermissionStatusScreen(
    context: Context,
    onInstallUpdateRequested: () -> Unit,
    onOpenWizard: () -> Unit
) {
    var result by remember { mutableStateOf(InstallerGuide.checkPhoneConnection(context)) }
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.Top
    ) {
        Text(text = "حالة الصلاحيات", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "مفعّل ${result.grantedCount} من ${result.checks.size} — المحادثة تعمل دائماً بغض النظر عن هذه الحالة.",
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(modifier = Modifier.height(12.dp))
        for (check in result.checks) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(text = check.name, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = if (check.granted) "مفعّل ✓" else "غير مفعّل",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (check.granted) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
                )
            }
            if (!check.granted) {
                Text(text = check.nextAction, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
        Button(
            onClick = { result = InstallerGuide.checkPhoneConnection(context) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("تحقق من اتصال الهاتف")
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onInstallUpdateRequested,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("تثبيت أو تحديث Musa AI")
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onOpenWizard,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("فتح معالج الإعداد")
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(text = "دليل التثبيت المصوّر", style = MaterialTheme.typography.titleMedium)
        for ((index, step) in InstallerGuide.GUIDE_STEPS.withIndex()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(text = "${index + 1}. ${step.title}", style = MaterialTheme.typography.bodyMedium)
            Text(text = step.body, style = MaterialTheme.typography.bodySmall)
            Text(
                text = if (step.verifiedOnDevice) "✓ مؤكدة على هذا الجهاز: ${step.verificationNote}"
                else "⚠️ لم تُؤكَّد على هذا الجهاز بعد: ${step.verificationNote}",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}
