package com.past9.phoneaos

import com.past9.phoneaos.triggers.CommitmentMarks
import com.past9.phoneaos.triggers.EventInfo
import com.past9.phoneaos.triggers.WakePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Three marks per commitment (get ready, leave, start): times, keys, urgency and the old prep wake's retirement. */
class CommitmentMarksTest {
    private fun ms(s: String) = Instant.parse(s).toEpochMilli()

    @Test fun marksForFifteenHundred() {
        val begin = Instant.parse("2026-11-24T15:00:00Z").toEpochMilli()   // Europe/Lisbon is UTC+0 that day (WET)
        val m = CommitmentMarks.marks(begin, prepMin = 20, travelMin = 25)
        assertEquals(begin - 45 * 60_000, m.getReady)   // 14:15
        assertEquals(begin - 25 * 60_000, m.leave)      // 14:35
        assertEquals(begin, m.start)                    // 15:00
    }

    @Test fun negativeMinutesClampToZero() {
        val begin = ms("2026-11-24T15:00:00Z")
        assertEquals(CommitmentMarks.marks(begin, 0, 0), CommitmentMarks.marks(begin, -20, -25))
    }

    @Test fun alreadyPastMarkIsDropped() {
        val begin = ms("2026-11-24T15:00:00Z")
        val now = begin - 10 * 60_000
        val event = EventInfo(id = 7, title = "Design review", begin = begin, end = begin + 3_600_000, attendees = 3)
        val (want, stale) = WakePlan.commitmentWakes(listOf(event), emptyList(), prepMin = 20, travelMin = 25, now = now)
        assertEquals(listOf("start:7:$begin"), want.map { it.key })
        assertTrue(stale.isEmpty())
        assertFalse(want.single().urgent)
    }

    @Test fun leaveIsTheOnlyUrgentMark() {
        val begin = ms("2026-11-24T15:00:00Z")
        val event = EventInfo(id = 7, title = "Design review", begin = begin, end = begin + 3_600_000, attendees = 3)
        val (want, _) = WakePlan.commitmentWakes(listOf(event), emptyList(), 20, 25, now = begin - 2 * 3_600_000)
        assertEquals(listOf("getready:7:$begin", "leave:7:$begin", "start:7:$begin"), want.map { it.key })
        assertEquals(listOf(false, true, false), want.map { it.urgent })
        assertEquals(listOf(begin - 45 * 60_000, begin - 25 * 60_000, begin), want.map { it.at })
    }

    @Test fun theOldPrepWakeForACoveredEventIsStale() {
        val begin = ms("2026-11-24T15:00:00Z")
        val event = EventInfo(id = 7, title = "Design review", begin = begin, end = begin + 3_600_000, attendees = 3)
        val old = com.past9.phoneaos.triggers.Wake(reason = "Design review starts soon", job = "", at = begin - 30 * 60_000,
            source = "calendar", key = "prep:7:$begin")
        val (want, stale) = WakePlan.commitmentWakes(listOf(event), listOf(old), 20, 25, now = begin - 2 * 3_600_000)
        assertEquals(listOf("getready:7:$begin", "leave:7:$begin", "start:7:$begin"), want.map { it.key })
        assertEquals(listOf("prep:7:$begin"), stale.map { it.key })
    }

    @Test fun noMarksConfiguredLeavesCalendarWakesAlone() {
        val begin = ms("2026-11-24T15:00:00Z")
        val now = begin - 2 * 3_600_000
        val event = EventInfo(id = 7, title = "Design review", begin = begin, end = begin + 3_600_000, attendees = 3)
        val (want, stale) = WakePlan.commitmentWakes(listOf(event), emptyList(), 0, 0, now)
        assertTrue(want.isEmpty()); assertTrue(stale.isEmpty())
        val (calendar, _) = WakePlan.calendarWakes(listOf(event), emptyList(), now)
        assertTrue(calendar.any { it.key == "prep:7:$begin" })
    }
}
