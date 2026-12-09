package com.musa.ai

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.musa.ai.debate.DebateIntegration
import com.musa.ai.debate.DebateMode
import com.musa.ai.debate.DebateStatus
import com.musa.ai.debate.DebateStopCostScreen
import com.musa.ai.debate.InAppCriticClient
import com.musa.ai.debate.PauseReason

/**
 * Round 7 — Debate screen («المناظرة»).
 *
 * Thin UI over the existing debate package (C-001…C-010). This screen
 * constructs NOTHING: it reads the single installation from
 * [DebateIntegration.current] so the stop buttons, cost tracker and
 * mode selector it shows are the exact instances the loop reads.
 *
 * Mahmoud's rule (2026-12-08, standing): the debate loop is infinite
 * and stops ONLY by his explicit stop control. Consequences baked in
 * here:
 *  - Leaving this screen (back arrow, system Back, drawer switch)
 *    NEVER stops, pauses or cancels the loop. There is deliberately
 *    no DisposableEffect / onDispose stop hook in this file.
 *  - The only stop paths are the three buttons inside
 *    [DebateStopCostScreen] (Stop Now / Stop After Round / Pause),
 *    bound via [DebateIntegration.stopActions] to the orchestrator.
 *  - Starting is also explicit: the loop starts only when Mahmoud
 *    taps «ابدأ المناظرة» — opening the screen never auto-starts it.
 *
 * Honest not-installed state: until MusaApplication calls
 * DebateIntegration.install(...) with a real middleman config (see
 * INTEGRATION_NOTES.md), current() is null and this screen says so
 * plainly instead of showing dead buttons.
 */
@Composable
fun DebateScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val installation = remember { DebateIntegration.current() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "رجوع"
                )
            }
            Text(
                text = "المناظرة",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        }

        if (installation == null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "المناظرة غير مفعّلة بعد",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "محرك المناظرة موجود داخل التطبيق، لكن تفعيله " +
                            "لم يكتمل في هذا التشغيل. أعد فتح التطبيق، وإن " +
                            "استمرت الرسالة فالمناظرة متوقفة بأمان ولن يبدأ " +
                            "أي نقاش ولن تُصرف أي تكلفة.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            return@Column
        }

        val orchestrator = installation.orchestrator
        val status by orchestrator.status.collectAsState()
        val round by orchestrator.roundCounter.collectAsState()
        val pauseReason by orchestrator.pauseReason.collectAsState()
        val selectedMode by installation.modeSelector.selectedMode.collectAsState()
        var modeSwitchRejected by remember { mutableStateOf(false) }

        // ---- Live status card -------------------------------------------
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "حالة المناظرة: ${debateStatusText(status)}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "الجولة الحالية: $round")
                if (status == DebateStatus.PAUSED && pauseReason != PauseReason.NONE) {
                    Text(
                        text = "سبب الإيقاف المؤقت: ${pauseReasonText(pauseReason)}",
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "المناظرة مستمرة ولا تتوقف إلا بزر الإيقاف منك. " +
                        "الخروج من هذه الشاشة لا يوقفها.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "النقاد: Gemini السحابي + النموذج المحلي على الجهاز " +
                        "(Qwen المحلي) — بدون خادم وسيط. يحتاج مفتاح Gemini " +
                        "في الإعدادات ونموذجاً محلياً محمّلاً.",
                    style = MaterialTheme.typography.bodySmall
                )
                (installation.criticClient as? InAppCriticClient)?.let { inApp ->
                    Text(
                        text = "طلبات Gemini السحابية في هذا التشغيل: " +
                            "${inApp.cloudCallsUsed()} / ${inApp.maxCloudRequestsPerRun}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // ---- Mode selector (C-008) --------------------------------------
        // CONTINUOUS is the owner-ordered default. selectMode() returns
        // false mid-run; we surface that instead of silently ignoring.
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                text = "وضع المناظرة",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = selectedMode == DebateMode.CONTINUOUS,
                    onClick = {
                        modeSwitchRejected =
                            !installation.modeSelector.selectMode(DebateMode.CONTINUOUS)
                    },
                    label = { Text("مستمر") }
                )
                FilterChip(
                    selected = selectedMode == DebateMode.BATCH,
                    onClick = {
                        modeSwitchRejected =
                            !installation.modeSelector.selectMode(DebateMode.BATCH)
                    },
                    label = { Text("دفعة محددة") }
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = installation.modeSelector.describe(selectedMode),
                style = MaterialTheme.typography.bodySmall
            )
            if (modeSwitchRejected) {
                Text(
                    text = "لا يمكن تبديل الوضع أثناء التشغيل — أوقف المناظرة أولاً ثم بدّل.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        // ---- Explicit start (Mahmoud's tap only) ------------------------
        // Shown when the loop is not running. After a stop, resume() is
        // a deliberate no-op in the orchestrator, so a fresh explicit
        // start is the honest restart path.
        if (status == DebateStatus.IDLE ||
            status == DebateStatus.STOPPED ||
            status == DebateStatus.BATCH_COMPLETE
        ) {
            Button(
                onClick = {
                    installation.modeSelector.markRunning(true)
                    DebateIntegration.startDebate(context, selectedMode)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text("ابدأ المناظرة")
            }
        }

        // ---- Stop + cost (C-004/C-005/C-006), same instances ------------
        val actions = remember { DebateIntegration.stopActions() }
        DebateStopCostScreen(
            stopController = installation.stopController,
            costTracker = installation.costTracker,
            onStopNow = {
                actions.stopNow()
                installation.modeSelector.markRunning(false)
            },
            onStopAfterRound = {
                actions.stopAfterRound()
                installation.modeSelector.markRunning(false)
            },
            onPause = actions.pause,
            onResume = actions.resume,
            onCeilingPicked = { installation.costTracker.pickCeiling(it) },
            onAllowOneCallAfterUnknownCost = {
                installation.costTracker.acknowledgeUnknownCost(true)
            }
        )

        Spacer(modifier = Modifier.height(24.dp))
    }
}

private fun debateStatusText(status: DebateStatus): String = when (status) {
    DebateStatus.IDLE -> "لم تبدأ بعد"
    DebateStatus.RUNNING -> "تعمل الآن"
    DebateStatus.PAUSED -> "متوقفة مؤقتاً"
    DebateStatus.STOPPING -> "جارٍ الإيقاف…"
    DebateStatus.STOPPED -> "متوقفة — تم حفظ آخر نتيجة"
    DebateStatus.BATCH_COMPLETE -> "انتهت الدفعة المحددة"
}

private fun pauseReasonText(reason: PauseReason): String = when (reason) {
    PauseReason.NONE -> "لا يوجد"
    PauseReason.COST_CEILING -> "وصلت التكلفة إلى السقف الذي اخترته"
    PauseReason.UNKNOWN_COST -> "وصلت تكلفة غير معروفة من المزوّد"
    PauseReason.NETWORK_LOST -> "انقطع الاتصال بالشبكة"
    PauseReason.BATTERY_LOW -> "البطارية منخفضة"
    PauseReason.OVERHEAT -> "حرارة الهاتف مرتفعة"
    PauseReason.OWNER_PAUSE -> "أوقفتها أنت مؤقتاً"
    PauseReason.FOREGROUND_WINDOW -> "انتهت نافذة التشغيل الأمامية، وستُستأنف بعد فترة التهدئة"
}
