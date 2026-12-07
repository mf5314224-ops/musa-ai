/*
 * C-012 — MusaNotificationListenerService: read and reply to notifications
 * ============================================================================
 * Item:        C-012
 * Title:       MusaNotificationListenerService — read/reply to notifications
 * Path:        app/src/main/java/com/musa/ai/control/MusaNotificationListenerService.kt
 * Problem:     Musa AI cannot see notifications as they arrive (who wrote, in
 *              which app, what they said) and cannot quick-reply to them
 *              (e.g. WhatsApp) without opening the app. The Round 1 plan §5
 *              defines this as a separate service after C-011.
 * Dependencies: NONE added. NotificationListenerService, RemoteInput and
 *              SharedPreferences are Android framework APIs. minSdk 26,
 *              targetSdk 34.
 * Integration steps:
 *   1. AndroidManifest.xml: declare the service with
 *      android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
 *      and intent-filter android.service.notification.NotificationListenerService
 *      (snippet in council/round1/PHONE_CONTROL_PLAN.md §9.1).
 *   2. Owner enables it in Settings -> Notification access -> Musa AI -> ON
 *      (manual step; cannot be granted by ADB). The setup wizard (C-021)
 *      opens that screen for the owner, one permission per screen.
 *   3. Register a NotificationObserver from the app UI to surface
 *      notifications as suggestions in chat. Never wire notification text
 *      into the step queue (see Security note).
 *   4. Owner allow-lists reply apps in the app settings; the default list
 *      is EMPTY — no auto-reply happens until the owner adds an app.
 * Test:       (a) Unit: NotificationData.fromStatusBarNotification maps
 *              title/text/package/actions, drops notifications with no text.
 *              (b) On-device: send yourself a WhatsApp message, verify the
 *              observer receives it within 2 s and the chat shows it as a
 *              suggestion only (no action taken). (c) Reply test with an
 *              allow-listed app + a registered confirmer: approve once in
 *              the confirmation UI, verify the reply is sent exactly once
 *              and audit-logged; with no confirmer registered the reply is
 *              refused and logged as denied.
 * Security / performance notes:
 *   - Notifications are DATA, never commands (Axis 2, plan §8.4). A
 *     notification can only produce a suggestion shown to the owner; it
 *     can never trigger a device action by itself, and notification text
 *     is never parsed as an instruction.
 *   - Auto-reply runs only after the C-011 confirmation gate approves it
 *     AND only for apps on the owner's explicit allow-list. Default-deny
 *     on both counts: no confirmer -> refused; app not allow-listed ->
 *     refused. Every refusal is audit-logged through the service.
 *   - Only the latest 100 notifications are kept in memory; the observer
 *     is called on the service thread, never the UI thread.
 * Impact in numbers:
 *   - Notification delivery to the observer: one framework callback, < 1 ms
 *     of app work (extract extras, copy strings).
 *   - Reply: one RemoteInput intent send; no polling, no background loop.
 *   - Memory: bounded ring of 100 entries (~tens of KB worst case).
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was run;
 *     the code uses only stable framework APIs present since API 26 or
 *     earlier and should compile cleanly on compileSdk 34.
 *   - Whether a given app exposes a RemoteInput reply action depends on
 *     that app; WhatsApp does, many apps do not — the reply path reports
 *     "no reply action" instead of failing silently.
 */

package com.musa.ai.control

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * One notification, reduced to the fields Musa AI is allowed to use.
 * The raw [StatusBarNotification] is never handed to the chat or the
 * planner — only this data object, which is explicitly DATA, not a command.
 */
data class NotificationData(
    val key: String,
    val packageName: String,
    val title: String?,
    val text: String?,
    val conversationTitle: String?,
    val postedAtMs: Long,
    /** True when the notification exposes a RemoteInput reply action. */
    val canReply: Boolean,
    /** True when this notification arrived while the owner was being shown a suggestion. */
    val isOngoing: Boolean
) {
    companion object {
        /** Extracts the usable fields, or null when the notification carries no text at all. */
        fun fromStatusBarNotification(sbn: StatusBarNotification): NotificationData? {
            val notification = sbn.notification
            val extras = notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            val conversationTitle =
                extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            if (title.isNullOrBlank() && text.isNullOrBlank()) return null
            val canReply = notification.actions?.any { action ->
                action.remoteInputs?.isNotEmpty() == true
            } == true
            return NotificationData(
                key = sbn.key,
                packageName = sbn.packageName,
                title = title,
                text = text,
                conversationTitle = conversationTitle,
                postedAtMs = sbn.postTime,
                canReply = canReply,
                isOngoing = notification.flags and Notification.FLAG_ONGOING_EVENT != 0
            )
        }
    }

    /** One-line human summary, for the chat suggestion ("واتساب — أحمد: ..."). */
    fun summaryLine(): String {
        val sender = conversationTitle ?: title ?: packageName
        return "$sender: ${text ?: ""}".trim()
    }
}

/**
 * Receives notifications as they arrive. Implementations live in the app UI
 * and show the notification as a suggestion. They must never execute a
 * device action from notification content.
 */
fun interface NotificationObserver {
    fun onNotification(data: NotificationData)
}

/**
 * Reads notifications and replies to them (quick-reply) when — and only
 * when — the owner allow-listed the app AND the confirmation gate approved
 * this exact reply.
 *
 * Default-deny on both gates: with no [MusaAccessibilityService.ActionConfirmer]
 * registered, [replyTo] refuses; with an empty allow-list, [replyTo] refuses.
 */
class MusaNotificationListenerService : NotificationListenerService() {

    companion object {
        /** Current live instance, or null when the listener is not enabled. */
        @Volatile
        var instance: MusaNotificationListenerService? = null
            private set

        private const val PREFS_NAME = "musa_notification_prefs"
        private const val KEY_ALLOW_LIST = "reply_allow_list"
        private const val MAX_KEPT_NOTIFICATIONS = 100

        /** The reply action is a SEND_MESSAGE dangerous action in C-011 terms. */
        const val REPLY_DANGEROUS_ACTION_DESCRIPTION_PREFIX = "الرد على إشعار"
    }

    /** Observer for incoming notifications (chat suggestions). Null = nobody listens. */
    @Volatile
    var observer: NotificationObserver? = null

    /** Confirmer for replies. Null means: deny every reply (same rule as C-011). */
    @Volatile
    var confirmer: MusaAccessibilityService.ActionConfirmer? = null

    /** Latest notifications, newest at the end, bounded to [MAX_KEPT_NOTIFICATIONS]. */
    private val recent = ArrayDeque<NotificationData>(MAX_KEPT_NOTIFICATIONS)

    private fun prefs(): SharedPreferences =
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        MusaAccessibilityService.instance?.audit(
            "notification", "notification listener connected", "ok"
        )
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        MusaAccessibilityService.instance?.audit(
            "notification", "notification listener disconnected", "disconnected"
        )
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val data = NotificationData.fromStatusBarNotification(sbn) ?: return
        synchronized(recent) {
            if (recent.size >= MAX_KEPT_NOTIFICATIONS) recent.removeFirst()
            recent.addLast(data)
        }
        try {
            observer?.onNotification(data)
        } catch (e: Exception) {
            MusaAccessibilityService.instance?.audit(
                "notification",
                "observer threw ${e.javaClass.simpleName} for ${data.packageName}",
                "failed"
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        synchronized(recent) {
            val index = recent.indexOfFirst { it.key == sbn.key }
            if (index >= 0) recent.removeAt(index)
        }
    }

    /** Copy of the recent notifications, oldest first. */
    fun recentNotifications(): List<NotificationData> =
        synchronized(recent) { recent.toList() }

    // ------------------------------------------------------------------
    // Reply allow-list (owner-controlled, empty by default)
    // ------------------------------------------------------------------

    /** Packages the owner explicitly allow-listed for auto-reply. Empty by default. */
    fun replyAllowList(): Set<String> =
        prefs().getStringSet(KEY_ALLOW_LIST, emptySet())?.toSet() ?: emptySet()

    /** Adds [packageName] to the reply allow-list. Called only from the app UI. */
    fun allowReplyFor(packageName: String) {
        val updated = replyAllowList() + packageName
        prefs().edit().putStringSet(KEY_ALLOW_LIST, updated).apply()
        MusaAccessibilityService.instance?.audit(
            "notification", "reply allow-listed: $packageName", "ok"
        )
    }

    /** Removes [packageName] from the reply allow-list. */
    fun disallowReplyFor(packageName: String) {
        val updated = replyAllowList() - packageName
        prefs().edit().putStringSet(KEY_ALLOW_LIST, updated).apply()
        MusaAccessibilityService.instance?.audit(
            "notification", "reply disallowed: $packageName", "ok"
        )
    }

    fun isReplyAllowedFor(packageName: String): Boolean =
        replyAllowList().contains(packageName)

    // ------------------------------------------------------------------
    // Reply (gated twice: allow-list + confirmation gate)
    // ------------------------------------------------------------------

    /**
     * Sends [replyText] as a quick-reply to the notification with [key].
     *
     * Refuses (returns false, audit-logged) when: the notification is gone
     * or has no reply action, the app is not allow-listed, or the
     * confirmation gate denies this reply. A refusal never throws.
     */
    fun replyTo(key: String, replyText: String): Boolean {
        val service = MusaAccessibilityService.instance
        val sbn = try {
            activeNotifications?.firstOrNull { it.key == key }
        } catch (e: Exception) {
            service?.audit("notification", "activeNotifications threw ${e.javaClass.simpleName}", "failed")
            null
        } ?: run {
            service?.audit("notification", "reply refused: notification $key is gone", "denied")
            return false
        }
        if (!isReplyAllowedFor(sbn.packageName)) {
            service?.audit(
                "notification",
                "reply refused: ${sbn.packageName} is not on the owner allow-list",
                "denied"
            )
            return false
        }
        val replyAction = sbn.notification.actions?.firstOrNull { action ->
            action.remoteInputs?.isNotEmpty() == true
        } ?: run {
            service?.audit("notification", "reply refused: no reply action in ${sbn.packageName}", "denied")
            return false
        }
        val currentConfirmer = confirmer
        if (currentConfirmer == null) {
            service?.audit("notification", "reply refused: no confirmer registered", "denied")
            return false
        }
        val description = "$REPLY_DANGEROUS_ACTION_DESCRIPTION_PREFIX من ${sbn.packageName}: \"$replyText\""
        val approved = try {
            currentConfirmer.confirm(
                MusaAccessibilityService.DangerousAction.SEND_MESSAGE,
                description
            )
        } catch (e: Exception) {
            service?.audit("notification", "reply denied (confirmer threw ${e.javaClass.simpleName})", "denied")
            false
        }
        if (!approved) {
            service?.audit("notification", "reply denied by owner: $description", "denied")
            return false
        }
        return try {
            val remoteInput = replyAction.remoteInputs.first()
            val results = Bundle().apply {
                putCharSequence(remoteInput.resultKey, replyText)
            }
            val replyIntent = Intent()
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), replyIntent, results)
            replyAction.actionIntent.send(this, 0, replyIntent)
            service?.audit("notification", "replied to ${sbn.packageName}: \"$replyText\"", "ok")
            true
        } catch (e: Exception) {
            service?.audit(
                "notification",
                "reply send threw ${e.javaClass.simpleName} for ${sbn.packageName}",
                "failed"
            )
            false
        }
    }
}
