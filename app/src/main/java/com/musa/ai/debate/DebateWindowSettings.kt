package com.musa.ai.debate

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * C-040 (Round 5) — user-visible foreground-window duration choice.
 *
 * The owner picks the window length in Settings instead of the app
 * silently running a 5h default: three radio options (1h smoke /
 * 2h short / 5h production), each with a plain Arabic description of
 * what it proves — and what it does NOT prove. The choice is stored in
 * the app's SharedPreferences ("musa_ai_prefs", the same file
 * ChatViewModel already uses) and applied to
 * [DebateForegroundService.windowConfig]. The default when nothing was
 * ever picked is the 1h smoke window
 * ([ForegroundWindowPolicy.DebateWindowConfig.DEFAULT]).
 *
 * The choice applies to the NEXT window, never to a running one:
 * changing the config mid-window would make the watchdog and the
 * WorkManager worker disagree about the cooldown. The section says so
 * on screen.
 */
object DebateWindowPreference {

    /** SharedPreferences file shared with the rest of the app. */
    const val PREFS_NAME: String = "musa_ai_prefs"

    /** Key for the stored window-config name. */
    const val KEY: String = "debate_window_config"

    /** The stored choice, or the C-040 default (1h smoke) when never picked or unknown. */
    fun load(context: Context): ForegroundWindowPolicy.DebateWindowConfig {
        val name = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY, null)
        if (name == null) return ForegroundWindowPolicy.DebateWindowConfig.DEFAULT
        return runCatching {
            ForegroundWindowPolicy.DebateWindowConfig.valueOf(name)
        }.getOrDefault(ForegroundWindowPolicy.DebateWindowConfig.DEFAULT)
    }

    /**
     * Stores the choice and applies it to the service's active config.
     * Call only when no window is running — the caller (Settings) is
     * the only writer, and the section text tells the owner the choice
     * applies to the next window.
     */
    fun save(context: Context, config: ForegroundWindowPolicy.DebateWindowConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, config.name)
            .apply()
        DebateForegroundService.windowConfig = config
    }

    /**
     * Applies the stored choice to the service. Called from
     * [DebateForegroundService.onCreate] so a process restart does not
     * silently fall back to the default after the owner picked a longer
     * window.
     */
    fun applyToService(context: Context) {
        DebateForegroundService.windowConfig = load(context)
    }
}

/**
 * Settings section: foreground-window duration picker. Three radio
 * options with the plain Arabic label + description carried by each
 * [ForegroundWindowPolicy.DebateWindowConfig], so the screen never
 * hard-codes a second copy of the wording.
 */
@Composable
fun DebateWindowDurationSection(
    current: ForegroundWindowPolicy.DebateWindowConfig,
    onChange: (ForegroundWindowPolicy.DebateWindowConfig) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "مدة نافذة النقاش الأمامية",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        Text(
            text = "ابدأ بساعة واحدة (دخان) دائماً. ساعة واحدة تثبت أن الحلقة تعمل " +
                "وتتوقف نظيفاً — ولا تثبت استقرار 5 ساعات ولا دورة 24 ساعة. " +
                "الاختيار يسري على النافذة التالية، لا على الجارية.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        for (config in ForegroundWindowPolicy.DebateWindowConfig.entries) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = current == config,
                        onClick = { onChange(config) },
                        role = Role.RadioButton
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(
                    selected = current == config,
                    onClick = { onChange(config) }
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = config.uiLabelAr,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = config.uiDescriptionAr,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "تشغيل ${config.windowHours} ساعات + تهدئة ${config.cooldownHours} ساعات = دورة 24 ساعة.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
