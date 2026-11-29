package com.past9.phoneaos.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import com.past9.phoneaos.R
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders

/**
 * The backlog's notification channels, created lazily: a channel appears only when its phase first asks for it.
 * Habit gentle/normal reuse the reminder channels (same sound and importance); insistent habits get their own
 * sound-bearing channel because a reminder's insistent channel is deliberately silent (ReminderRingService rings).
 * An urgent insistent habit gets a `_dnd` twin that bypasses Do Not Disturb, the same trick task reminders use:
 * channel settings are immutable, so the twin is the only way to change the answer for an existing install.
 */
object Channels {
    fun habit(context: Context, intensity: String, sound: String, urgent: Boolean = false): String {
        val rule = ReminderEscalation.rule(intensity, sound)
        if (rule.intensity != ReminderEscalation.INSISTENT) return Reminders.channelId(context, rule)
        // No service means no channel can exist: the reminder channel is the only id that might already.
        val nm = context.getSystemService(NotificationManager::class.java) ?: return Reminders.channelId(context, rule)
        // Without policy access the system would ignore the flag, so the plain channel is the honest answer.
        val dnd = urgent && nm.isNotificationPolicyAccessGranted
        val id = "habits_insistent_${rule.sound}${if (dnd) "_dnd" else ""}"
        // The twin needs a name of its own: two entries called "Habits" would hide which one pierces DND.
        val name = if (dnd) {
            context.getString(
                R.string.svc_reminder_channel_dnd,
                context.getString(R.string.habits_title),
                context.getString(R.string.svc_reminder_sound_default),
            )
        } else {
            context.getString(R.string.habits_title)
        }
        ensure(context, id) {
            NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    Reminders.soundUri(context, rule.sound),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 400, 700)
                setBypassDnd(dnd)
            }
        }
        return id
    }

    fun focus(context: Context): String {
        ensure(context, FOCUS) { NotificationChannel(FOCUS, context.getString(R.string.focus_title), NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) } }
        return FOCUS
    }

    fun inbox(context: Context): String {
        ensure(context, INBOX) { NotificationChannel(INBOX, context.getString(R.string.inbox_title), NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) } }
        return INBOX
    }

    fun places(context: Context): String {
        ensure(context, PLACES) { NotificationChannel(PLACES, context.getString(R.string.places_title), NotificationManager.IMPORTANCE_DEFAULT) }
        return PLACES
    }

    fun morning(context: Context): String {
        ensure(context, MORNING) { NotificationChannel(MORNING, context.getString(R.string.morning_title), NotificationManager.IMPORTANCE_DEFAULT) }
        return MORNING
    }

    private const val FOCUS = "focus"
    private const val INBOX = "inbox"
    private const val PLACES = "places"
    private const val MORNING = "morning"

    private fun ensure(context: Context, id: String, create: () -> NotificationChannel): NotificationChannel? {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return null
        nm.getNotificationChannel(id)?.let { return it }
        return runCatching { create().also { nm.createNotificationChannel(it) } }.getOrNull()
    }
}
