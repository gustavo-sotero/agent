package com.past9.phoneaos.calendar

import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The grid, the agenda and what lands on them: six weeks, the person's week start, tasks by due date, and the habits
 * that expect a check-in that day — never a routine, which is work the agent runs, not a commitment to plan around.
 */
class CalendarPlanTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private val now = LocalDateTime.of(2026, 1, 1, 0, 0).atZone(zone).toInstant().toEpochMilli()

    private fun at(y: Int, m: Int, d: Int, h: Int = 9): Long =
        LocalDateTime.of(y, m, d, h, 0).atZone(zone).toInstant().toEpochMilli()

    private fun task(due: Long?) = TaskRow(title = "Water the plants", owner = "user", dueAt = due)

    private fun habit(
        frequency: String = "daily",
        days: String = "",
        perWeek: Int = 0,
        time: String = "08:00",
        active: Boolean = true,
    ) = HabitRow(title = "Stretch", frequency = frequency, daysOfWeek = days, perWeek = perWeek, preferredTime = time, active = active, createdAt = now - 86_400_000L)

    private fun routine(kind: String, spec: String, enabled: Boolean = true) =
        TriggerRow(name = "Morning", kind = kind, spec = spec, prompt = "Brief me", enabled = enabled)

    private fun february(
        weekStart: DayOfWeek,
        tasks: List<TaskRow> = emptyList(),
        habits: List<HabitRow> = emptyList(),
    ) = CalendarPlan.monthCells(YearMonth.of(2026, 2), weekStart, tasks, habits, now, zone)

    @Test fun aMonthIsAlwaysSixWeeksStartingOnTheChosenWeekStart() {
        val monday = february(DayOfWeek.MONDAY)
        assertEquals(42, monday.size)
        assertEquals(LocalDate.of(2026, 1, 26), monday.first().date)
        assertEquals(LocalDate.of(2026, 3, 8), monday.last().date)

        val sunday = february(DayOfWeek.SUNDAY)
        assertEquals(LocalDate.of(2026, 2, 1), sunday.first().date)
        assertEquals(LocalDate.of(2026, 3, 14), sunday.last().date)
    }

    @Test fun aMonthStepKeepsTheDayAndClampsToTheShorterMonth() {
        assertEquals(LocalDate.of(2026, 2, 28), CalendarPlan.monthStep(LocalDate.of(2026, 1, 31), 1))
        assertEquals(LocalDate.of(2026, 2, 28), CalendarPlan.monthStep(LocalDate.of(2026, 3, 31), -1))
        assertEquals(LocalDate.of(2026, 4, 15), CalendarPlan.monthStep(LocalDate.of(2026, 3, 15), 1))
        assertEquals(LocalDate.of(2025, 12, 31), CalendarPlan.monthStep(LocalDate.of(2026, 1, 31), -1))
    }

    @Test fun theScreenSleepsExactlyUntilTheNextDayStarts() {
        val noon = LocalDateTime.of(2026, 3, 28, 12, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(12 * 3_600_000L, CalendarPlan.millisUntilDayChange(noon, zone))
    }

    @Test fun aShortSpringForwardDaySleepsLessThanTwentyFourHours() {
        // 29 March 2026 is 23 h long in Lisbon: from 00:30 the next day starts 22 h 30 min later, not 23 h 30 min.
        val justAfterMidnight = LocalDateTime.of(2026, 3, 29, 0, 30).atZone(zone).toInstant().toEpochMilli()
        assertEquals(23 * 3_600_000L - 30 * 60_000L, CalendarPlan.millisUntilDayChange(justAfterMidnight, zone))
    }

    @Test fun aLongFallBackDaySleepsMoreThanTwentyFourHours() {
        // 25 October 2026 is 25 h long in Lisbon: from 00:30 the next day starts 24 h 30 min later.
        val justAfterMidnight = LocalDateTime.of(2026, 10, 25, 0, 30).atZone(zone).toInstant().toEpochMilli()
        assertEquals(25 * 3_600_000L - 30 * 60_000L, CalendarPlan.millisUntilDayChange(justAfterMidnight, zone))
    }

    @Test fun theLastMillisecondOfTheDaySleepsOneMillisecond() {
        val last = LocalDateTime.of(2026, 2, 11, 0, 0).atZone(zone).toInstant().toEpochMilli() - 1
        assertEquals(1L, CalendarPlan.millisUntilDayChange(last, zone))
    }

    @Test fun aClockAtMidnightWaitsAWholeDayForTheNextChange() {
        val midnight = LocalDateTime.of(2026, 2, 10, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals(24 * 3_600_000L, CalendarPlan.millisUntilDayChange(midnight, zone))
    }

    @Test fun aTaskWithADueDateSitsOnThatDayOnly() {
        val cells = february(DayOfWeek.MONDAY, tasks = listOf(task(at(2026, 2, 10))))
        val marked = cells.filter { it.entries.isNotEmpty() }
        assertEquals(1, marked.size)
        assertEquals(LocalDate.of(2026, 2, 10), marked.single().date)
        assertTrue(marked.single().entries.single() is CalendarEntry.Task)
    }

    @Test fun anUndatedTaskIsOnNoDay() {
        assertTrue(february(DayOfWeek.MONDAY, tasks = listOf(task(null))).all { it.entries.isEmpty() })
    }

    @Test fun aDailyHabitAppearsOnEveryDayInTheGrid() {
        val cells = february(DayOfWeek.MONDAY, habits = listOf(habit()))
        assertEquals(LocalDate.of(2026, 1, 26), cells.first().date)
        assertTrue(cells.all { cell -> cell.entries.any { it is CalendarEntry.Habit } })
    }

    @Test fun aWeeklyHabitAppearsOnlyOnItsWeekday() {
        val cells = february(DayOfWeek.MONDAY, habits = listOf(habit(frequency = "weekly", days = "1")))
        val marked = cells.filter { it.entries.isNotEmpty() }
        assertEquals(6, marked.size) // Jan 26 + five Mondays inside the February grid, up to Mar 2
        assertTrue(marked.all { it.date.dayOfWeek == DayOfWeek.MONDAY })
    }

    @Test fun aTimesPerWeekHabitCountsOnEveryDay() {
        // The weekly budget is spent by any day, so the habit is a candidate every day: that is HabitPlan's own rule.
        val cells = february(DayOfWeek.MONDAY, habits = listOf(habit(frequency = "times_per_week", perWeek = 3)))
        assertTrue(cells.all { cell -> cell.entries.any { it is CalendarEntry.Habit } })
    }

    @Test fun anArchivedHabitIsOnNoDay() {
        assertTrue(february(DayOfWeek.MONDAY, habits = listOf(habit(active = false))).all { it.entries.isEmpty() })
    }

    @Test fun theAgendaNeverWalksMoreThanFourteenDays() {
        // Business rule 10: however many days the caller asks for, the walk stops at 14.
        val many = (0 until 30).map { task(at(2026, 2, 1) + it * 86_400_000L) }
        val agenda = CalendarPlan.agenda(LocalDate.of(2026, 2, 1), 30, DayOfWeek.MONDAY, many, emptyList(), now, zone, max = 100)
        assertEquals(14, agenda.size)
        assertEquals(LocalDate.of(2026, 2, 14), agenda.last().date)
    }

    @Test fun aDayListsEverythingByTheInstantItHappens() {
        val tasks = listOf(task(at(2026, 2, 10, 20)), task(at(2026, 2, 10, 7)))
        val cells = february(DayOfWeek.MONDAY, tasks = tasks, habits = listOf(habit(time = "08:00")))
        val day = cells.single { it.date == LocalDate.of(2026, 2, 10) }
        assertEquals(3, day.entries.size)
        assertTrue(day.entries[0] is CalendarEntry.Task)
        assertEquals(7, LocalDateTime.ofInstant(Instant.ofEpochMilli((day.entries[0] as CalendarEntry.Task).task.dueAt!!), zone).hour)
        assertTrue(day.entries[1] is CalendarEntry.Habit)
        assertTrue(day.entries[2] is CalendarEntry.Task)
        assertEquals(20, LocalDateTime.ofInstant(Instant.ofEpochMilli((day.entries[2] as CalendarEntry.Task).task.dueAt!!), zone).hour)
    }

    @Test fun anUnreadablePreferredTimeStillLandsOnItsDay() {
        val cells = february(DayOfWeek.MONDAY, habits = listOf(habit(time = "half past eight")))
        val day = cells.single { it.date == LocalDate.of(2026, 2, 10) }
        val entry = day.entries.single() as CalendarEntry.Habit
        assertEquals(LocalTime.MIDNIGHT, Instant.ofEpochMilli(entry.dueAt).atZone(zone).toLocalTime())
    }

    @Test fun theSpringForwardDayKeepsTheLocalTime() {
        val cells = CalendarPlan.monthCells(YearMonth.of(2026, 3), DayOfWeek.MONDAY,
            emptyList(), listOf(habit(time = "09:00")), now, zone)
        val slots = cells.filter { it.entries.isNotEmpty() }.map { (it.entries.single() as CalendarEntry.Habit).dueAt }
        val before = slots.single { LocalDate.ofInstant(Instant.ofEpochMilli(it), zone) == LocalDate.of(2026, 3, 28) }
        val during = slots.single { LocalDate.ofInstant(Instant.ofEpochMilli(it), zone) == LocalDate.of(2026, 3, 29) }
        assertEquals(LocalTime.of(9, 0), Instant.ofEpochMilli(before).atZone(zone).toLocalTime())
        assertEquals(LocalTime.of(9, 0), Instant.ofEpochMilli(during).atZone(zone).toLocalTime())
        assertEquals(23 * 3_600_000L, during - before)
    }

    @Test fun aWeekShowsSevenDaysFromTheAnchor() {
        val cells = CalendarPlan.weekCells(LocalDate.of(2026, 2, 11), DayOfWeek.MONDAY, emptyList(),
            listOf(habit()), now, zone)
        assertEquals(7, cells.size)
        assertEquals(LocalDate.of(2026, 2, 9), cells.first().date)
        assertEquals(LocalDate.of(2026, 2, 15), cells.last().date)
    }

    @Test fun theAgendaStartsOnTheChosenDayAndSkipsEmptyOnes() {
        val tasks = listOf(task(at(2026, 2, 10)), task(at(2026, 2, 12)))
        val agenda = CalendarPlan.agenda(LocalDate.of(2026, 2, 10), 5, DayOfWeek.MONDAY, tasks, emptyList(), now, zone, max = 30)
        assertEquals(listOf(LocalDate.of(2026, 2, 10), LocalDate.of(2026, 2, 12)), agenda.map { it.date })
    }

    @Test fun theAgendaCapHoldsEvenWhenACallerAsksForMoreThanThirty() {
        // Business rule 10 bounds the engine itself, not only the screen that passes AGENDA_MAX.
        val many = (0 until 5).flatMap { day ->
            (0 until 12).map { hour -> task(at(2026, 2, 10 + day, 5) + hour * 3_600_000L) }
        }
        val agenda = CalendarPlan.agenda(LocalDate.of(2026, 2, 10), 14, DayOfWeek.MONDAY, many, emptyList(), now, zone, max = 100)
        assertEquals(30, agenda.sumOf { it.entries.size })
    }

    @Test fun theAgendaIsCappedAtThirtyEntries() {
        // Unequal days, so a whole-day drop cannot produce 30: the cut has to fall inside 12 February.
        val many = (0 until 12).map { task(at(2026, 2, 10, 5) + it * 3_600_000L) } +
            (0 until 12).map { task(at(2026, 2, 11, 5) + it * 3_600_000L) } +
            (0 until 12).map { task(at(2026, 2, 12, 5) + it * 3_600_000L) }
        val agenda = CalendarPlan.agenda(LocalDate.of(2026, 2, 10), 14, DayOfWeek.MONDAY, many, emptyList(), now, zone, max = 30)
        assertEquals(30, agenda.sumOf { it.entries.size })
        assertEquals(listOf(LocalDate.of(2026, 2, 10), LocalDate.of(2026, 2, 11), LocalDate.of(2026, 2, 12)), agenda.map { it.date })
        // 12 + 12 + the first 6 of 12 February: the thirtieth entry is still that day, never a fourth one.
        assertEquals(6, agenda.last().entries.size)
        assertTrue(agenda.none { it.date == LocalDate.of(2026, 2, 13) })
    }

    @Test fun anIntervalRoutineHasNoWallClockSlot() {
        assertEquals(emptyList<Long>(), CalendarPlan.routineSlots(routine("interval", "60"), 0, Long.MAX_VALUE / 2, zone))
    }

    @Test fun aDailyRoutineShowsOneSlotPerDayAtItsClock() {
        val from = LocalDate.of(2026, 2, 10).atTime(0, 0).atZone(zone).toInstant().toEpochMilli()
        val slots = CalendarPlan.routineSlots(routine("daily", "08:30"), from, from + 2 * 86_400_000L, zone)
        assertEquals(listOf(LocalDate.of(2026, 2, 10), LocalDate.of(2026, 2, 11)), slots.map { LocalDate.ofInstant(Instant.ofEpochMilli(it), zone) })
        assertTrue(slots.all { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() == LocalTime.of(8, 30) })
    }

    @Test fun aNightlyRoutineIsReadLikeADailyOne() {
        val from = LocalDate.of(2026, 2, 10).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val slots = CalendarPlan.routineSlots(routine("nightly", "23:15"), from, from + 86_400_000L, zone)
        assertEquals(LocalTime.of(23, 15), Instant.ofEpochMilli(slots.single()).atZone(zone).toLocalTime())
    }

    @Test fun aSlotOnTheBoundaryIsIncludedAndTheEndIsNot() {
        val start = LocalDate.of(2026, 2, 10).atTime(8, 30).atZone(zone).toInstant().toEpochMilli()
        // The walk starts one millisecond early so a slot exactly at `from` is drawn; a slot at `to` is not.
        val slots = CalendarPlan.routineSlots(routine("daily", "08:30"), start, start + 86_400_000L, zone)
        assertEquals(listOf(start), slots)
    }

    @Test fun aDisabledOrUntimedRoutineHasNoSlot() {
        assertTrue(CalendarPlan.routineSlots(routine("daily", "08:30", enabled = false), 0, Long.MAX_VALUE / 2, zone).isEmpty())
        assertTrue(CalendarPlan.routineSlots(routine("daily", "half past eight"), 0, Long.MAX_VALUE / 2, zone).isEmpty())
        assertTrue(CalendarPlan.routineSlots(routine("weekly", "FUNDAY 08:30"), 0, Long.MAX_VALUE / 2, zone).isEmpty())
    }

    @Test fun aWeeklyRoutineOnlyLandsOnItsDays() {
        // 2026-02-09 is a Monday, so a Monday-to-Thursday window holds one Monday and one Wednesday.
        val from = LocalDate.of(2026, 2, 9).atTime(0, 0).atZone(zone).toInstant().toEpochMilli()
        val slots = CalendarPlan.routineSlots(routine("weekly", "MON,WED 08:30"), from, from + 3 * 86_400_000L, zone)
        assertEquals(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), slots.map { Instant.ofEpochMilli(it).atZone(zone).dayOfWeek })
    }

    @Test fun aOneOffRoutineOnlyShowsItsMoment() {
        val moment = at(2026, 2, 12, 14)
        val slots = CalendarPlan.routineSlots(routine("at", "2026-02-12 14:00"), moment - 86_400_000L, moment + 86_400_000L, zone)
        assertEquals(listOf(moment), slots)
        assertTrue("a past moment has no next slot", CalendarPlan.routineSlots(routine("at", "2026-02-12 14:00"), moment + 1, moment + 86_400_000L, zone).isEmpty())
    }
}
