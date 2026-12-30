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
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                setBypassDnd(dnd)
            }
        }
        return id
    }

    fun focus(context: Context): String {
        ensure(context, FOCUS) { NotificationChannel(FOCUS, context.getString(R.string.focus_title), NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(false); lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE } }
        return FOCUS
    }

    fun inbox(context: Context): String {
        ensure(context, INBOX) { NotificationChannel(INBOX, context.getString(R.string.inbox_title), NotificationManager.IMPORTANCE_DEFAULT).apply { setSound(null, null); lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE } }
        return INBOX
    }

    fun places(context: Context): String {
        ensure(context, PLACES) { NotificationChannel(PLACES, context.getString(R.string.places_title), NotificationManager.IMPORTANCE_DEFAULT).apply { lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE } }
        return PLACES
    }

    fun morning(context: Context): String {
        ensure(context, MORNING) { NotificationChannel(MORNING, context.getString(R.string.morning_title), NotificationManager.IMPORTANCE_DEFAULT).apply { lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE } }
        return MORNING
    }

    fun people(context: Context): String {
        ensure(context, PEOPLE) { NotificationChannel(PEOPLE, context.getString(R.string.people_channel_name), NotificationManager.IMPORTANCE_HIGH).apply { lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE } }
        return PEOPLE
    }

    /** Creates the static catalog channels (content private, work/groups MIN silent) and ensures the summary channel. */
    fun ensureAll(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        fun ch(id: String, nameRes: Int, importance: Int) {
            val existing = nm.getNotificationChannel(id)
            if (existing != null) {
                ensurePrivate(nm, existing)
                return
            }
            val c = NotificationChannel(id, context.getString(nameRes), importance).apply {
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                if (importance == NotificationManager.IMPORTANCE_MIN) { setSound(null, null); enableVibration(false) }
            }
            runCatching { nm.createNotificationChannel(c) }
        }
        ch("messages", R.string.svc_messages_channel, NotificationManager.IMPORTANCE_HIGH)
        ch("work", R.string.svc_work_channel, NotificationManager.IMPORTANCE_MIN)
        ch("focus", R.string.focus_title, NotificationManager.IMPORTANCE_DEFAULT)
        ch("inbox", R.string.inbox_title, NotificationManager.IMPORTANCE_DEFAULT)
        ch("places", R.string.places_title, NotificationManager.IMPORTANCE_DEFAULT)
        ch("morning", R.string.morning_title, NotificationManager.IMPORTANCE_DEFAULT)
        ch(PEOPLE, R.string.people_channel_name, NotificationManager.IMPORTANCE_HIGH)
        ch("phoneaos_groups", R.string.notification_public_title, NotificationManager.IMPORTANCE_MIN)
    }

    private const val FOCUS = "focus"
    private const val INBOX = "inbox"
    private const val PLACES = "places"
    private const val MORNING = "morning"
    private const val PEOPLE = "people"

    private val CATALOG = setOf("messages", "work", FOCUS, INBOX, PLACES, MORNING, PEOPLE, "phoneaos_groups")

    /**
     * Deletes obsolete dynamic/legacy channels that no active rule or posted notification needs. The static
     * catalog, every id in [activeChannelIds] and channels carrying an active notification are always kept.
     * Never changes importance or sound of an existing channel; idempotent.
     */
    fun cleanup(context: Context, activeChannelIds: Set<String> = emptySet()): Int {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return 0
        val posted = runCatching { nm.activeNotifications.map { it.notification.channelId }.toSet() }.getOrDefault(emptySet())
        val keep = CATALOG + activeChannelIds + posted
        var removed = 0
        for (id in nm.notificationChannels.map { it.id }.distinct()) {
            if (id in keep) continue
            val obsolete = id == "reminders" || id.startsWith("reminders_") || id.startsWith("habits_insistent_")
            if (!obsolete) continue
            runCatching { nm.deleteNotificationChannel(id) }.onSuccess { removed++ }
        }
        return removed
    }

    private fun ensure(context: Context, id: String, create: () -> NotificationChannel): NotificationChannel? {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return null
        nm.getNotificationChannel(id)?.let { existing ->
            ensurePrivate(nm, existing)
            return existing
        }
        return runCatching {
            create().also {
                it.lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                nm.createNotificationChannel(it)
            }
        }.getOrNull()
    }

    /** Only visibility is enforced on an existing channel; importance, sound and vibration stay immutable. */
    private fun ensurePrivate(nm: NotificationManager, existing: NotificationChannel) {
        if (existing.lockscreenVisibility == android.app.Notification.VISIBILITY_PRIVATE) return
        existing.lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
        runCatching { nm.createNotificationChannel(existing) }
    }
}
