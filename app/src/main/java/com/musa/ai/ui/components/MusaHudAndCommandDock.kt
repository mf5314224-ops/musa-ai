package com.musa.ai.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.GlassElevationLevel
import com.musa.ai.ui.theme.LocalAccentColor
import com.musa.ai.ui.theme.MusaColors
import com.musa.ai.ui.theme.MusaLiquidDesignTokens
import com.musa.ai.ui.theme.MusaLiquidGlassPanel

data class MusaHudSnapshot(
    val titleAr: String = "موسى AI",
    val subtitleAr: String = "محرك هجين جاهز",
    val orbState: MusaOrbState = MusaOrbState.IDLE,
    val activeEngineLabelAr: String = "محلي + سحابي",
    val lastLatencyMs: Int? = null,
    val isAgentRunning: Boolean = false,
    val isListening: Boolean = false,
    val pendingApprovalsCount: Int = 0
)

/**
 * شريط HUD علوي موحّد بتصميم Liquid Glass يتفوق في الكثافة المعلوماتية والوضوح على DSH-GO:
 * يعرض رفيق موسى + المحرك النشط + زمن الاستجابة الفعلي بالمللي ثانية + زر فتح لوحة المقارنة.
 */
@Composable
fun MusaUnifiedHudHeader(
    snapshot: MusaHudSnapshot,
    onOpenBenchmarkHud: () -> Unit,
    onOpenSecurityAudit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccentColor.current

    MusaLiquidGlassPanel(
        level = GlassElevationLevel.FLOATING_HUD,
        shape = RoundedCornerShape(22.dp),
        isHighlighted = snapshot.isAgentRunning || snapshot.isListening,
        isDanger = snapshot.orbState == MusaOrbState.ERROR,
        modifier = modifier
            .fillMaxWidth()
            .testTag("musa-unified-hud-header")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MusaOrbCompanion(state = snapshot.orbState, size = 34.dp)

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = snapshot.titleAr,
                        style = MaterialTheme.typography.titleMedium,
                        color = MusaColors.TextPrimaryDark,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = snapshot.activeEngineLabelAr,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(accent.copy(alpha = 0.14f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                val latencyPart = snapshot.lastLatencyMs?.let { " • ${it}ms" }.orEmpty()
                Text(
                    text = "${snapshot.subtitleAr}$latencyPart",
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaColors.TextSecondaryDark,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("hud-subtitle-text")
                )
            }

            HudIconPillButton(
                icon = Icons.Rounded.Speed,
                contentDescAr = "فتح لوحة قياس السرعة والمقارنة",
                tint = accent,
                tag = "hud-benchmark-btn",
                onClick = onOpenBenchmarkHud
            )

            HudIconPillButton(
                icon = Icons.Rounded.Shield,
                contentDescAr = if (snapshot.pendingApprovalsCount > 0) {
                    "الأمان والموافقات، يوجد ${snapshot.pendingApprovalsCount} طلب موافقة"
                } else {
                    "فتح تدقيق الأمان والموافقات"
                },
                tint = if (snapshot.pendingApprovalsCount > 0) MusaColors.Warning else MusaColors.Success,
                tag = "hud-security-btn",
                onClick = onOpenSecurityAudit
            )
        }
    }
}

/**
 * شريط القيادة السفلي العائم (Liquid Glass Command Dock):
 * - يحمل navigationBarsPadding وimePadding لمنع أي قص أو تداخل مع شريط التنقل السفلي.
 * - كل زر يلتزم بحد لمس لا يقل عن 48dp ووصف TalkBack عربي صريح.
 */
@Composable
fun MusaFloatingCommandDock(
    isListening: Boolean,
    isAgentRunning: Boolean,
    onToggleVoice: () -> Unit,
    onToggleAgentMode: () -> Unit,
    onEmergencyStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = LocalAccentColor.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        MusaLiquidGlassPanel(
            level = GlassElevationLevel.FLOATING_HUD,
            shape = RoundedCornerShape(MusaLiquidDesignTokens.DockRadius),
            isHighlighted = isListening || isAgentRunning,
            isDanger = isAgentRunning,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("musa-floating-command-dock")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DockActionPill(
                    icon = Icons.Rounded.Mic,
                    labelAr = if (isListening) "يستمع" else "صوت",
                    active = isListening,
                    activeColor = accent,
                    tag = "dock-voice-btn",
                    onClick = onToggleVoice,
                    modifier = Modifier.weight(1f)
                )

                DockActionPill(
                    icon = Icons.Rounded.AutoAwesome,
                    labelAr = if (isAgentRunning) "الوكيل نشط" else "الوكيل",
                    active = isAgentRunning,
                    activeColor = MusaColors.Success,
                    tag = "dock-agent-btn",
                    onClick = onToggleAgentMode,
                    modifier = Modifier.weight(1f)
                )

                if (isAgentRunning) {
                    DockActionPill(
                        icon = Icons.Rounded.StopCircle,
                        labelAr = "إيقاف فوري",
                        active = true,
                        activeColor = MusaColors.Error,
                        tag = "dock-kill-switch-btn",
                        onClick = onEmergencyStop,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun HudIconPillButton(
    icon: ImageVector,
    contentDescAr: String,
    tint: Color,
    tag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(
                minWidth = MusaLiquidDesignTokens.MinTouchTarget,
                minHeight = MusaLiquidDesignTokens.MinTouchTarget
            )
            .clip(CircleShape)
            .background(Color(0xFF0E182B))
            .testTag(tag)
            .semantics { contentDescription = contentDescAr }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun DockActionPill(
    icon: ImageVector,
    labelAr: String,
    active: Boolean,
    activeColor: Color,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (active) activeColor.copy(alpha = 0.22f) else Color(0xFF0D1728)
    val contentTint = if (active) activeColor else MusaColors.TextPrimaryDark

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = MusaLiquidDesignTokens.MinTouchTarget)
            .clip(RoundedCornerShape(MusaLiquidDesignTokens.PillRadius))
            .background(bg)
            .testTag(tag)
            .semantics(mergeDescendants = true) {
                contentDescription = labelAr
                stateDescription = if (active) "مفعّل" else "غير مفعّل"
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentTint,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = labelAr,
            style = MaterialTheme.typography.labelLarge,
            color = MusaColors.TextPrimaryDark,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}