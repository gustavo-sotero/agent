package com.past9.phoneaos

import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitMark
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.QuietState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The slot engine is pure: every cadence, window and quiet-hour rule is decided here, once. */
class HabitScheduleTest {
    private val day = LocalDate.of(2026, 11, 27) // a Friday
    private val quiet = QuietState(QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0)))

    private fun habit(
        time: String = "08:00",
        end: String = "",
        every: Int = 0,
        target: Int = 1,
        max: Int = 0,
        frequency: String = "daily",
        days: String = "",
        active: Boolean = true,
        intensity: String = "normal",
        urgent: Boolean = false,
        perWeek: Int = 0,
    ) = HabitRow(title = "Water", frequency = frequency, daysOfWeek = days, preferredTime = time,
        windowEnd = end, everyMin = every, dailyTarget = target, maxPerDay = max, active = active,
        reminderIntensity = intensity, urgent = urgent, perWeek = perWeek, createdAt = 0)

    @Test
    fun aFinishedWeekWaitsForNextWeek() {
        val h = habit(frequency = "times_per_week", perWeek = 3)
        val monday = LocalDate.of(2026, 11, 23)
        val marks = mapOf(
            monday to HabitMark("done", 1),
            monday.plusDays(1) to HabitMark("done", 1),
            monday.plusDays(2) to HabitMark("done", 1),
        )
        val now = day.atTime(7, 0).atZone(ZoneId.systemDefault())
        val next = HabitSchedule.nextSlot(h, now, day, null, quiet, marks)
        assertEquals(LocalDate.of(2026, 11, 30), next!!.toLocalDate())
        assertEquals(LocalTime.of(8, 0), next.toLocalTime())
    }

    @Test
    fun aWindowEveryHourIsInclusive() {
        val slots = HabitSchedule.slots(habit(end = "22:00", every = 60), day, quiet)
        assertEquals(15, slots.size)
        assertEquals(LocalTime.of(8, 0), slots.first().toLocalTime())
        assertEquals(LocalTime.of(22, 0), slots.last().toLocalTime())
    }

    @Test
    fun aWindowEveryTwoHoursHasEightSlots() {
        assertEquals(8, HabitSchedule.slots(habit(end = "22:00", every = 120), day, quiet).size)
    }

    @Test
    fun noWindowMeansOneReminderAtThePreferredTime() {
        val slots = HabitSchedule.slots(habit(time = "18:30"), day, quiet)
        assertEquals(listOf(LocalTime.of(18, 30)), slots.map { it.toLocalTime() })
    }

    @Test
    fun quietSlotsAreDroppedNotShifted() {
        // 07:00 is quiet; the first kept slot is 08:00, and 08:00 is still 08:00.
        val early = QuietState(QuietHours(LocalTime.of(23, 0), LocalTime.of(8, 0)))
        val slots = HabitSchedule.slots(habit(end = "10:00", every = 60), day, early)
        assertEquals(listOf(LocalTime.of(8, 0), LocalTime.of(9, 0), LocalTime.of(10, 0)), slots.map { it.toLocalTime() })
    }

    @Test
    fun anUrgentInsistentHabitKeepsItsQuietSlot() {
        // 06:00 sits inside quiet hours; the urgent promise is that this reminder still happens there.
        val slots = HabitSchedule.slots(habit(time = "06:00", intensity = "insistent", urgent = true), day, quiet)
        assertEquals(listOf(LocalTime.of(6, 0)), slots.map { it.toLocalTime() })
    }

    @Test
    fun allModeMakesEvenAnUrgentInsistentHabitWait() {
        val all = QuietState(quiet.hours, QuietMode.ALL)
        assertEquals(0, HabitSchedule.slots(habit(time = "06:00", intensity = "insistent", urgent = true), day, all).size)
        val urgentHabit = habit(time = "06:00", intensity = "insistent", urgent = true)
        assertEquals(true, HabitSchedule.breaksThrough(urgentHabit, QuietMode.URGENT))
        assertEquals(false, HabitSchedule.breaksThrough(urgentHabit, QuietMode.ALL))
        assertEquals(false, HabitSchedule.breaksThrough(habit(time = "06:00", intensity = "normal", urgent = true), QuietMode.URGENT))
    }

    @Test
    fun quietHoursStillApplyToEverythingUrgencyCannotReach() {
        // Same clock, same flag: only the insistent profile has an urgent promise to keep.
        assertEquals(0, HabitSchedule.slots(habit(time = "06:00", urgent = true), day, quiet).size)
        assertEquals(0, HabitSchedule.slots(habit(time = "06:00", intensity = "insistent"), day, quiet).size)
    }

    @Test
    fun theCapIsNinetySixSlots() {
        assertEquals(96, HabitSchedule.slots(habit(end = "22:00", every = 5), day, quiet).size)
        assertEquals(4, HabitSchedule.slots(habit(end = "22:00", every = 60, max = 4), day, quiet).size)
    }

    @Test
    fun aDstDayKeepsOneSlotPerWallClockTime() {
        val lisbon = ZoneId.of("Europe/Lisbon")
        val slots = HabitSchedule.slots(habit(end = "22:00", every = 60), LocalDate.of(2026, 3, 29), QuietState(QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0))))
        assertEquals(15, slots.size)
        assertEquals(lisbon, slots.first().atZone(lisbon).zone)
    }

    @Test
    fun nextSlotSkipsAPastTime() {
        val zone = ZoneId.of("Europe/Lisbon")
        val now = ZonedDateTime.of(day, LocalTime.of(7, 0), zone)
        assertEquals(ZonedDateTime.of(day, LocalTime.of(8, 0), zone), HabitSchedule.nextSlot(habit(), now, day, null, quiet))
    }

    @Test
    fun nextSlotMovesToTomorrowWhenTodayIsDone() {
        val zone = ZoneId.of("Europe/Lisbon")
        val now = ZonedDateTime.of(day, LocalTime.of(9, 0), zone)
        val reached = HabitSchedule.nextSlot(habit(target = 8), now, day, HabitMark("partial", 8), quiet)
        assertEquals(day.plusDays(1), reached!!.toLocalDate())
        assertEquals(LocalTime.of(8, 0), reached.toLocalTime())
        assertNull(HabitSchedule.nextSlot(habit(target = 8, active = false), now, day, null, quiet))
    }

    @Test
    fun nextSlotRespectsTheWeeklyDays() {
        val zone = ZoneId.of("Europe/Lisbon")
        val mondayOnly = habit(frequency = "weekly", days = "1")
        // Friday: the next Monday.
        val next = HabitSchedule.nextSlot(mondayOnly, ZonedDateTime.of(day, LocalTime.of(9, 0), zone), day, null, quiet)
        assertEquals(DayOfWeek.MONDAY, next!!.dayOfWeek)
        assertEquals(day.plusDays(3), next.toLocalDate())
    }

    @Test
    fun intervalDoublesAndResets() {
        assertEquals(60, HabitSchedule.intervalFor(habit(every = 60), 0))
        assertEquals(120, HabitSchedule.intervalFor(habit(every = 60), 2))
        assertEquals(240, HabitSchedule.intervalFor(habit(every = 60), 4))
        assertEquals(720, HabitSchedule.intervalFor(habit(every = 480), 4))
        assertEquals(0, HabitSchedule.intervalFor(habit(), 4))
    }

    @Test
    fun normaliseKeepsOnlyAValidWindow() {
        val one = HabitSchedule.normalise(habit(end = "22:00", every = 0, target = 0, max = 500).copy(unit = "  glasses of water  "))
        assertEquals("", one.windowEnd)
        assertEquals(0, one.everyMin)
        assertEquals(1, one.dailyTarget)
        assertEquals("glasses of w", one.unit)
        assertEquals(96, one.maxPerDay)
        val backwards = HabitSchedule.normalise(habit(time = "18:00", end = "09:00", every = 60))
        assertEquals("18:00", backwards.preferredTime)
        assertEquals("", backwards.windowEnd)
        assertEquals(0, backwards.everyMin)
        // Urgency survives only on the profile that can act on it.
        assertEquals(true, HabitSchedule.normalise(habit(intensity = "insistent", urgent = true)).urgent)
        assertEquals(false, HabitSchedule.normalise(habit(intensity = "normal", urgent = true)).urgent)
        assertEquals(false, HabitSchedule.normalise(habit(intensity = "none", urgent = true)).urgent)
    }

    @Test
    fun reachedNeedsTheTargetAndNeutralDaysAreNotReached() {
        val water = habit(target = 8)
        assertEquals(false, HabitPlan.reached(water, HabitMark("partial", 3)))
        assertEquals(true, HabitPlan.reached(water, HabitMark("partial", 8)))
        assertEquals(true, HabitPlan.reached(water, HabitMark("done", 0)))
        assertEquals(false, HabitPlan.reached(water, HabitMark("paused", 8)))
        assertEquals(8 to 8, HabitPlan.dayProgress(water, mapOf(day to HabitMark("partial", 8)), day))
        assertEquals(3 to 8, HabitPlan.dayProgress(water, mapOf(day to HabitMark("partial", 3)), day))
    }
}
