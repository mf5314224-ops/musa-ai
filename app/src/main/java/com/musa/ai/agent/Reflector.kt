package com.musa.ai.agent

import java.security.MessageDigest

/**
 * Reflector (Mobile-Agent-v2 role 3): compares the screen before and
 * after each action and decides whether the action worked.
 *
 * This is the same "reflection gates the next step" idea proven in the
 * phone-side loop v10: a tap whose screen did not change is NOT counted
 * as a success — the step is marked failed and never retried blindly.
 */
class Reflector {

    /**
     * Reflect on one executed action.
     * - Read actions (calculate / percentage / time) succeed on their
     *   result value: the screen is not expected to change.
     * - Navigation and reply actions must change the visible screen.
     */
    fun reflect(
        before: ScreenState,
        after: ScreenState,
        result: ActionResult
    ): Reflection {
        if (!result.success) {
            return Reflection.Failed(result.text)
        }
        if (!result.expectsScreenChange) {
            return Reflection.Confirmed("النتيجة: ${result.text}")
        }
        return if (after.contentHash != before.contentHash || after.messageCount != before.messageCount) {
            Reflection.Confirmed("تغيّرت الشاشة كما هو متوقع بعد: ${result.text}")
        } else {
            Reflection.NoChange("الشاشة لم تتغير بعد تنفيذ الإجراء — قد يكون الإجراء لم يعمل.")
        }
    }

    companion object {
        /** Short stable hash of the visible state (first 16 hex chars of SHA-256). */
        fun screenHash(route: AppScreen, lastVisibleText: String, messageCount: Int): String {
            val canonical = "${route.route}|$messageCount|${lastVisibleText.take(200)}"
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(16)
        }
    }
}
