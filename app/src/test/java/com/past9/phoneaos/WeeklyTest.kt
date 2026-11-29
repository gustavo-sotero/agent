package com.past9.phoneaos

import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.triggers.Routines
import org.junit.Assert.*
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class WeeklyTest {
    private val mon = ZonedDateTime.of(2026, 10, 5, 19, 0, 0, 0, ZoneId.of("Africa/Johannesburg")) // Monday 19:00

    @Test fun parses() {
        assertEquals(Triple(setOf(7), 18, 0), Routines.parseWeekly("SUN 18:00"))
        assertEquals(Triple(setOf(1, 3, 5), 7, 30), Routines.parseWeekly("mon,wed,fri 07:30"))
        assertNull(Routines.parseWeekly("18:00"))
        assertNull(Routines.parseWeekly("XYZ 18:00"))
    }
    @Test fun nextSunday() {
        val ms = Routines.nextRunIn(TriggerRow(name = "Plan", kind = "weekly", spec = "SUN 18:00", prompt = ""), mon)!!
        assertEquals(mon.plusDays(6).withHour(18), mon.plusNanos(ms * 1_000_000))
    }
    @Test fun laterToday() {
        val ms = Routines.nextRunIn(TriggerRow(name = "x", kind = "weekly", spec = "MON 20:00", prompt = ""), mon)!!
        assertEquals(3_600_000L, ms)
    }
    @Test fun labels() {
        assertEquals("Every Sunday at 18:00", Routines.weeklyLabel("SUN 18:00"))
        assertEquals("Every weekday at 07:30", Routines.weeklyLabel("MON,TUE,WED,THU,FRI 07:30"))
    }

    /**
     * A time the phone cannot run is refused while he types it, not saved and silently never fired: 24:00, 07:60
     * and a one-digit minute are all invalid, and a real one comes back exactly as it was.
     */
    @Test
    fun invalidRoutineTimeIsRejectedInline() {
        assertNull(com.past9.phoneaos.triggers.Routines.parseClock("24:00"))
        assertNull(com.past9.phoneaos.triggers.Routines.parseClock("07:60"))
        assertNull(com.past9.phoneaos.triggers.Routines.parseClock("7:5"))
        assertNull(com.past9.phoneaos.triggers.Routines.parseClock("seven"))
        assertEquals(7 to 0, com.past9.phoneaos.triggers.Routines.parseClock("07:00"))
        assertEquals(23 to 59, com.past9.phoneaos.triggers.Routines.parseClock("23:59"))
        // A one-off date that is not a date at all is refused too.
        assertNull(com.past9.phoneaos.triggers.Routines.parseAt("tomorrow at 9"))
        assertNotNull(com.past9.phoneaos.triggers.Routines.parseAt("2026-10-06T07:30"))
    }

    /** What the editor writes back is what the runner reads: the stored shape never drifts. */
    @Test
    fun routineRoundTripKeepsSpec() {
        val (h, m) = com.past9.phoneaos.triggers.Routines.parseClock("07:05")!!
        assertEquals("07:05", com.past9.phoneaos.triggers.Routines.clockSpec(h, m))
        val at = com.past9.phoneaos.triggers.Routines.parseAt("2026-10-06T07:30")!!
        assertEquals("2026-10-06T07:30", com.past9.phoneaos.triggers.Routines.atSpec(at))
        // A weekly spec still reads back as the same days and time.
        val weekly = com.past9.phoneaos.triggers.Routines.parseWeekly("SUN 18:00")
        assertNotNull(weekly)
        assertEquals(18 to 0, weekly!!.second to weekly.third)
    }
}
