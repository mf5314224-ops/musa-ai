package com.musa.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.theme.MusaPalette

@Composable
fun HumanInTheLoopApprovalSheet(
    request: PendingApprovalRequest,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    val badgeColor = when (request.riskTier) {
        ActionRiskTier.READ_ONLY -> MusaPalette.SafeGreen
        ActionRiskTier.MUTATING -> MusaPalette.Accent
        ActionRiskTier.EXTERNAL_COMM -> MusaPalette.WarningAmber
        ActionRiskTier.DESTRUCTIVE -> MusaPalette.DangerRed
    }

    val friendlyTarget = SimpleArabicCopy.friendlyTargetName(request.targetAppOrResource)
    val cleanSummary = SimpleArabicCopy.cleanUserSummary(request.summaryAr)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("hitl-approval-sheet"),
        shape = RoundedCornerShape(20.dp),
        color = MusaPalette.GlassSurface,
        border = BorderStroke(1.dp, MusaPalette.GlassBorder),
        tonalElevation = 6.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = SimpleArabicCopy.APPROVAL_HEADER,
                    style = MaterialTheme.typography.titleMedium,
                    color = MusaPalette.TextPrimary
                )
                RiskPill(
                    label = SimpleArabicCopy.riskBadgeLabel(request.riskTier),
                    tint = badgeColor
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = SimpleArabicCopy.APPROVAL_SUBTITLE,
                style = MaterialTheme.typography.bodySmall,
                color = MusaPalette.TextSecondary
            )

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MusaPalette.Background.copy(alpha = 0.65f),
                border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(
                        text = cleanSummary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MusaPalette.TextPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "المكان: $friendlyTarget",
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onReject,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("hitl-reject-btn"),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MusaPalette.GlassBorder),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = SimpleArabicCopy.APPROVAL_CANCEL_BTN,
                        style = MaterialTheme.typography.labelLarge,
                        color = MusaPalette.TextSecondary
                    )
                }

                Button(
                    onClick = onApprove,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("hitl-approve-btn"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (request.riskTier == ActionRiskTier.DESTRUCTIVE) {
                            MusaPalette.DangerRed
                        } else {
                            MusaPalette.Accent
                        },
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = SimpleArabicCopy.APPROVAL_CONFIRM_BTN,
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun RiskPill(label: String, tint: Color) {
    Box(
        modifier = Modifier
            .background(tint.copy(alpha = 0.16f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint
        )
    }
}
