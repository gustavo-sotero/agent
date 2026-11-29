package com.past9.phoneaos.triggers

import com.past9.phoneaos.data.ReminderStateRow
import java.time.Instant
import java.time.ZoneId

/**
 * Reminder escalation, the pure part: how loud each intensity is, when the next attempt belongs, and what
 * each answer does to the state. No Android types, so the arithmetic is a millisecond test.
 */
object ReminderEscalation {
    const val GENTLE = "gentle"
    const val NORMAL = "normal"
    const val INSISTENT = "insistent"
    const val OFF = "none"
    val INTENSITIES: List<String> = listOf(GENTLE, NORMAL, INSISTENT)

    const val SOUND_DEFAULT = "default"
    const val SOUND_SOFT = "soft"
    const val SOUND_ALARM = "alarm"
    val SOUNDS: List<String> = listOf(SOUND_DEFAULT, SOUND_SOFT, SOUND_ALARM)

    const val ACK_PENDING = "pending"
    const val ACK_ACKED = "acked"
    const val ACK_STARTED = "started"
    const val ACK_DONE = "done"
    const val ACK_EXHAUSTED = "exhausted"
    const val PHASE_ESCALATION = "escalation"
    const val PHASE_CHECKIN = "checkin"

    const val MIN = 60_000L

    /** No attempt past due + 6 h, however many tries are left. */
    const val HARD_CAP = 6L * 60 * MIN
    const val CHECKIN_MIN = 25
    const val SNOOZE_MIN = 60

    const val GENTLE_REPEAT_MIN = 0
    const val NORMAL_REPEAT_MIN = 5
    const val INSISTENT_REPEAT_MIN = 2
    const val GENTLE_TRIES = 1
    const val NORMAL_TRIES = 3
    const val INSISTENT_TRIES = 5
    const val MAX_REPEAT_CAP = 60
    const val MAX_TRIES_CAP = 10

    /** However a task sets its ring, one attempt never holds the phone longer than two minutes. */
    const val RING_CAP = 120_000

    data class Rule(
        val intensity: String = NORMAL,
        val sound: String = SOUND_DEFAULT,
        val repeatMin: Int = NORMAL_REPEAT_MIN,
        val maxTries: Int = NORMAL_TRIES,
        val urgent: Boolean = false,
        /** How long one ring plays; the task's own choice, clamped to 1 ms..two minutes. */
        val ringMs: Int = com.past9.phoneaos.data.DEFAULT_RING_MS,
    ) {
        val repeats: Boolean get() = repeatMin > 0 && maxTries > 1
    }

    /** The rule a task asked for, with unknown values falling back and every bound clamped. */
    fun rule(intensity: String, sound: String? = null, repeatMin: Int? = null, maxTries: Int? = null, urgent: Boolean = false, ringMs: Int? = null): Rule {
        val i = if (intensity in INTENSITIES) intensity else NORMAL
        val s = sound?.takeIf { it in SOUNDS } ?: defaultSound(i)
        val ring = (ringMs ?: com.past9.phoneaos.data.DEFAULT_RING_MS).coerceIn(1, RING_CAP)
        if (i == GENTLE) return Rule(GENTLE, s, GENTLE_REPEAT_MIN, GENTLE_TRIES, urgent, ring)
        val repeat = (repeatMin ?: defaultRepeat(i)).coerceIn(1, MAX_REPEAT_CAP)
        val tries = (maxTries ?: defaultTries(i)).coerceIn(1, MAX_TRIES_CAP)
        return Rule(i, s, repeat, tries, urgent, ring)
    }

    /**
     * Channels are immutable, so the DND twin has its own id. Only an insistent rule can use one; without
     * notification-policy access the caller simply asks for the plain id.
     *
     * `_r2` marks the second shape of the insistent channel: a channel's sound cannot be changed, and the
     * insistent channel is now created without one because [ReminderRingService] is the single source of
     * that sound. A phone that already has the old insistent channel keeps it, and the new id is created
     * beside it.
     */
    fun channelId(intensity: String, sound: String, dnd: Boolean = false): String {
        val i = if (intensity in INTENSITIES) intensity else NORMAL
        val s = if (sound in SOUNDS) sound else defaultSound(i)
        val r2 = if (i == INSISTENT) "_r2" else ""
        val suffix = if (dnd && i == INSISTENT) "_dnd" else ""
        return "reminders_${i}_$s$r2$suffix"
    }

    /** The first attempt: the due moment, moved out of quiet hours unless the reminder is urgent. */
    fun firstAt(rule: Rule, dueAt: Long, quiet: QuietHours, zone: ZoneId): Long =
        if (rule.urgent) dueAt else quiet.nextLoud(Instant.ofEpochMilli(dueAt).atZone(zone)).toInstant().toEpochMilli()

    /**
     * The next attempt after one was shown, or null when the budget or the six-hour cap ends it. A time
     * moved out of quiet hours is just a later attempt; the caller counts a try only when it shows one.
     */
    fun afterFire(rule: Rule, state: ReminderStateRow, now: Long, quiet: QuietHours, zone: ZoneId): Long? {
        if (!rule.repeats || state.tries >= rule.maxTries) return null
        val next = state.lastFiredAt + rule.repeatMin * MIN
        // The cap is about when the phone actually rings, so a deferral out of quiet hours is counted in:
        // checking the raw time first let a quiet-hours reminder ring past the six-hour mark.
        val at = if (rule.urgent) next else quiet.nextLoud(Instant.ofEpochMilli(next).atZone(zone)).toInstant().toEpochMilli()
        if (at > state.dueAt + HARD_CAP) return null
        return at
    }

    /** Saw it: this escalation stops, the task is untouched. */
    fun acknowledge(state: ReminderStateRow, now: Long): ReminderStateRow =
        state.copy(ack = ACK_ACKED, nextAt = null, updatedAt = now)

    /** Doing it now: one gentle check-in later, never a completion. */
    fun start(state: ReminderStateRow, now: Long, windowMin: Int = CHECKIN_MIN): ReminderStateRow =
        state.copy(phase = PHASE_CHECKIN, ack = ACK_STARTED, tries = 1, nextAt = now + windowMin * MIN, updatedAt = now)

    /** The budget or the cap ran out: stop, leave the record. */
    fun expire(state: ReminderStateRow, now: Long): ReminderStateRow =
        state.copy(ack = ACK_EXHAUSTED, nextAt = null, updatedAt = now)

    fun active(state: ReminderStateRow): Boolean = state.ack == ACK_PENDING || state.ack == ACK_STARTED

    /**
     * An insistent reminder is distinguished by ringing at all, not by ringing with the alarm tune:
     * the phone's alarm sound is a big hammer the user did not ask for. `sound: "alarm"` still picks it.
     */
    private fun defaultSound(intensity: String) = when (intensity) {
        GENTLE -> SOUND_SOFT
        else -> SOUND_DEFAULT
    }

    private fun defaultRepeat(intensity: String) = when (intensity) {
        INSISTENT -> INSISTENT_REPEAT_MIN
        else -> NORMAL_REPEAT_MIN
    }

    private fun defaultTries(intensity: String) = when (intensity) {
        INSISTENT -> INSISTENT_TRIES
        else -> NORMAL_TRIES
    }
}
