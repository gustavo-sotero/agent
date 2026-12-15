package com.past9.phoneaos.habits

import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.system.TimeText
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.DayOfWeek
import java.time.ZonedDateTime

/**
 * The pure slot engine: where a habit's reminders fall inside its day. No Android, no room, no clock of its own,
 * so every rule is a unit test and the notification path and the editor preview cannot disagree.
 */
object HabitSchedule {
    /** A day never holds more than this many slots, whatever the window and cadence say. */
    const val MAX_SLOTS = 96
    const val MIN_EVERY = 15
    const val MAX_EVERY = 720

    /** Slot instants for [date], ascending, inclusive of windowEnd, never inside the quiet window heard by the habit. */
    fun slots(habit: HabitRow, date: LocalDate, state: QuietState): List<LocalDateTime> {
        val start = parseTime(habit.preferredTime) ?: LocalTime.of(8, 0)
        val end = parseTime(habit.windowEnd)
        val step = habit.everyMin
        val quiet = hearing(habit, state)
        // One reminder is today's behaviour: the preferred time, and nothing else.
        if (step <= 0 || end == null || !end.isAfter(start)) return single(habit, start, date, state)
        val cap = (if (habit.maxPerDay > 0) habit.maxPerDay else MAX_SLOTS).coerceIn(1, MAX_SLOTS)
        val out = ArrayList<LocalDateTime>(cap)
        var at = date.atTime(start)
        val endAt = date.atTime(end)
        val minutes = step.toLong().coerceIn(1L, MAX_EVERY.toLong())
        while (!at.isAfter(endAt) && out.size < cap) {
            if (!quiet.isQuiet(at.toLocalTime())) out.add(at)
            val next = at.plusMinutes(minutes)
            // LocalTime arithmetic wraps at midnight; a window never does, so a wrap ends the day.
            if (!next.isAfter(at)) break
            at = next
        }
        return out
    }

    /**
     * The first slot after [now] on an applicable day whose target is not reached and that is not silenced or
     * paused. Walks today, then up to a year ahead, so a weekly habit or a finished day still finds its next one.
     */
    fun nextSlot(
        habit: HabitRow,
        now: ZonedDateTime,
        date: LocalDate,
        mark: HabitMark?,
        state: QuietState,
        marks: Map<LocalDate, HabitMark> = emptyMap(),
        weekStart: DayOfWeek = DayOfWeek.MONDAY,
    ): ZonedDateTime? {
        if (!habit.active || habit.reminderIntensity == "none") return null
        for (i in 0..366L) {
            val day = date.plusDays(i)
            if (!HabitPlan.applies(habit, day)) continue
            // D7: a times-per-week habit is finished for the week once its quota is met; the next window is next week.
            if (HabitPlan.quotaReached(habit, marks, day, weekStart)) continue
            val dayMark = if (i == 0L) mark else null
            if (dayMark?.answered == true || HabitPlan.reached(habit, dayMark)) continue
            for (slot in slots(habit, day, state)) {
                val at = slot.atZone(now.zone)
                if (i == 0L && !at.isAfter(now)) continue
                return at
            }
        }
        return null
    }

    /** The interval at a slot after [ignoredInARow] unanswered ones: doubles, then quadruples, never above 12 hours. */
    fun intervalFor(habit: HabitRow, ignoredInARow: Int): Int {
        if (habit.everyMin <= 0) return 0
        val base = habit.everyMin.coerceIn(MIN_EVERY, MAX_EVERY)
        val factor = when {
            ignoredInARow >= 4 -> 4
            ignoredInARow >= 2 -> 2
            else -> 1
        }
        return (base * factor).coerceIn(MIN_EVERY, MAX_EVERY)
    }

    /**
     * The one place a saved habit is made safe: the window is a real [start, end) pair or empty, the cadence is zero
     * or 15..720, the target is 1..99, the unit is short and clean, the cap is 0..96 and urgency belongs to the
     * insistent profile alone.
     */
    fun normalise(row: HabitRow): HabitRow {
        val window = parseTime(row.windowEnd)?.let { format(it) }.orEmpty()
        val start = parseTime(row.preferredTime) ?: LocalTime.of(8, 0)
        val end = parseTime(window)
        val keepWindow = row.everyMin > 0 && end != null && end.isAfter(start)
        return row.copy(
            preferredTime = format(start),
            windowEnd = if (keepWindow) window else "",
            everyMin = if (keepWindow) row.everyMin.coerceIn(MIN_EVERY, MAX_EVERY) else 0,
            dailyTarget = row.dailyTarget.coerceIn(1, 99),
            unit = row.unit.trim().take(12),
            maxPerDay = row.maxPerDay.coerceIn(0, MAX_SLOTS),
            // Only the insistent profile can promise a break-through; any other value would be a lie in the row.
            urgent = row.urgent && row.reminderIntensity == "insistent",
        )
    }

    private fun single(habit: HabitRow, start: LocalTime, date: LocalDate, state: QuietState): List<LocalDateTime> =
        if (hearing(habit, state).isQuiet(start)) emptyList() else listOf(date.atTime(start))

    /** Whether the habit itself is an urgent alarm, independent of the app's quiet-hours mode. */
    fun intrinsicUrgentAlarm(habit: HabitRow): Boolean =
        habit.urgent && habit.reminderIntensity == "insistent"

    /**
     * A habit that may break the window: it must be insistent (only that profile has an urgent switch), ask
     * for urgency, and the app must be in Let urgent through mode. In Silence everything mode even this one
     * respects the window.
     */
    fun breaksThrough(habit: HabitRow, mode: QuietMode = QuietMode.URGENT): Boolean =
        intrinsicUrgentAlarm(habit) && mode == QuietMode.URGENT

    /** The ISO days a weekly habit asks for: comma-separated 1..7, blanks and anything else ignored. Never throws. */
    fun daysOfWeek(raw: String): Set<Int> =
        raw.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet()

    /** [state]'s quiet window as this habit hears it: an urgent insistent habit has no window in URGENT mode. */
    private fun hearing(habit: HabitRow, state: QuietState): QuietHours =
        if (breaksThrough(habit, state.mode)) QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT) else state.hours

    private fun parseTime(value: String): LocalTime? =
        runCatching { LocalTime.parse(value.trim()) }.getOrNull()

    private fun format(t: LocalTime): String = TimeText.clock(t)
}
