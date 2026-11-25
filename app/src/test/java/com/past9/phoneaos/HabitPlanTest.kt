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

    private fun marks(vararg pairs: Pair<LocalDate, String>) = mapOf(*pairs)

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
        assertNull(HabitPlan.rate(habit(frequency = "weekly", days = ""), emptyMap(), days = 30, today = today))
    }

    @Test
    fun theLocalDateFollowsTheZone() {
        // 23:30 UTC on 29 March is already 00:30 on 30 March in Lisbon (summer time).
        assertEquals(
            LocalDate.of(2026, 3, 30),
            HabitPlan.today(ZoneId.of("Europe/Lisbon"), Instant.parse("2026-03-29T23:30:00Z")),
        )
    }
}
