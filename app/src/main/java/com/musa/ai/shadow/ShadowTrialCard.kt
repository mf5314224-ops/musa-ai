package com.musa.ai.shadow

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Suggestion UI + approval gate for the shadow trial.
 *
 * Honesty label is always visible: this is a local text model reading
 * accessibility-tree text — NOT Sico-GUI, NOT screenshot vision.
 * Blocked suggestions render with no approve button. Stop is always
 * reachable while a trial is running.
 *
 * Wiring (one place, for whoever owns MainActivity at merge time):
 * construct a [ShadowTrialController] with
 * [AccessibilityShadowScreenSource], [LocalCatalogShadowClient] and
 * [GuardedShadowStepExecutor] over the existing guarded executor, then
 * place `ShadowTrialCard(controller)` on a settings/home surface.
 * This stage deliberately does not edit MainActivity/send routing.
 */
@Composable
fun ShadowTrialCard(
    controller: ShadowTrialController,
    modifier: Modifier = Modifier
) {
    val state by controller.state.collectAsState()
    val history by controller.history.collectAsState()
    val scope = rememberCoroutineScope()
    var taskText by remember { mutableStateOf("") }

    Card(modifier = modifier.fillMaxWidth().padding(14.dp).testTag("shadow-trial-card")) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "تجربة الظل — اقترح فقط وأنا أوافق",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = controller.modelLabelAr +
                    ". النموذج يقترح خطوة واحدة بس، ومفيش حاجة بتتنفذ غير بموافقتك على كل خطوة. " +
                    "ممنوع في التجربة: إرسال، حذف، دفع، كلمات سر، رموز تحقق، محادثات خاصة. " +
                    "مفيش لقطات شاشة بتتاخد أو بتتبعت لأي مكان.",
                style = MaterialTheme.typography.bodySmall
            )

            when (val current = state) {
                is ShadowTrialState.Idle -> {
                    OutlinedTextField(
                        value = taskText,
                        onValueChange = { taskText = it },
                        label = { Text("المهمة — مثال: افتح الساعة") },
                        modifier = Modifier.fillMaxWidth().testTag("shadow-task-input"),
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                controller.start(taskText)
                                controller.requestNextStep()
                            }
                        },
                        modifier = Modifier.testTag("shadow-start")
                    ) { Text("ابدأ واقترح أول خطوة") }
                }

                is ShadowTrialState.Suggesting -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator()
                        Text("النموذج المحلي بيفكر في خطوة واحدة…")
                    }
                    StopButton { scope.launch { controller.stop() } }
                }

                is ShadowTrialState.AwaitingApproval -> {
                    val suggestion = current.suggestion
                    Text(
                        text = "خطوة ${suggestion.stepIndex + 1} من ${ShadowTrialLimits.MAX_STEPS} — المقترح:",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = suggestion.summaryAr(),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("shadow-suggestion-summary")
                    )
                    Text(
                        text = "السبب: ${suggestion.reasonAr}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { scope.launch { controller.approve() } },
                            modifier = Modifier.testTag("shadow-approve")
                        ) { Text("موافق — نفّذ الخطوة دي بس") }
                        OutlinedButton(
                            onClick = { scope.launch { controller.reject() } },
                            modifier = Modifier.testTag("shadow-reject")
                        ) { Text("لأ — ما تنفذش") }
                    }
                    StopButton { scope.launch { controller.stop() } }
                }

                is ShadowTrialState.BlockedShown -> {
                    Text(
                        text = "الاقتراح اتمنع بأمان:",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    current.suggestion?.let {
                        Text(it.summaryAr(), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        text = current.reasonAr,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("shadow-blocked-reason")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { scope.launch { controller.requestNextStep() } },
                            modifier = Modifier.testTag("shadow-next-after-block")
                        ) { Text("اقترح خطوة تانية") }
                        StopButton { scope.launch { controller.stop() } }
                    }
                }

                is ShadowTrialState.Executing -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator()
                        Text("بنفّذ الخطوة اللي وافقت عليها بس…")
                    }
                }

                is ShadowTrialState.StepFinished -> {
                    Text(
                        text = current.record.resultAr,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("shadow-step-result")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { scope.launch { controller.requestNextStep() } },
                            modifier = Modifier.testTag("shadow-next")
                        ) { Text("اقترح الخطوة اللي بعدها") }
                        StopButton { scope.launch { controller.stop() } }
                    }
                }

                is ShadowTrialState.Finished -> {
                    Text(current.reasonAr, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(
                        onClick = { scope.launch { controller.start(taskText) } },
                        modifier = Modifier.testTag("shadow-restart")
                    ) { Text("تجربة جديدة") }
                }

                is ShadowTrialState.Failed -> {
                    Text(
                        text = current.reasonAr,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("shadow-failed-reason")
                    )
                    OutlinedButton(
                        onClick = { scope.launch { controller.start(taskText) } },
                        modifier = Modifier.testTag("shadow-retry")
                    ) { Text("حاول تاني") }
                }
            }

            if (history.isNotEmpty()) {
                Text("سجل التجربة:", style = MaterialTheme.typography.titleSmall)
                history.forEach { record ->
                    Text(
                        text = "${record.stepIndex + 1}. ${record.summaryAr} — " +
                            "${decisionLabelAr(record.decision)}: ${record.resultAr}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

@Composable
private fun StopButton(onStop: () -> Unit) {
    OutlinedButton(
        onClick = onStop,
        modifier = Modifier.testTag("shadow-stop")
    ) { Text("وقف التجربة فورًا") }
}

private fun decisionLabelAr(decision: ShadowStepDecision): String = when (decision) {
    ShadowStepDecision.APPROVED -> "وافقت واتنفذت"
    ShadowStepDecision.REJECTED -> "رفضتها"
    ShadowStepDecision.BLOCKED -> "اتمنعت بأمان"
    ShadowStepDecision.EXECUTION_DENIED -> "التنفيذ اترفض"
    ShadowStepDecision.EXECUTION_FAILED -> "التنفيذ فشل"
}
