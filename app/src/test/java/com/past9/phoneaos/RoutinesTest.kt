package com.past9.phoneaos

import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.triggers.Routines
import androidx.work.ExistingWorkPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A routine's WHEN is the one the runner can actually keep (A10): daily, one-off, weekly and interval specs are read
 * back into a real next slot, an impossible time has no slot at all, and what the editor writes is what the runner
 * reads.
 */
class RoutinesTest {
    private val zone = ZoneId.systemDefault()
    private val monday = ZonedDateTime.of(LocalDate.of(2026, 10, 5), LocalTime.of(9, 0), zone)

    private fun routine(kind: String, spec: String, lastRunAt: Long? = null) =
        TriggerRow(name = "Routine", kind = kind, spec = spec, prompt = "Do it", lastRunAt = lastRunAt)

    @Test
    fun aRunningRoutineIsAppendedNotReplaced() {
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, Routines.policyFor(running = true))
        assertEquals(ExistingWorkPolicy.REPLACE, Routines.policyFor(running = false))
    }

    @Test
    fun aDailyRoutineWaitsForItsNextClockTime() {
        // 09:00 now, 07:00 daily: the next run is tomorrow morning, not today in the past.
        val next = Routines.nextRunIn(routine("daily", "07:00"), monday)!!
        assertEquals(monday.toLocalDate().plusDays(1).atTime(7, 0), monday.plusNanos(next * 1_000_000).toLocalDateTime())
        assertEquals(22 * 3_600_000L, next)

        // Later today is later today.
        assertEquals(3600_000L, Routines.nextRunIn(routine("daily", "10:00"), monday)!!)
        // The next slot is an instant the runner can arm.
        assertEquals(monday.toInstant().toEpochMilli() + 3600_000L, Routines.nextSlot(routine("daily", "10:00"), monday)!!)
    }

    @Test
    fun aOneOffRoutineIsNotScheduledInThePast() {
        val later = LocalDateTime.of(monday.toLocalDate(), LocalTime.of(10, 30))
        assertEquals(90 * 60_000L, Routines.nextRunIn(routine("at", later.toString()), monday)!!)
        val past = LocalDateTime.of(monday.toLocalDate(), LocalTime.of(8, 0)).toString()
        assertNull("a one-off already gone never runs again", Routines.nextRunIn(routine("at", past), monday))
        assertNotNull(Routines.nextSlot(routine("at", later.toString()), monday))
        assertEquals("the past one-off is reported as due",
            LocalDateTime.of(monday.toLocalDate(), LocalTime.of(8, 0)).atZone(zone).toInstant().toEpochMilli(),
            Routines.lastDue(routine("at", past), monday)!!)
    }

    @Test
    fun anIntervalRoutineCountsFromItsLastRun() {
        val now = monday.toInstant().toEpochMilli()
        assertEquals(90 * 60_000L, Routines.nextRunIn(routine("interval", "90"), monday)!!)
        val halfway = now - 30 * 60_000L
        assertEquals(60 * 60_000L, Routines.nextRunIn(routine("interval", "90", lastRunAt = halfway), monday)!!)
        // An overdue interval is due now, never in the past.
        assertEquals(0L, Routines.nextRunIn(routine("interval", "90", lastRunAt = now - 5 * 3_600_000L), monday)!!)
        // Email is checked on a fixed cadence, off the clock.
        assertEquals(15 * 60_000L, Routines.nextRunIn(routine("email", "from:bank@mybank.co.za"), monday)!!)
    }

    @Test
    fun impossibleSpecsNeverRunAndNeverClaimADueTime() {
        // 24:00, 07:60 and a day name that does not exist are refused by the same parser the editor validates with.
        assertNull(Routines.nextRunIn(routine("daily", "24:00"), monday))
        assertNull(Routines.nextRunIn(routine("daily", "07:60"), monday))
        assertNull(Routines.nextRunIn(routine("weekly", "XYZ 18:00"), monday))
        assertNull(Routines.nextRunIn(routine("at", "tomorrow at nine"), monday))
        // No slot, and no claim that one was missed.
        assertNull(Routines.nextSlot(routine("weekly", "XYZ 18:00"), monday))
        assertNull(Routines.lastDue(routine("daily", "24:00"), monday))
        assertNull("an unknown kind has no clock", Routines.nextRunIn(routine("notification", "a|b"), monday))
    }

    @Test
    fun routineSpecRoundTripsThroughTheEditorWriters() {
        // The editor writes a clock as HH:mm and the runner reads the same hour and minute back.
        val (h, m) = Routines.parseClock("07:05")!!
        val clock = Routines.clockSpec(h, m)
        assertEquals("07:05", clock)
        assertEquals(7 to 5, Routines.parseClock(clock))

        // A one-off is written as an ISO local date-time, read back unchanged (no seconds invented).
        val at = Routines.parseAt("2026-10-06T07:30")!!
        val written = Routines.atSpec(at)
        assertEquals("2026-10-06T07:30", written)
        assertEquals(at, Routines.parseAt(written))

        // Weekly keeps the same days and time after a write/read cycle.
        val weekly = Routines.parseWeekly("SUN 18:00")!!
        val again = Routines.parseWeekly("SUN " + Routines.clockSpec(weekly.second, weekly.third))!!
        assertEquals(weekly.first, again.first)
        assertEquals(weekly.second to weekly.third, again.second to again.third)
        assertTrue(Routines.nextRunIn(routine("weekly", "SUN 18:00"), monday)!! > 0)
    }
}
