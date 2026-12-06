package com.musa.ai.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Musa Conversational UI — approval banner for sensitive phone actions.
 *
 * ChatGPT design review (2026-12-06): executing a task on the phone is
 * different from generating an answer, so approval needs its own card:
 * "موسى محتاج موافقتك — موافقة / رفض".
 *
 * There is deliberately NO dismiss/close button: while an action is still
 * waiting for approval the banner must stay visible — closing it must not
 * silently drop a pending approval.
 *
 * NOT WIRED YET: there is no approval gate in AgentRunner/Operator and no
 * `pendingApproval` field in ChatUiState, so nothing in the app can show
 * this banner today. Wiring it requires an engine change (an approval
 * checkpoint in the Operator that pauses the run and publishes the pending
 * action to the UI). This file is the UI half only — do not present it as
 * a working feature until that gate exists.
 */
@Composable
fun ConfirmationBanner(
    actionDescription: String,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    MusaCard(modifier = modifier.fillMaxWidth()) {
        Column {
            Text(
                text = "موسى محتاج موافقتك",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = actionDescription,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row {
                Button(onClick = onApprove) {
                    Text("موافقة")
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = onReject) {
                    Text("رفض")
                }
            }
        }
    }
}
