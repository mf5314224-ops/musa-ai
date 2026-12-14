package com.musa.ai

import android.content.Context
import java.util.Base64

/**
 * Persistence for the MIKA+DSH-GO merged section (MikaDshUi).
 * Clean-room cores only; no MIKA/DSH-GO code/assets.
 *
 * Deliberately NOT persisted: MessageChannels approval. Sending on a
 * channel needs Mahmoud's explicit approval in the current session,
 * every session — a stored "approved=true" would silently outlive
 * the moment he granted it. The notice text is transient too.
 */
data class MikaDshState(
    val skillSuccesses: Int = 0,
    val scheduledEnabled: Boolean = true,
    val scheduledLastRunMs: Long = 0L,
    val hostName: String = "",
    val hostAddr: String = "",
    val surface: UiSurface = UiSurface.NATIVE,
    val iconStyle: IconStyle = IconStyle.GLASS,
    val capsuleVisible: Boolean = false,
    val capsuleLabel: String = "موسى يعمل",
    val channel: String = MessageChannels.all.first()
) {
    fun skill() = LearnedSkill("مهارة متعلمة", listOf("افتح التطبيق", "نفذ الخطوة"), skillSuccesses)
    fun scheduled() = ScheduledAgentTask("daily", "مهمة مجدولة", 60, scheduledEnabled)
    fun capsule() = FloatingCapsule(capsuleVisible, capsuleLabel)
}

/** Pure codec (no Android/org.json) so it is unit-testable on the JVM. */
object MikaDshCodec {
    private fun enc(s: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun dec(s: String): String = try {
        String(Base64.getUrlDecoder().decode(s), Charsets.UTF_8)
    } catch (e: Exception) {
        ""
    }

    fun encode(state: MikaDshState): String = listOf(
        state.skillSuccesses.toString(),
        if (state.scheduledEnabled) "1" else "0",
        state.scheduledLastRunMs.toString(),
        enc(state.hostName),
        enc(state.hostAddr),
        state.surface.name,
        state.iconStyle.name,
        if (state.capsuleVisible) "1" else "0",
        enc(state.capsuleLabel),
        enc(state.channel)
    ).joinToString("|")

    /** Corrupt/partial data falls back to defaults field by field, never crashes. */
    fun decode(raw: String?): MikaDshState {
        if (raw.isNullOrBlank()) return MikaDshState()
        val p = raw.split("|")
        fun at(i: Int) = p.getOrNull(i) ?: ""
        return MikaDshState(
            skillSuccesses = at(0).toIntOrNull()?.coerceAtLeast(0) ?: 0,
            scheduledEnabled = at(1) != "0",
            scheduledLastRunMs = at(2).toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            hostName = dec(at(3)),
            hostAddr = dec(at(4)),
            surface = UiSurface.entries.firstOrNull { it.name == at(5) } ?: UiSurface.NATIVE,
            iconStyle = IconStyle.entries.firstOrNull { it.name == at(6) } ?: IconStyle.GLASS,
            capsuleVisible = at(7) == "1",
            capsuleLabel = dec(at(8)).ifBlank { "موسى يعمل" },
            channel = dec(at(9)).takeIf { it in MessageChannels.all }
                ?: MessageChannels.all.first()
        )
    }
}

object MikaDshStore {
    private const val PREFS = "mika_dsh_prefs"
    private const val KEY = "state_v1"

    fun load(context: Context): MikaDshState = try {
        MikaDshCodec.decode(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        )
    } catch (e: Exception) {
        MikaDshState()
    }

    fun save(context: Context, state: MikaDshState) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, MikaDshCodec.encode(state)).apply()
        } catch (e: Exception) {
            // Persistence failure must never crash the Agents screen;
            // state simply stays in-memory for this session.
        }
    }
}
