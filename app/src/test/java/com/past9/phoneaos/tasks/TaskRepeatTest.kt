package com.past9.phoneaos.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class TaskRepeatTest {
    private val zone: ZoneId = ZoneId.of("Europe/Lisbon")

    private fun at(year: Int, month: Int, day: Int, hour: Int = 9): Long =
        ZonedDateTime.of(year, month, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun local(ms: Long): ZonedDateTime = Instant.ofEpochMilli(ms).atZone(zone)

    private fun next(rule: String, due: Long, now: Long): Long? =
        TaskRepeat.nextDue(RepeatRule.parse(rule), due, now, zone)

    @Test
    fun everyFormRoundTrips() {
        listOf("none", "daily", "every:3", "monthly:31", "weekdays").forEach {
            assertEquals(it, RepeatRule.parse(it).encode())
        }
        assertEquals(RepeatRule.Every(2), RepeatRule.parse("every:2"))
        assertEquals(RepeatRule.Monthly(15), RepeatRule.parse("monthly:15"))
    }

    @Test
    fun unknownTextParsesAsNone() {
        listOf(null, "", "weekly", "every:0", "every:366", "monthly:0", "monthly:32", "daily:2").forEach {
            assertEquals("raw=$it", RepeatRule.None, RepeatRule.parse(it))
        }
    }

    @Test
    fun nonRepeatingTaskHasNoNextDue() {
        assertNull(next("none", at(2026, 1, 10), at(2026, 1, 10)))
    }

    @Test
    fun dailyKeepsTheLocalTimeAcrossSpringForward() {
        // Lisbon moves to summer time at 01:00 on 2026-03-29: 23 elapsed hours, still 09:00 on the wall clock.
        val due = at(2026, 3, 28)
        val nextMs = next("daily", due, now = due - 60_000)!!
        val next = local(nextMs)
        assertEquals(2026, next.year)
        assertEquals(3, next.monthValue)
        assertEquals(29, next.dayOfMonth)
        assertEquals(9, next.hour)
        assertEquals(23 * 60 * 60 * 1000L, nextMs - due)
    }

    @Test
    fun dailyOverdueLandsTomorrow() {
        assertEquals(at(2026, 1, 2), next("daily", at(2020, 1, 1), now = at(2026, 1, 1, hour = 12)))
    }

    @Test
    fun monthly31ClampsAndRecovers() {
        val february = next("monthly:31", at(2026, 1, 31), now = at(2026, 1, 31, hour = 12))!!
        assertEquals(2, local(february).monthValue)
        assertEquals(28, local(february).dayOfMonth)

        val march = next("monthly:31", february, now = february - 60_000)!!
        assertEquals(3, local(march).monthValue)
        assertEquals(31, local(march).dayOfMonth)
    }

    @Test
    fun monthly31FiresOnA29February() {
        val february = next("monthly:31", at(2028, 1, 31), now = at(2028, 1, 31, hour = 12))!!
        assertEquals(2, local(february).monthValue)
        assertEquals(29, local(february).dayOfMonth)
    }

    @Test
    fun monthlyDayLaterInTheSameMonthIsTheNextOccurrence() {
        assertEquals(at(2026, 1, 25), next("monthly:25", at(2026, 1, 10), now = at(2026, 1, 10, hour = 12)))
    }

    @Test
    fun monthlyOverdueMovesToTheNextMonth() {
        assertEquals(at(2026, 4, 10), next("monthly:10", at(2026, 1, 10), now = at(2026, 3, 20)))
    }

    @Test
    fun weekdaysSkipTheWeekend() {
        assertEquals(at(2026, 3, 9), next("weekdays", at(2026, 3, 6), now = at(2026, 3, 6, hour = 12)))
        assertEquals(at(2026, 3, 10), next("weekdays", at(2026, 3, 9), now = at(2026, 3, 9, hour = 12)))
    }

    @Test
    fun everyNDaysStepsByItsOwnCadence() {
        assertEquals(at(2026, 1, 12), next("every:2", at(2026, 1, 10), now = at(2026, 1, 10, hour = 12)))
    }

    @Test
    fun earlyCompletionKeepsTheSchedule() {
        assertEquals(at(2026, 1, 11), next("daily", at(2026, 1, 10), now = at(2026, 1, 8)))
    }

    @Test
    fun lateCompletionSkipsTheMissedOccurrences() {
        assertEquals(at(2026, 1, 6), next("daily", at(2026, 1, 1), now = at(2026, 1, 5, hour = 15)))
    }

    @Test
    fun aRuleThatCannotAdvanceGivesUp() {
        assertNull(TaskRepeat.nextDue(RepeatRule.Every(0), at(2026, 1, 10), now = at(2026, 1, 11), zone = zone))
    }
}
