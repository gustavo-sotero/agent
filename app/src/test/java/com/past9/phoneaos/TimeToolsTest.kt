package com.past9.phoneaos

import com.past9.phoneaos.tools.TimeTools
import com.past9.phoneaos.triggers.EventInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The clock arithmetic the model leans on: reading a moment, counting down, and the three marks. */
class TimeToolsTest {
    private val zone = ZoneId.of("Africa/Johannesburg")
    private fun ms(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()

    @Test fun minutesNeverGoNegative() {
        assertEquals(0L, TimeTools.minutesUntil(1_000, 60_000))
        assertEquals(2L, TimeTools.minutesUntil(120_000, 0))
    }

    @Test fun readsAClockTimeTodayOrTomorrow() {
        val now = ms("2026-11-24T10:00")
        assertEquals(ms("2026-11-24T15:00"), TimeTools.parseMoment("15:00", now, zone))
        assertEquals(ms("2026-11-25T09:00"), TimeTools.parseMoment("09:00", now, zone))
        assertEquals(ms("2026-11-24T15:00"), TimeTools.parseMoment("2026-11-24 15:00", now, zone))
        assertEquals(ms("2026-11-24T15:00"), TimeTools.parseMoment("2026-11-24T15:00", now, zone))
        assertNull(TimeTools.parseMoment("tomorrow-ish", now, zone))
    }

    @Test fun threeMarksFromPrepAndTravel() {
        val begin = ms("2026-11-24T15:00")
        val plan = TimeTools.plan(listOf(EventInfo(7, "Dentist", begin, begin + 1_800_000L, attendees = 2)), null, 20, 25, ms("2026-11-24T09:00"))
        assertEquals(7L, plan!!.eventId)
        assertEquals(ms("2026-11-24T14:15"), plan.marks.getReady)
        assertEquals(ms("2026-11-24T14:35"), plan.marks.leave)
        assertEquals(begin, plan.marks.start)
    }

    @Test fun picksTheNextMeetingAndClampsNegativeMinutes() {
        val now = ms("2026-11-24T09:00")
        val first = EventInfo(1, "Standup", ms("2026-11-24T09:30"), ms("2026-11-24T09:45"), attendees = 3)
        val second = EventInfo(2, "Review", ms("2026-11-24T15:00"), ms("2026-11-24T16:00"), attendees = 2)
        val solo = EventInfo(3, "Focus", ms("2026-11-24T10:00"), ms("2026-11-24T11:00"))
        val plan = TimeTools.plan(listOf(first, second, solo), null, -10, -5, now)
        assertEquals(1L, plan!!.eventId)
        assertEquals(0, plan.prepMin)
        assertEquals(0, plan.travelMin)
        assertEquals(plan.begin, plan.marks.getReady)
    }
}
