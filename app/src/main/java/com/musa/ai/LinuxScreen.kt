package com.musa.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Linux screen — UI wiring for the in-app Linux (PRoot) foundation.
 *
 * STAGE ONLY: status + terminal over [LinuxRuntime]. It wires what
 * stage 1 already provides and invents nothing:
 *  - Status comes from [LinuxRuntime.detect()] only, with its Arabic
 *    labels ([LinuxRuntimeStatus.arabicLabel] /
 *    [LinuxRuntimeStatus.arabicDescription]). Until a real proot
 *    binary AND a real complete rootfs are on disk, the honest state
 *    is "لينكس غير مثبّت" — this screen never claims otherwise.
 *  - Install uses the pinned rootfs ([LinuxRootfsPin], verified
 *    SHA-256) via [LinuxDownloader]: Range-resume download, hash
 *    gate before extract, cancel keeps .part. Runtime config
 *    defaults stay null by design; the pin is the only source.
 *  - Commands run only in [LinuxRuntimeState.Ready], via
 *    [LinuxRuntime.execute()] on Dispatchers.IO (never the main
 *    thread), with the runtime's own timeout and output cap.
 *  - Stop is best-effort in this stage: it cancels the coroutine
 *    job, which interrupts the worker thread — [runProcessCapped]
 *    destroys the process on interrupt, and the per-command timeout
 *    destroys it at the latest. There is no direct process handle
 *    yet; a cancellable execute() is a later-stage gap (see
 *    INTEGRATION_NOTES_LINUX.md).
 *  - Output shown on screen is capped (last 8000 chars) on top of
 *    the runtime's own 64 KiB capture cap.
 *
 * Destination: app/src/main/java/com/musa/ai/LinuxScreen.kt
 * (root package, same as LinuxRuntime.kt / LiveWindowScreen.kt).
 * No new dependencies. No rootfs URL or checksum anywhere here.
 */
@Composable
fun LinuxScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val runtime = remember { LinuxRuntime.fromContext(context) }
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf(runtime.detect()) }
    var command by remember { mutableStateOf("") }
    var outputLog by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var runJob by remember { mutableStateOf<Job?>(null) }
    var lastResult by remember { mutableStateOf<LinuxExecResult?>(null) }
    var installing by remember { mutableStateOf(false) }
    var installProgress by remember { mutableStateOf<LinuxInstallProgress?>(null) }
    var installError by remember { mutableStateOf<String?>(null) }
    var downloader by remember { mutableStateOf<LinuxDownloader?>(null) }

    // Re-detect on open (cheap stat calls, off the main thread).
    LaunchedEffect(Unit) {
        status = withContext(Dispatchers.IO) { runtime.detect() }
    }

    fun refreshStatus() {
        scope.launch {
            status = withContext(Dispatchers.IO) { runtime.detect() }
        }
    }

    val isReady = status.state == LinuxRuntimeState.Ready
    // Pinned source (LinuxRootfsPin): runtime defaults stay null by
    // design (tests assert that); install uses the verified pin.
    val downloadConfigured = LinuxRootfsPin.config.isDownloadConfigured
    val timeoutSeconds = runtime.config.defaultTimeoutMs / 1000

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("لينكس داخل التطبيق", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("رجوع") }
        }
        Text(
            "حالة لينكس الحقيقية على الجهاز، مع تثبيت من مصدر مثبّت البصمة.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))

        // -- Status card: detection only, Arabic labels from the runtime.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(status.arabicLabel, style = MaterialTheme.typography.titleMedium)
                Text(status.arabicDescription, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "أداة التشغيل (PRoot): " +
                        if (status.prootBinary != null) "موجودة" else "غير موجودة",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "اكتمال ملفات لينكس: " + if (status.rootfsComplete) "نعم" else "لا",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "مجلد لينكس: ${status.rootfsDir.absolutePath}",
                    style = MaterialTheme.typography.bodySmall
                )
                status.failureReason?.let { reason ->
                    Text(
                        "سبب الفشل: $reason",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { refreshStatus() }) { Text("تحديث الحالة") }
            }
        }
        Spacer(Modifier.height(12.dp))

        // -- Install: pinned Ubuntu rootfs via LinuxDownloader.
        // Download is Range-resumable, SHA-256 verified BEFORE extract;
        // cancel keeps the .part file for resume. Blocking work on IO.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("التثبيت", style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        isReady -> "لينكس مثبّت وجاهز."
                        installing -> when (installProgress?.phase) {
                            LinuxInstallPhase.Verifying -> "جارٍ التحقق من بصمة الملف…"
                            LinuxInstallPhase.Extracting -> "جارٍ فك ملفات لينكس…"
                            LinuxInstallPhase.Done -> "اكتمل التثبيت."
                            else -> {
                                val done = installProgress?.downloadedBytes ?: 0
                                val total = installProgress?.totalBytes
                                    ?: LinuxRootfsPin.SIZE_BYTES
                                "جارٍ التحميل: ${done / 1_000_000} من " +
                                    "${total / 1_000_000} ميجابايت"
                            }
                        }
                        else -> "سيتم تحميل نظام لينكس " +
                            "(${LinuxRootfsPin.SIZE_BYTES / 1_000_000} ميجابايت) " +
                            "والتحقق من بصمته (SHA-256) قبل التثبيت. " +
                            "يمكن الإيقاف والاستكمال لاحقًا."
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                if (installing) {
                    Spacer(Modifier.height(8.dp))
                    val p = installProgress
                    if (p != null && p.phase == LinuxInstallPhase.Downloading &&
                        p.totalBytes > 0
                    ) {
                        LinearProgressIndicator(
                            progress = { p.downloadedBytes.toFloat() / p.totalBytes },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                installError?.let { error ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(8.dp))
                if (installing) {
                    OutlinedButton(
                        onClick = { downloader?.cancel() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("إيقاف التحميل (يمكن الاستكمال)") }
                } else {
                    Button(
                        onClick = {
                            if (!downloadConfigured) return@Button
                            installing = true
                            installError = null
                            installProgress = null
                            val dl = LinuxDownloader(runtime)
                            downloader = dl
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        dl.install { progress ->
                                            installProgress = progress
                                        }
                                    }
                                } catch (e: Exception) {
                                    installError = e.message
                                        ?: "فشل تثبيت لينكس"
                                } finally {
                                    installing = false
                                    downloader = null
                                    status = withContext(Dispatchers.IO) {
                                        runtime.detect()
                                    }
                                }
                            }
                        },
                        enabled = downloadConfigured && !isReady,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (isReady) "لينكس مثبّت" else "تثبيت لينكس") }
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // -- Terminal: command input + run/stop, Ready only, off main thread.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("طرفية لينكس", style = MaterialTheme.typography.titleMedium)
                if (!isReady) {
                    Text(
                        "تشغيل الأوامر متاح فقط عندما تكون الحالة «لينكس جاهز».",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    label = { Text("أمر لينكس، مثال: uname -a") },
                    singleLine = true,
                    enabled = isReady && !running,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val cmd = command.trim()
                            if (cmd.isEmpty() || running || !isReady) return@Button
                            running = true
                            lastResult = null
                            outputLog += "\n$ $cmd\n"
                            runJob = scope.launch {
                                try {
                                    val result = withContext(Dispatchers.IO) {
                                        runtime.execute(
                                            cmd,
                                            timeoutMs = runtime.config.defaultTimeoutMs
                                        )
                                    }
                                    lastResult = result
                                    val shown = result.output.ifBlank {
                                        result.errorArabic ?: ""
                                    }
                                    outputLog += shown +
                                        "\n[خروج: ${result.exitCode ?: "—"}، " +
                                        "${result.durationMs} م.ث" +
                                        (if (result.timedOut) "، انتهت المهلة" else "") +
                                        (if (result.outputTruncated) "، اقتُطعت المخرجات" else "") +
                                        "]\n"
                                    if (outputLog.length > 8000) {
                                        outputLog = outputLog.takeLast(8000)
                                    }
                                } finally {
                                    running = false
                                    runJob = null
                                }
                            }
                        },
                        enabled = isReady && !running && command.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text("تشغيل") }
                    OutlinedButton(
                        onClick = {
                            // Best-effort stop (see KDoc): cancels the job;
                            // the worker thread is interrupted and the
                            // process is destroyed, at the latest by the
                            // per-command timeout below.
                            runJob?.cancel()
                            runJob = null
                            running = false
                            outputLog += "\n[تم طلب الإيقاف.]\n"
                        },
                        enabled = running,
                        modifier = Modifier.weight(1f)
                    ) { Text("إيقاف") }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "المهلة لكل أمر: $timeoutSeconds ثانية. " +
                        "PRoot بطيء (ptrace)، لا صلاحيات جذر حقيقية، لا systemd.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (running) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator()
                        Text("جارٍ تنفيذ الأمر…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                lastResult?.errorArabic?.let { error ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // -- Output view, capped (last 8000 chars; runtime caps at 64 KiB).
        if (outputLog.isNotBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    outputLog.takeLast(8000),
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { outputLog = "" }) { Text("مسح المخرجات") }
        }
    }
}
