package com.musa.ai.debate

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// ============================================================================
// C-006 — DebateStopCostScreen: 3 stop buttons + states + cost + ceiling picker
// ----------------------------------------------------------------------------
// Number:       C-006
// Title:        DebateStopCostScreen — Compose UI: 3 stop buttons, stop
//               states, cost display, ceiling picker
// Path:         app/src/main/java/com/musa/ai/debate/DebateStopCostScreen.kt
// Problem:      Round 1 had no debate UI at all: the stop was one
//               requestStop() call and cost lived in a background guard.
//               ChatGPT (Round 1 critique, objections 2 and 3) required a
//               visible, controllable stop experience and a visible cost
//               experience: three separate buttons, states the owner can
//               read, confirmed vs unknown cost shown separately, and a
//               ceiling picked BEFORE starting with the caveat that it
//               cannot be guaranteed without provider cost data. A
//               low-importance foreground notification is not enough.
// Dependencies: androidx.compose:compose-bom:2024.09.00 (already in the
//               app), androidx.compose.material3:material3 (already in the
//               app, via the BOM), androidx.compose.ui:ui (already in the
//               app). C-004 DebateStopController, C-005 DebateCostTracker.
//               No new dependency.
// Integration:  1) Call DebateStopCostScreen() from the debate screen /
//               settings screen, passing the same DebateStopController
//               and DebateCostTracker instances the DebateOrchestrator
//               (C-001) was constructed with — never a second copy.
//               2) Wire onStopNow / onStopAfterRound / onPause to the
//               orchestrator's requestStopNow(), requestStopAfterRound()
//               and requestPause(). 3) Call onCeilingPicked only BEFORE
//               starting the loop; the picker shows CEILING_CAVEAT
//               verbatim. 4) The phone-control emergency stop is NOT on
//               this screen — it lives on the phone-control screen with
//               PhoneControlStopController (C-004).
// Test:         Paparazzi screenshot test (already in the app): render the
//               screen with stop state STOPPING_CURRENT_REQUEST and alert
//               UNKNOWN_COST_STOP and assert the three buttons, the
//               "جارٍ إيقاف الطلب الحالي…" line and the unknown-cost
//               alert are all visible. Unit test: ceiling text "abc" is
//               rejected with a message and never calls onCeilingPicked;
//               ceiling "1.5" calls onCeilingPicked(1.5).
// Security / performance note: This screen sends nothing anywhere and
//               stores nothing: it only reads StateFlow state and calls
//               the callbacks the caller supplied. The ceiling is a
//               Double parsed locally; invalid text is rejected, never
//               sent to the tracker. Recomposition is driven only by the
//               two StateFlows and the local text field.
// Impact (numbers): 3 stop buttons (was 1 ambiguous call); stop state
//               and cost alert are visible within 1 recomposition of the
//               state change (no polling); ceiling picker rejects 100% of
//               non-numeric input locally; 0 new dependencies.
// ============================================================================

/** Arabic text for a cost alert state, shown prominently on this screen. */
fun costAlertText(alert: CostAlertState): String = when (alert) {
    CostAlertState.NONE -> "لا يوجد تنبيه تكلفة."
    CostAlertState.ALARM -> "تنبيه: اقتربت التكلفة المؤكدة من السقف الذي اخترته."
    CostAlertState.UNKNOWN_COST_STOP ->
        "توقف: وصلت تكلفة غير معروفة من المزوّد. لن تبدأ طلبات سحابية جديدة حتى تقرر أنت."
    CostAlertState.CEILING_EXCEEDED ->
        "تم تجاوز السقف: التكلفة المؤكدة تجاوزت السقف الذي اخترته. توقفت الطلبات السحابية الجديدة."
}

/**
 * Debate stop + cost screen. The three stop buttons are separate on
 * purpose (C-004): Stop Now, Stop After Round, Pause. The cost card shows
 * confirmed and unknown cost separately, and the ceiling picker runs
 * BEFORE the loop starts, with the caveat shown verbatim.
 */
@Composable
fun DebateStopCostScreen(
    stopController: DebateStopController,
    costTracker: DebateCostTracker,
    onStopNow: () -> Unit,
    onStopAfterRound: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCeilingPicked: (Double?) -> Unit,
    onAllowOneCallAfterUnknownCost: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stopState by stopController.state.collectAsState()
    val costAlert by costTracker.alertState.collectAsState()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "النقاش المستمر — الإيقاف والتكلفة",
            style = MaterialTheme.typography.titleLarge
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            )
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(text = "الحالة: ${stopController.statusText()}", style = MaterialTheme.typography.bodyLarge)
                Text(text = "الوضع: ${stopState.name}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = "ملاحظة: إذا كان هناك طلب خارجي جارٍ، سيُنهي عمله أولاً ثم يتوقف — لا يمكن إلغاؤه في منتصف الطريق.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = onStopNow, modifier = Modifier.weight(1f)) {
                Text(text = "إيقاف الآن")
            }
            OutlinedButton(onClick = onStopAfterRound, modifier = Modifier.weight(1f)) {
                Text(text = "إيقاف بعد الجولة")
            }
            OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                Text(text = "إيقاف مؤقت")
            }
        }
        OutlinedButton(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
            Text(text = "استئناف")
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(text = "التكلفة", style = MaterialTheme.typography.titleMedium)
                Text(text = "المؤكدة: $${"%.4f".format(costTracker.confirmedTotalUsd())}")
                Text(text = "التراكمية المؤكدة: $${"%.4f".format(costTracker.cumulativeCostUsd())}")
                Text(text = "مكالمات بتكلفة مجهولة: ${costTracker.unknownCostCallCount()} (لم تُحسب ولم تُقدَّر)")
                Text(text = "السقف: ${costTracker.ceilingUsd()?.let { "$${it}" } ?: "بلا سقف"}")
                if (costAlert != CostAlertState.NONE) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = costAlertText(costAlert),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (costAlert == CostAlertState.UNKNOWN_COST_STOP) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = onAllowOneCallAfterUnknownCost) {
                        Text(text = "السماح بطلب واحد فقط ثم التوقف مجدداً")
                    }
                }
            }
        }
        CostCeilingPicker(onCeilingPicked = onCeilingPicked)
        Text(
            text = "زر إيقاف النقاش هنا يوقف النقاش فقط. زر إيقاف التحكم بالهاتف زر منفصل في شاشة التحكم بالهاتف.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

/**
 * Ceiling picker, used BEFORE the loop starts. Shows the caveat verbatim
 * (C-005) and rejects non-numeric or negative input locally.
 */
@Composable
fun CostCeilingPicker(
    onCeilingPicked: (Double?) -> Unit,
    modifier: Modifier = Modifier
) {
    var ceilingText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(text = "اختر سقف التكلفة قبل البدء", style = MaterialTheme.typography.titleMedium)
            Text(text = DebateCostTracker.CEILING_CAVEAT, style = MaterialTheme.typography.bodySmall)
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = ceilingText,
                onValueChange = { ceilingText = it },
                label = { Text(text = "السقف بالدولار (اتركه فارغاً بلا سقف)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            if (errorText != null) {
                Text(text = errorText!!, color = MaterialTheme.colorScheme.error)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = {
                    val trimmed = ceilingText.trim()
                    if (trimmed.isEmpty()) {
                        errorText = null
                        onCeilingPicked(null)
                        return@Button
                    }
                    val value = trimmed.toDoubleOrNull()
                    if (value == null || value < 0.0) {
                        errorText = "أدخل رقماً صحيحاً صفر أو أكثر، أو اترك الحقل فارغاً."
                    } else {
                        errorText = null
                        onCeilingPicked(value)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "حفظ السقف")
            }
        }
    }
}
