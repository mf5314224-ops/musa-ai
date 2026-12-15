package com.musa.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.musa.ai.agent.ActionRiskTier
import com.musa.ai.agent.PendingApprovalRequest
import com.musa.ai.ui.theme.GlassElevationLevel
import com.musa.ai.ui.theme.MusaColors
import com.musa.ai.ui.theme.MusaLiquidDesignTokens
import com.musa.ai.ui.theme.MusaLiquidGlassPanel
import com.musa.ai.ui.theme.MusaSpecularDivider

@Composable
fun HumanInTheLoopApprovalSheet(
    request: PendingApprovalRequest,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isHighRisk = request.riskTier == ActionRiskTier.DESTRUCTIVE ||
        request.riskTier == ActionRiskTier.EXTERNAL_COMM

    MusaLiquidGlassPanel(
        level = GlassElevationLevel.MODAL_SHEET,
        isHighlighted = !isHighRisk,
        isDanger = isHighRisk,
        modifier = modifier
            .fillMaxWidth()
            .testTag("hitl-approval-sheet")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "تأكيد أمني قبل التنفيذ • ${request.riskTier.labelAr}",
                style = MaterialTheme.typography.titleMedium,
                color = if (isHighRisk) MusaColors.Error else MusaColors.Warning,
                modifier = Modifier.testTag("hitl-risk-title")
            )

            Text(
                text = request.summaryAr,
                style = MaterialTheme.typography.bodyLarge,
                color = MusaColors.TextPrimaryDark
            )

            MusaSpecularDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0A1220))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "الأداة: ${request.toolName} • الهدف: ${request.targetAppOrResource}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaColors.TextSecondaryDark
                )
                if (request.redactedArgsPreview.isNotBlank()) {
                    Text(
                        text = request.redactedArgsPreview,
                        style = MaterialTheme.typography.labelSmall,
                        color = MusaColors.TextPrimaryDark,
                        modifier = Modifier.testTag("hitl-args-preview")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onReject,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = MusaLiquidDesignTokens.MinTouchTarget)
                        .testTag("hitl-reject-btn")
                        .semantics { contentDescription = "رفض تنفيذ الإجراء" }
                ) {
                    Text("رفض وإلغاء", color = MusaColors.TextPrimaryDark)
                }

                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isHighRisk) Color(0xFFBE123C) else Color(0xFF0284C7)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = MusaLiquidDesignTokens.MinTouchTarget)
                        .testTag("hitl-approve-btn")
                        .semantics { contentDescription = "موافقة صريحة وتنفيذ لمرة واحدة" }
                ) {
                    Text("موافقة لمرة واحدة", color = Color(0xFFF8FAFC))
                }
            }
        }
    }
}