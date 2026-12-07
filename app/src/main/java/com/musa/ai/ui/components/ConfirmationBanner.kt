package com.musa.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.MusaColors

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

/**
 * Agentic Design System (2026-12-07) — prominent approval card for a
 * sensitive action, with an amber border and a details block.
 *
 * This is the UI half of the Axis 2 confirmation gate: the agent loop
 * pauses and shows this card before any destructive or external action
 * (sending a message, editing a code file, deleting, spending). The
 * buttons read "موافقة وتنفيذ" / "رفض" and there is still deliberately
 * NO dismiss button — closing the card must not silently drop a pending
 * approval. The original 4-parameter overload above is kept untouched
 * for its existing call sites.
 */
@Composable
fun ConfirmationBanner(
    title: String,
    actionDescription: String,
    actionDetails: String?,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    MusaCard(
        modifier = modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, MusaColors.ApprovalAmber)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = null,
                    tint = MusaColors.ApprovalAmber,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = actionDescription,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (actionDetails != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = actionDetails,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row {
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MusaColors.ApprovalAmber,
                        contentColor = Color.Black
                    )
                ) {
                    Text("موافقة وتنفيذ")
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = onReject) {
                    Text("رفض")
                }
            }
        }
    }
}
