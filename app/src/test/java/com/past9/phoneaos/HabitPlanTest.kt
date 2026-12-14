package com.past9.phoneaos

import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class HabitPlanTest {
    // A Wednesday, so the week around it starts on Monday 23 November 2026.
    private val today = LocalDate.of(2026, 11, 25)

    private fun habit(
        frequency: String = "daily",
        days: String = "",
        perWeek: Int = 0,
    ) = HabitRow(title = "Walk", frequency = frequency, daysOfWeek = days, perWeek = perWeek, createdAt = 0)

    private fun marks(vararg pairs: Pair<LocalDate, String>) =
        pairs.associate { it.first to com.past9.phoneaos.habits.HabitMark(it.second, if (it.second == "done") 1 else 0) }

    @Test
    fun aTimesPerWeekHabitStopsAtItsWeeklyQuota() {
        val h = habit(frequency = "times_per_week", perWeek = 3)
        val monday = HabitPlan.weekStartDate(today)
        val three = marks(monday to "done", monday.plusDays(1) to "done", today to "done")
        assertTrue(HabitPlan.quotaReached(h, three, today))
        assertFalse("a new week starts the quota over", HabitPlan.quotaReached(h, three, today.plusWeeks(1)))
        val two = marks(monday to "done", monday.plusDays(1) to "done")
        assertFalse(HabitPlan.quotaReached(h, two, today))
        assertFalse("a daily habit has no weekly quota", HabitPlan.quotaReached(habit(), three, today))
    }

    @Test
    fun pausedAndNotApplicableAreNeutral() {
        val d1 = today.minusDays(2)
        val d2 = today.minusDays(1)
        val d3 = today
        val m = marks(d1 to "done", d2 to "paused", d3 to "done")
        assertEquals(2, HabitPlan.dayStreak(habit(frequency = "daily"), m, today = d3))
    }

    @Test
    fun partialIsSkippedNotCounted() {
        val m = marks(
            today.minusDays(2) to "done",
            today.minusDays(1) to "partial",
            today to "done",
        )
        assertEquals(2, HabitPlan.dayStreak(habit(), m, today))
    }

    @Test
    fun weeklyTargetMetMidWeekCounts() {
        val h = habit(frequency = "times_per_week", perWeek = 3)
        val m = marks(
            today.minusDays(2) to "done",
            today.minusDays(1) to "done",
            today to "done",
        )
        assertEquals(3 to 3, HabitPlan.weeklyProgress(h, m, today, DayOfWeek.MONDAY))
        assertEquals(1, HabitPlan.weekStreak(h, m, today, DayOfWeek.MONDAY))
    }

    @Test
    fun rateIgnoresNeutralDays() {
        val m = marks(
            today.minusDays(6) to "done",
            today.minusDays(5) to "done",
            today.minusDays(4) to "done",
            today.minusDays(3) to "paused",
            today.minusDays(2) to "not_applicable",
        )
        val rate = HabitPlan.rate(habit(), m, days = 7, today = today)!!
        assertEquals(0.6, rate, 0.0001)
    }

    @Test
    fun dstChangeKeepsOneDayPerDate() {
        val zone = ZoneId.of("Europe/Lisbon")
        val end = LocalDate.of(2026, 3, 30)
        val m = marks(
            LocalDate.of(2026, 3, 27) to "done",
            LocalDate.of(2026, 3, 28) to "done",
            LocalDate.of(2026, 3, 29) to "done",
            LocalDate.of(2026, 3, 30) to "done",
        )
        assertEquals(4, HabitPlan.dayStreak(habit(), m, end))
        assertEquals(end, HabitPlan.today(zone, Instant.parse("2026-03-30T10:00:00Z")))
    }

    @Test
    fun yearBoundaryKeepsTheStreak() {
        val end = LocalDate.of(2027, 1, 1)
        val m = marks(
            LocalDate.of(2026, 12, 30) to "done",
            LocalDate.of(2026, 12, 31) to "done",
            end to "done",
        )
        assertEquals(3, HabitPlan.dayStreak(habit(), m, end))
    }

    @Test
    fun weeklyHabitAppliesOnlyOnItsDays() {
        val h = habit(frequency = "weekly", days = "1,3,5")
        assertTrue(HabitPlan.applies(h, LocalDate.of(2026, 11, 23)))  // Monday
        assertFalse(HabitPlan.applies(h, LocalDate.of(2026, 11, 24))) // Tuesday
        assertTrue(HabitPlan.applies(h, LocalDate.of(2026, 11, 25)))  // Wednesday
    }

    @Test
    fun rateIsNullWithoutApplicableDays() {
        assertNull(HabitPlan.rate(habit(frequency = "weekly", days = ""), emptyMap<LocalDate, com.past9.phoneaos.habits.HabitMark>(), days = 30, today = today))
    }

    @Test
    fun theLocalDateFollowsTheZone() {
        // 23:30 UTC on 29 March is already 00:30 on 30 March in Lisbon (summer time).
        assertEquals(
            LocalDate.of(2026, 3, 30),
            HabitPlan.today(ZoneId.of("Europe/Lisbon"), Instant.parse("2026-03-29T23:30:00Z")),
        )
    }

    @Test
    fun the2027DstTransitionsNeitherDuplicateNorSkipADay() {
        val zone = ZoneId.of("Europe/Lisbon")
        // Gap: 01:00 WET becomes 02:00 WEST on Sunday 28 March 2027.
        assertEquals(LocalDate.of(2027, 3, 28), HabitPlan.today(zone, Instant.parse("2027-03-28T01:00:00Z")))
        // Overlap: 02:00 WEST becomes 01:00 WET on Sunday 31 October 2027; the date stays the same.
        assertEquals(LocalDate.of(2027, 10, 31), HabitPlan.today(zone, Instant.parse("2027-10-31T01:00:00Z")))

        val gap = marks(
            LocalDate.of(2027, 3, 26) to "done",
            LocalDate.of(2027, 3, 27) to "done",
            LocalDate.of(2027, 3, 28) to "done",
        )
        assertEquals(3, HabitPlan.dayStreak(habit(), gap, LocalDate.of(2027, 3, 28)))
        val overlap = marks(
            LocalDate.of(2027, 10, 30) to "done",
            LocalDate.of(2027, 10, 31) to "done",
            LocalDate.of(2027, 11, 1) to "done",
        )
        assertEquals(3, HabitPlan.dayStreak(habit(), overlap, LocalDate.of(2027, 11, 1)))
    }

    @Test
    fun aNonMondayWeekStartIsHonored() {
        val sunday = LocalDate.of(2026, 11, 29)
        val h = habit(frequency = "times_per_week", perWeek = 3)
        val m = marks(
            LocalDate.of(2026, 11, 23) to "done",
            LocalDate.of(2026, 11, 24) to "done",
            LocalDate.of(2026, 11, 25) to "done",
        )
        assertEquals(sunday, HabitPlan.weekStartDate(sunday, DayOfWeek.SUNDAY))
        assertEquals(LocalDate.of(2026, 11, 23), HabitPlan.weekStartDate(sunday, DayOfWeek.MONDAY))
        // Sunday opens a fresh week, so the three check-ins from the week before do not count.
        assertEquals(0 to 3, HabitPlan.weeklyProgress(h, m, sunday, DayOfWeek.SUNDAY))
        assertFalse(HabitPlan.quotaReached(h, m, sunday, DayOfWeek.SUNDAY))
        // With Monday as the first day those three are this week's quota.
        assertTrue(HabitPlan.quotaReached(h, m, sunday, DayOfWeek.MONDAY))
    }

    @Test
    fun aWeekCrossingIntoTheNextYearCountsOnce() {
        // Monday 28 December 2026 opens the ISO week that ends on Sunday 3 January 2027.
        val monday = LocalDate.of(2026, 12, 28)
        val h = habit(frequency = "times_per_week", perWeek = 3)
        val m = marks(
            LocalDate.of(2026, 12, 31) to "done",
            LocalDate.of(2027, 1, 1) to "done",
            LocalDate.of(2027, 1, 2) to "done",
        )
        assertEquals(3 to 3, HabitPlan.weeklyProgress(h, m, LocalDate.of(2027, 1, 2), DayOfWeek.MONDAY))
        assertEquals(1, HabitPlan.weekStreak(h, m, LocalDate.of(2027, 1, 2), DayOfWeek.MONDAY))
        assertEquals(DayOfWeek.MONDAY, monday.dayOfWeek)
    }
}
