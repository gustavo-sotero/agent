package com.past9.phoneaos.calendar

import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.habits.HabitPlan
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

/** One thing that happens on a day: a task with a due date, or a habit that expects a check-in. */
sealed interface CalendarEntry {
    data class Task(val task: TaskRow) : CalendarEntry

    /** A habit due on the day; [at] is its preferred clock time, [dueAt] that time resolved in the day's zone. */
    data class Habit(val habit: HabitRow, val at: String, val dueAt: Long) : CalendarEntry
}

/** One day of the grid, with everything that lands on it. */
data class CalendarCell(val date: LocalDate, val entries: List<CalendarEntry>)

/**
 * The calendar is a projection of two existing tables, never a third one: task due dates and the habits the day asks
 * for (D29). It is a pure JVM function so it can be read, and tested, without a screen.
 */
object CalendarPlan {
    private const val MAX_SLOTS = 1_000

    /** Always six weeks: a month grid that never changes height as the month does (D34). */
    fun monthCells(
        month: YearMonth,
        weekStart: DayOfWeek,
        tasks: List<TaskRow>,
        habits: List<HabitRow>,
        now: Long,
        zone: ZoneId,
    ): List<CalendarCell> {
        val first = month.atDay(1)
        val start = first.minusDays(offset(first.dayOfWeek, weekStart).toLong())
        return cells(start, 42, tasks, habits, now, zone)
    }

    /** A month step keeps the day of month, clamped to the target month's length (31 Jan -> 28 Feb). */
    fun monthStep(selected: LocalDate, months: Long): LocalDate {
        val target = YearMonth.from(selected).plusMonths(months)
        return target.atDay(selected.dayOfMonth.coerceAtMost(target.lengthOfMonth()))
    }

    /**
     * How long the screen may keep one instant before the day changes under it. A calendar left open across midnight
     * must not keep calling yesterday "today" (Review Focus 3): the screen sleeps exactly this long and reads the
     * clock again. Always positive, because the day change it measures is strictly after [now].
     */
    fun millisUntilDayChange(now: Long, zone: ZoneId): Long {
        val next = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1)
            .atStartOfDay(zone).toInstant().toEpochMilli()
        return next - now
    }

    fun weekCells(
        anchor: LocalDate,
        weekStart: DayOfWeek,
        tasks: List<TaskRow>,
        habits: List<HabitRow>,
        now: Long,
        zone: ZoneId,
    ): List<CalendarCell> {
        val start = anchor.minusDays(offset(anchor.dayOfWeek, weekStart).toLong())
        return cells(start, 7, tasks, habits, now, zone)
    }

    /**
     * The day the user picked, then the following days that have something on them, at most [max] entries over at most
     * [days] days: what the agenda under the month lists, bounded so a frame never has unbounded work.
     */
    fun agenda(
        from: LocalDate,
        days: Int,
        weekStart: DayOfWeek,
        tasks: List<TaskRow>,
        habits: List<HabitRow>,
        now: Long,
        zone: ZoneId,
        max: Int = 30,
    ): List<CalendarCell> {
        // Business rule 10: the agenda never reaches past two weeks nor past thirty entries, whatever a caller asks for.
        val all = cells(from, days.coerceIn(1, 14), tasks, habits, now, zone)
        val shown = ArrayList<CalendarCell>()
        var left = max.coerceIn(0, 30)
        if (left == 0) return emptyList()
        for (cell in all) {
            if (cell.entries.isEmpty()) continue
            val take = cell.entries.take(left)
            shown += cell.copy(entries = take)
            left -= take.size
            if (left <= 0) break
        }
        return shown
    }

    /** Every scheduled moment of [trigger] inside `[from, to)`, at most [MAX_SLOTS]; disabled and untimed ones none. */
    fun routineSlots(trigger: TriggerRow, from: Long, to: Long, zone: ZoneId): List<Long> {
        if (!trigger.enabled) return emptyList()
        val slots = mutableListOf<Long>()
        // One millisecond before the range so a slot exactly on the boundary is included by the "next after" walk.
        var cursor = Instant.ofEpochMilli(from - 1).atZone(zone)
        var steps = 0
        while (steps++ < MAX_SLOTS) {
            val next = nextClockSlot(trigger, cursor) ?: break
            if (next >= to) break
            slots += next
            cursor = Instant.ofEpochMilli(next).atZone(zone)
        }
        return slots
    }

    private fun cells(
        start: LocalDate,
        days: Int,
        tasks: List<TaskRow>,
        habits: List<HabitRow>,
        now: Long,
        zone: ZoneId,
    ): List<CalendarCell> {
        val byDay = HashMap<LocalDate, MutableList<CalendarEntry>>()
        for (task in tasks) {
            val due = task.dueAt ?: continue
            byDay.getOrPut(LocalDate.ofInstant(Instant.ofEpochMilli(due), zone)) { mutableListOf() } += CalendarEntry.Task(task)
        }
        val liveHabits = habits.filter { it.active }
        if (liveHabits.isNotEmpty()) {
            for (day in 0 until days) {
                val date = start.plusDays(day.toLong())
                for (habit in liveHabits) {
                    if (!HabitPlan.applies(habit, date)) continue
                    val at = clockOf(habit.preferredTime)
                    // The habit's own clock survives a DST change even when the instant moves.
                    val due = date.atTime(at).atZone(zone).toInstant().toEpochMilli()
                    byDay.getOrPut(date) { mutableListOf() } += CalendarEntry.Habit(habit, habit.preferredTime, due)
                }
            }
        }
        // By the instant it happens: the day reads in the order it will be lived.
        for (list in byDay.values) {
            list.sortBy {
                when (it) {
                    is CalendarEntry.Task -> it.task.dueAt ?: Long.MAX_VALUE
                    is CalendarEntry.Habit -> it.dueAt
                }
            }
        }
        return (0 until days).map { start.plusDays(it.toLong()).let { d -> CalendarCell(d, byDay[d].orEmpty()) } }
    }

    /** A habit's clock time; an unreadable one falls back to the start of the day rather than dropping the habit. */
    private fun clockOf(preferredTime: String): LocalTime = runCatching { LocalTime.parse(preferredTime.trim()) }.getOrDefault(LocalTime.MIDNIGHT)

    private fun offset(day: DayOfWeek, weekStart: DayOfWeek): Int = (day.value - weekStart.value + 7) % 7

    /**
     * The same next-run rule as `Routines.nextRunIn`, for the clock kinds a calendar can show: `at`, `daily` and
     * `weekly`. Interval/overnight work has no wall-clock slot and is not drawn.
     */
    private fun nextClockSlot(trigger: TriggerRow, now: ZonedDateTime): Long? {
        val at = now.toInstant().toEpochMilli()
        return when (trigger.kind) {
            "at" -> parseAt(trigger.spec, now.zone)?.takeIf { it > at }
            "daily", "nightly" -> parseClock(trigger.spec)?.let { (h, m) ->
                var next = now.with(LocalTime.of(h, m)).withSecond(0).withNano(0)
                if (!next.isAfter(now)) next = next.plusDays(1)
                next.toInstant().toEpochMilli()
            }
            "weekly" -> parseWeekly(trigger.spec)?.let { (days, h, m) ->
                (0..7).asSequence().map { now.toLocalDate().plusDays(it.toLong()).atTime(h, m).atZone(now.zone) }
                    .firstOrNull { it.isAfter(now) && it.dayOfWeek.value in days }?.toInstant()?.toEpochMilli()
            }
            else -> null
        }
    }

    private fun parseClock(spec: String): Pair<Int, Int>? = runCatching {
        val (h, m) = spec.trim().split(":").map { it.toInt() }
        if (h in 0..23 && m in 0..59) h to m else null
    }.getOrNull()

    private fun parseAt(spec: String, zone: ZoneId): Long? {
        val text = spec.trim().replace(' ', 'T')
        return runCatching { LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(text).atTime(9, 0).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    private val dayNames = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")

    /** The routine's weekly spec: day names, then a time ("MON,WED 08:30"), as `Routines.parseWeekly` reads it. */
    private fun parseWeekly(spec: String): Triple<Set<Int>, Int, Int>? = runCatching {
        val (d, t) = spec.trim().split(Regex("\\s+"), limit = 2)
        val days = d.split(",").map { x -> dayNames.indexOfFirst { x.trim().uppercase().startsWith(it) } + 1 }.toSet()
        val (h, m) = t.split(":").map { it.toInt() }
        if (days.any { it < 1 } || days.isEmpty() || h !in 0..23 || m !in 0..59) null else Triple(days, h, m)
    }.getOrNull()
}
