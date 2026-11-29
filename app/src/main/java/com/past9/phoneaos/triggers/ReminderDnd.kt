package com.past9.phoneaos.triggers

import android.app.NotificationManager

/**
 * Do Not Disturb, the pure part. Priority only already lets a bypassing channel through, and Alarms only
 * already lets the alarm stream through; Total silence suppresses every stream, so only lifting the filter
 * makes an urgent insistent reminder audible there. Integers in, booleans out.
 */
object ReminderDnd {
    /**
     * How long one insistent attempt rings: 3.5 s, roughly two passes of the notification tone.
     * Long enough to register with the phone in hand or on a desk, short enough that it never turns
     * into an alarm; opening the app stops it sooner, and the next attempt is already armed either way.
     */
    const val RING_MS = 3_500L
    /** However the ring is started, it never holds the phone longer than this. */
    const val RING_CAP_MS = 120_000L

    /** SettingsStore extra; "off" means never touch the interruption filter. */
    const val LIFT_KEY = "dnd_lift"

    /** Prefs "reminders": the filter found before a lift, absent when nothing needs restoring. */
    const val PREV_FILTER = "dnd_prev"

    /** Prefs "reminders": the alarm volume found before a ring raised it, absent when nothing needs restoring. */
    const val VOLUME_KEY = "alarm_volume"

    /** Total silence is the only filter that mutes the alarm stream; an unknown future mode stays audible. */
    fun audible(filter: Int): Boolean = filter != NotificationManager.INTERRUPTION_FILTER_NONE

    fun needsLift(filter: Int): Boolean = filter == NotificationManager.INTERRUPTION_FILTER_NONE

    fun shouldLift(rule: ReminderEscalation.Rule, access: Boolean, filter: Int, liftEnabled: Boolean): Boolean =
        rule.intensity == ReminderEscalation.INSISTENT && rule.urgent && access && liftEnabled && needsLift(filter)

    /** Only insistent reminders ring; the ring is also what makes them audible in Priority only and Alarms only. */
    fun shouldRing(rule: ReminderEscalation.Rule): Boolean = rule.intensity == ReminderEscalation.INSISTENT

    fun ringMs(rule: ReminderEscalation.Rule): Long =
        if (shouldRing(rule)) rule.ringMs.coerceIn(1, ReminderEscalation.RING_CAP).toLong() else 0L
}
