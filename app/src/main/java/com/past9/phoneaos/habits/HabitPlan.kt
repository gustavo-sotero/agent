package com.past9.phoneaos.habits

import com.past9.phoneaos.data.HabitRow
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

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

    /**
     * Done over applicable days in the last [days] dates ending at [today]. Paused and
     * not-applicable days are neutral (they leave the denominator); a missing mark counts as a
     * missed applicable day, which is what makes the rate honest.
     */
    fun rate(h: HabitRow, marks: Map<LocalDate, String>, days: Int, today: LocalDate): Double? {
        if (days <= 0) return null
        var done = 0
        var applicable = 0
        for (i in 0 until days) {
            val date = today.minusDays(i.toLong())
            if (!applies(h, date)) continue
            when (marks[date]) {
                PAUSED, NOT_APPLICABLE -> Unit
                DONE -> {
                    done++
                    applicable++
                }
                else -> applicable++
            }
        }
        return if (applicable == 0) null else done.toDouble() / applicable
    }

    /**
     * Consecutive applicable days with a done mark, walking back from [today]. Partial is
     * skipped (V11): it neither counts nor breaks the run. Paused and not-applicable are
     * neutral too, and a still-open today does not break the run before it ends.
     */
    fun dayStreak(h: HabitRow, marks: Map<LocalDate, String>, today: LocalDate): Int {
        var streak = 0
        for (i in 0..MAX_LOOKBACK) {
            val date = today.minusDays(i.toLong())
            if (!applies(h, date)) continue
            when (marks[date]) {
                DONE -> streak++
                PARTIAL, PAUSED, NOT_APPLICABLE -> continue
                null -> if (i > 0) break
            }
        }
        return streak
    }

    /**
     * Whole weeks whose target was met, walking back from the week that contains [today]. The
     * current week may already count before it ends (B18); an unmet current week does not wipe
     * out the weeks before it.
     */
    fun weekStreak(h: HabitRow, marks: Map<LocalDate, String>, today: LocalDate, weekStart: DayOfWeek): Int {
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
    fun weeklyProgress(h: HabitRow, marks: Map<LocalDate, String>, today: LocalDate, weekStart: DayOfWeek): Pair<Int, Int> {
        val start = weekStart(today, weekStart)
        var done = 0
        for (i in 0..6) if (marks[start.plusDays(i.toLong())] == DONE) done++
        val target = when (h.frequency) {
            "weekly" -> chosenDays(h).size
            "times_per_week" -> h.perWeek
            else -> 7
        }.coerceAtLeast(1)
        return done to target
    }

    private fun weekStart(today: LocalDate, first: DayOfWeek): LocalDate =
        today.with(TemporalAdjusters.previousOrSame(first))

    private fun chosenDays(h: HabitRow): Set<Int> =
        h.daysOfWeek.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }.toSet()

    // Bounds keep a corrupt check-in history from looping forever.
    private const val MAX_LOOKBACK = 3650L
    private const val MAX_WEEKS = 520
}
