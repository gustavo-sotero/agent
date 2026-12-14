package com.past9.phoneaos.habits

import com.past9.phoneaos.data.HabitRow
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** One day's answer: the state the row carries plus the count that is the truth for a target above one. */
data class HabitMark(val state: String?, val count: Int) {
    /** Paused and not-applicable are answers that leave the day out of the denominator. */
    val answered: Boolean get() = state == HabitPlan.PAUSED || state == HabitPlan.NOT_APPLICABLE
}

/**
 * The habit day math: which days a habit asks for, the success rate over a window, and the
 * streaks. Everything works on [LocalDate] so a DST change can only make a day longer, never
 * add or skip one.
 */
object HabitPlan {
    const val DONE = "done"
    const val PARTIAL = "partial"
    const val PAUSED = "paused"
    const val NOT_APPLICABLE = "not_applicable"

    /** The local date at [at], which is what every check-in is keyed by. */
    fun today(zone: ZoneId, at: Instant): LocalDate = LocalDate.ofInstant(at, zone)

    /** Whether the habit expects a check-in on [date]; a weekly habit only on its chosen days. */
    fun applies(h: HabitRow, date: LocalDate): Boolean = when (h.frequency) {
        "weekly" -> chosenDays(h).contains(date.dayOfWeek.value)
        else -> true
    }

    /** What the day's counter says, never below zero. */
    fun count(mark: HabitMark?): Int = mark?.count?.coerceAtLeast(0) ?: 0

    /** Whether the day reached its target: a done state always does, a counter once it is at the target. */
    fun reached(h: HabitRow, mark: HabitMark?): Boolean {
        if (mark == null) return false
        if (mark.answered) return false
        return mark.state == DONE || count(mark) >= h.dailyTarget.coerceIn(1, 99)
    }

    /** Today's progress against the target, for a card or a digest: done count out of the target. */
    fun dayProgress(h: HabitRow, marks: Map<LocalDate, HabitMark>, date: LocalDate): Pair<Int, Int> =
        count(marks[date]).coerceAtMost(h.dailyTarget.coerceIn(1, 99)) to h.dailyTarget.coerceIn(1, 99)

    /**
     * Done over applicable days in the last [days] dates ending at [today]. Paused and
     * not-applicable days are neutral (they leave the denominator); a missing mark counts as a
     * missed applicable day, which is what makes the rate honest.
     */
    fun rate(h: HabitRow, marks: Map<LocalDate, HabitMark>, days: Int, today: LocalDate): Double? {
        if (days <= 0) return null
        var done = 0
        var applicable = 0
        for (i in 0 until days) {
            val date = today.minusDays(i.toLong())
            if (!applies(h, date)) continue
            val mark = marks[date]
            when {
                mark?.answered == true -> Unit
                reached(h, mark) -> {
                    done++
                    applicable++
                }
                else -> applicable++
            }
        }
        return if (applicable == 0) null else done.toDouble() / applicable
    }

    /**
     * Consecutive applicable days that reached the target, walking back from [today]. Partial is
     * skipped (V11): it neither counts nor breaks the run. Paused and not-applicable are
     * neutral too, and a still-open today does not break the run before it ends.
     */
    fun dayStreak(h: HabitRow, marks: Map<LocalDate, HabitMark>, today: LocalDate): Int {
        var streak = 0
        for (i in 0..MAX_LOOKBACK) {
            val date = today.minusDays(i.toLong())
            if (!applies(h, date)) continue
            val mark = marks[date]
            when {
                mark == null -> if (i > 0) break
                mark.answered -> continue
                reached(h, mark) -> streak++
                mark.state == PARTIAL -> continue
                else -> if (i > 0) break
            }
        }
        return streak
    }

    /**
     * Whole weeks whose target was met, walking back from the week that contains [today]. The
     * current week may already count before it ends (B18); an unmet current week does not wipe
     * out the weeks before it.
     */
    fun weekStreak(h: HabitRow, marks: Map<LocalDate, HabitMark>, today: LocalDate, weekStart: DayOfWeek): Int {
        var streak = 0
        var start = weekStart(today, weekStart)
        for (w in 0..MAX_WEEKS) {
            val (done, target) = weeklyProgress(h, marks, start, weekStart)
            if (done >= target) streak++ else if (w > 0) break
            start = start.minusWeeks(1)
        }
        return streak
    }

    /** Done this week and the week's target: seven for daily, the chosen days for weekly. */
    fun weeklyProgress(h: HabitRow, marks: Map<LocalDate, HabitMark>, today: LocalDate, weekStart: DayOfWeek): Pair<Int, Int> {
        val start = weekStartDate(today, weekStart)
        var done = 0
        for (i in 0..6) if (reached(h, marks[start.plusDays(i.toLong())])) done++
        val target = when (h.frequency) {
            "weekly" -> chosenDays(h).size
            "times_per_week" -> h.perWeek
            else -> 7
        }.coerceAtLeast(1)
        return done to target
    }

    /**
     * Whether a `times_per_week` habit has already met its quota for the week that contains [date]. Other cadences
     * have no weekly quota; a daily habit is bounded by each day's own target.
     */
    fun quotaReached(h: HabitRow, marks: Map<LocalDate, HabitMark>, date: LocalDate, first: DayOfWeek = DayOfWeek.MONDAY): Boolean {
        if (h.frequency != "times_per_week") return false
        val (done, target) = weeklyProgress(h, marks, date, first)
        return done >= target
    }

    /** The first day of the week containing [today], which is the default Monday unless the user chose another. */
    fun weekStartDate(today: LocalDate, first: DayOfWeek = DayOfWeek.MONDAY): LocalDate =
        today.with(TemporalAdjusters.previousOrSame(first))

    private fun weekStart(today: LocalDate, first: DayOfWeek): LocalDate = weekStartDate(today, first)

    private fun chosenDays(h: HabitRow): Set<Int> =
        h.daysOfWeek.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet()

    // Bounds keep a corrupt check-in history from looping forever.
    private const val MAX_LOOKBACK = 3650L
    private const val MAX_WEEKS = 520
}
