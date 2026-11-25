package com.past9.phoneaos.system

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders

/**
 * The backlog's notification channels, created lazily: a channel appears only when its phase first asks for it.
 * Habit gentle/normal reuse the reminder channels (same sound and importance); insistent habits get their own
 * sound-bearing channel because a reminder's insistent channel is deliberately silent (ReminderRingService rings).
 */
object Channels {
    fun habit(context: Context, intensity: String, sound: String): String {
        val rule = ReminderEscalation.rule(intensity, sound)
        if (rule.intensity != ReminderEscalation.INSISTENT) return Reminders.channelId(context, rule)
        val id = "habits_insistent_${rule.sound}"
        ensure(context, id) {
            NotificationChannel(id, "Habits", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    Reminders.soundUri(context, rule.sound),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 400, 700)
            }
        }
        return id
    }

    fun focus(context: Context): String {
        ensure(context, FOCUS) { NotificationChannel(FOCUS, "Focus", NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false) } }
        return FOCUS
    }

    fun inbox(context: Context): String {
        ensure(context, INBOX) { NotificationChannel(INBOX, "Inbox", NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null) } }
        return INBOX
    }

    fun places(context: Context): String {
        ensure(context, PLACES) { NotificationChannel(PLACES, "Places", NotificationManager.IMPORTANCE_DEFAULT) }
        return PLACES
    }

    fun morning(context: Context): String {
        ensure(context, MORNING) { NotificationChannel(MORNING, "Morning", NotificationManager.IMPORTANCE_DEFAULT) }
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
