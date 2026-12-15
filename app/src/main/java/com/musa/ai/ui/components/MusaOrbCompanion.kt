package com.musa.ai.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.musa.ai.ui.theme.MusaColors
// Batch2 adaptation: LocalAccentColor / LocalReducedMotion / LiquidGlassTier
// do not exist in the real code (grep ci-upload). Accent = MaterialTheme
// primary; reduced motion is an explicit parameter (default false, caller
// wires the user setting); emulator safe-mode reuses the real
// LocalEmulatorSafeMode from BlueprintGlass.kt (same package, no import).

enum class MusaOrbState(val labelAr: String) {
    IDLE("مستعد"),
    LISTENING("يستمع لصوتك"),
    THINKING("يفكّر ويحلّل"),
    EXECUTING("ينفّذ المهمة"),
    ERROR("يحتاج انتباهك");

    companion object {
        fun fromLegacyMode(mode: String): MusaOrbState = when (mode.trim().uppercase()) {
            "LISTENING", "VOICE" -> LISTENING
            "THINKING", "STREAMING", "PLANNING" -> THINKING
            "EXECUTING", "AGENT", "CONNECTED" -> EXECUTING
            "ERROR", "FAILED", "CONFLICT" -> ERROR
            else -> IDLE
        }
    }
}

/**
 * غلاف توافق خلفي تام مع جميع مواضع الاستدعاء القائمة في v4.0/v4.1.
 */
@Composable
fun MusaOrbCompanion(
    mode: String,
    size: Dp = 28.dp,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = false
) {
    MusaOrbCompanion(
        state = MusaOrbState.fromLegacyMode(mode),
        size = size,
        audioLevel = 0f,
        modifier = modifier,
        reducedMotion = reducedMotion
    )
}

/**
 * رفيق موسى AI الهندسي الأصيل بحركة Canvas لـ 5 حالات:
 * - IDLE: تنفّس هادئ.
 * - LISTENING: حلقات صوتية متحدة المركز تتجاوب مع audioLevel.
 * - THINKING: قوسان مداريان متعاكسان.
 * - EXECUTING: حلقة طاقة زمردية مركّزة.
 * - ERROR: حلقة تنبيه واضحة بلا وميض مزعج.
 * يحترم ReducedMotion وEmulator Safe Mode بنسبة 100%.
 */
@Composable
fun MusaOrbCompanion(
    state: MusaOrbState,
    size: Dp = 32.dp,
    audioLevel: Float = 0f,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = false
) {
    val accent = MaterialTheme.colorScheme.primary
    // Reduced-motion OR emulator safe-mode: no infinite animation at all.
    val motionOff = reducedMotion || LocalEmulatorSafeMode.current

    val targetColor = when (state) {
        MusaOrbState.IDLE -> MusaColors.AccentSky
        MusaOrbState.LISTENING -> accent
        MusaOrbState.THINKING -> accent
        MusaOrbState.EXECUTING -> MusaColors.Success
        MusaOrbState.ERROR -> MusaColors.Error
    }

    val coreColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = if (motionOff) snap() else tween(220),
        label = "orbCoreColor"
    )

    val safeAudio by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = if (motionOff) snap() else tween(90),
        label = "orbAudio"
    )

    // إيقاف الحركات اللانهائية تلقائيًا عند ReducedMotion أو في وضع المحاكي الآمن
    val orbitAngle: Float
    val breathPhase: Float
    if (motionOff || state == MusaOrbState.ERROR) {
        orbitAngle = 45f
        breathPhase = 0.5f
    } else {
        val infinite = rememberInfiniteTransition(label = "musaOrbMotion")
        val durationOrbit = when (state) {
            MusaOrbState.THINKING -> 1600
            MusaOrbState.EXECUTING -> 1100
            MusaOrbState.LISTENING -> 2000
            else -> 4200
        }
        orbitAngle = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(durationOrbit, easing = LinearEasing), RepeatMode.Restart),
            label = "orbOrbitAngle"
        ).value
        breathPhase = infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "orbBreath"
        ).value
    }

    Canvas(
        modifier = modifier
            .size(size)
            .testTag("musa-orb-${state.name.lowercase()}")
            .semantics {
                contentDescription = "رفيق موسى AI"
                stateDescription = state.labelAr
            }
    ) {
        val minDim = this.size.minDimension
        val r = minDim / 2f
        val strokeW = (minDim * 0.085f).coerceAtLeast(1.8f)

        // 1) الهالة المحيطية
        val haloScale = when (state) {
            MusaOrbState.LISTENING -> 0.80f + 0.20f * maxOf(breathPhase * 0.5f, safeAudio)
            MusaOrbState.EXECUTING -> 0.84f + 0.14f * breathPhase
            MusaOrbState.THINKING -> 0.82f + 0.12f * breathPhase
            MusaOrbState.IDLE -> 0.78f + 0.08f * breathPhase
            MusaOrbState.ERROR -> 0.90f
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(coreColor.copy(alpha = 0.40f), Color.Transparent),
                center = center,
                radius = r * haloScale
            ),
            radius = r * haloScale
        )

        // 2) الحلقات والأقواس المميزة لكل حالة
        when (state) {
            MusaOrbState.THINKING -> {
                val inset = strokeW * 1.4f
                val arcSize = Size(minDim - inset * 2f, minDim - inset * 2f)
                val tl = Offset(inset, inset)
                drawArc(
                    color = coreColor.copy(alpha = 0.9f),
                    startAngle = orbitAngle,
                    sweepAngle = 110f,
                    useCenter = false,
                    topLeft = tl,
                    size = arcSize,
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )
                drawArc(
                    color = Color.White.copy(alpha = 0.55f),
                    startAngle = -orbitAngle * 1.3f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(inset * 1.7f, inset * 1.7f),
                    size = Size((minDim - inset * 3.4f).coerceAtLeast(1f), (minDim - inset * 3.4f).coerceAtLeast(1f)),
                    style = Stroke(width = strokeW * 0.75f, cap = StrokeCap.Round)
                )
            }
            MusaOrbState.LISTENING -> {
                val rippleR = r * (0.62f + 0.30f * maxOf(breathPhase, safeAudio))
                drawCircle(
                    color = coreColor.copy(alpha = 0.65f),
                    radius = rippleR,
                    style = Stroke(width = strokeW * 0.9f)
                )
            }
            MusaOrbState.EXECUTING -> {
                val inset = strokeW * 1.2f
                drawArc(
                    color = coreColor,
                    startAngle = orbitAngle,
                    sweepAngle = 240f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = Size(minDim - inset * 2f, minDim - inset * 2f),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )
            }
            MusaOrbState.ERROR -> {
                drawCircle(
                    color = MusaColors.Error,
                    radius = r * 0.86f,
                    style = Stroke(width = strokeW * 1.1f)
                )
            }
            MusaOrbState.IDLE -> {
                drawCircle(
                    color = coreColor.copy(alpha = 0.35f),
                    radius = r * 0.78f,
                    style = Stroke(width = strokeW * 0.65f)
                )
            }
        }

        // 3) النواة الزجاجية المركزية بلمعة انعكاسية
        val nucleusR = r * (0.46f + 0.05f * breathPhase)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.90f), coreColor, coreColor.copy(alpha = 0.75f)),
                center = Offset(center.x - nucleusR * 0.25f, center.y - nucleusR * 0.25f),
                radius = nucleusR * 1.15f
            ),
            radius = nucleusR
        )
    }
}

/**
 * شريط رفيق موسى التفاعلي للحالة الحية (لمس >= 48dp، WCAG AA، ووصف TalkBack كامل).
 */
@Composable
fun MusaCompanionStatusDock(
    state: MusaOrbState,
    subtitleAr: String,
    audioLevel: Float = 0f,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = false
) {
    // Real LiquidGlassSurface(modifier, testTag, ColumnScope content) from
    // BlueprintGlass.kt — no tier/shape/isHighlighted/isError params exist.
    LiquidGlassSurface(modifier = modifier) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 52.dp)
                .testTag("musa-companion-dock")
                .semantics(mergeDescendants = true) {
                    contentDescription = "حالة موسى AI: ${state.labelAr} — $subtitleAr"
                }
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MusaOrbCompanion(state = state, size = 32.dp, audioLevel = audioLevel, reducedMotion = reducedMotion)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "موسى AI • ${state.labelAr}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MusaColors.TextPrimaryDark,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitleAr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MusaColors.TextSecondaryDark,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
