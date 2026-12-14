package com.past9.phoneaos.tasks

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * How a task repeats, stored as one TEXT column ([com.past9.phoneaos.data.TaskRow.repeatRule]):
 * `none | daily | every:N | monthly:D | weekdays`.
 *
 * `monthly:D` keeps the chosen day and clamps it to a short month, so “every 31st” fires on 28 February and is back on
 * 31 March. The grammar is closed: anything else parses as [None], so a row written by a newer build never crashes an
 * older one.
 */
sealed interface RepeatRule {
    data object None : RepeatRule
    data object Daily : RepeatRule
    data class Every(val days: Int) : RepeatRule
    data class Monthly(val day: Int) : RepeatRule
    data object Weekdays : RepeatRule

    fun encode(): String = when (this) {
        None -> "none"
        Daily -> "daily"
        Weekdays -> "weekdays"
        is Every -> "every:$days"
        is Monthly -> "monthly:$day"
    }

    companion object {
        fun parse(raw: String?): RepeatRule {
            val text = raw?.trim()?.lowercase().orEmpty()
            return when {
                text.isEmpty() || text == "none" -> None
                text == "daily" -> Daily
                text == "weekdays" -> Weekdays
                text.startsWith("every:") ->
                    text.removePrefix("every:").toIntOrNull()?.takeIf { it in 1..365 }?.let { Every(it) } ?: None
                text.startsWith("monthly:") ->
                    text.removePrefix("monthly:").toIntOrNull()?.takeIf { it in 1..31 }?.let { Monthly(it) } ?: None
                else -> None
            }
        }
    }
}

/**
 * The next occurrence of a repeating task.
 *
 * The first candidate is the next date within the rule's own cadence after the task's due date, so completing early
 * keeps the schedule; then it advances until the instant is strictly after `now`, so completing late skips the
 * occurrences that were missed instead of producing a date in the past. The local wall-clock time of the original due
 * instant is preserved, and the date arithmetic runs in [zone] so a DST change moves the instant, not the hour.
 */
object TaskRepeat {
    /** Guards a rule that can never land after `now` (a zero step) or a due date far in the past. */
    const val MAX_STEPS = 10_000

    fun nextDue(rule: RepeatRule, dueAt: Long, now: Long, zone: ZoneId): Long? {
        if (rule == RepeatRule.None) return null
        val due = Instant.ofEpochMilli(dueAt).atZone(zone)
        val time: LocalTime = due.toLocalTime()
        var date: LocalDate = advance(rule, due.toLocalDate())
        var steps = 0
        while (at(date, time, zone).toInstant().toEpochMilli() <= now) {
            if (++steps > MAX_STEPS) return null
            date = advance(rule, date)
        }
        return at(date, time, zone).toInstant().toEpochMilli()
    }

    private fun at(date: LocalDate, time: LocalTime, zone: ZoneId): ZonedDateTime =
        ZonedDateTime.of(date, time, zone)

    private fun advance(rule: RepeatRule, from: LocalDate): LocalDate = when (rule) {
        RepeatRule.None -> from
        RepeatRule.Daily -> from.plusDays(1)
        RepeatRule.Weekdays -> {
            var day = from.plusDays(1)
            while (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY) day = day.plusDays(1)
            day
        }
        is RepeatRule.Every -> from.plusDays(rule.days.toLong())
        is RepeatRule.Monthly -> monthlyAfter(from, rule.day)
    }

    /** The day `D` in [from]'s month when it is still ahead of [from], else the same day in the following month. */
    private fun monthlyAfter(from: LocalDate, day: Int): LocalDate {
        val sameMonth = onDay(YearMonth.from(from), day)
        return if (sameMonth.isAfter(from)) sameMonth else onDay(YearMonth.from(from).plusMonths(1), day)
    }

    private fun onDay(month: YearMonth, day: Int): LocalDate = month.atDay(minOf(day, month.lengthOfMonth()))
}
