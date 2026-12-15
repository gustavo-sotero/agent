package com.past9.phoneaos

import com.past9.phoneaos.data.ReminderStateRow
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.ReminderEscalation.MIN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

class ReminderEscalationTest {
    private val now = 1_600_000_000_000L
    private val zone = ZoneId.of("UTC")
    private val quiet = QuietState(QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0)))

    private fun state(tries: Int, lastFiredAt: Long, dueAt: Long = now) =
        ReminderStateRow(taskId = 1, dueAt = dueAt, tries = tries, lastFiredAt = lastFiredAt)

    @Test fun gentleNeverRepeats() {
        val r = ReminderEscalation.rule(ReminderEscalation.GENTLE, repeatMin = 5, maxTries = 5)
        assertFalse(r.repeats)
        assertEquals(0, r.repeatMin)
        assertEquals(1, r.maxTries)
        assertNull(ReminderEscalation.afterFire(r, state(tries = 1, lastFiredAt = now), now, quiet, zone))
    }

    @Test fun normalRepeatsFiveMinutesUpToThreeTries() {
        val r = ReminderEscalation.rule(ReminderEscalation.NORMAL)
        assertEquals(5, r.repeatMin)
        assertEquals(3, r.maxTries)
        assertEquals(now + 5 * MIN, ReminderEscalation.afterFire(r, state(tries = 1, lastFiredAt = now), now, quiet, zone))
        assertEquals(now + 5 * MIN, ReminderEscalation.afterFire(r, state(tries = 2, lastFiredAt = now), now, quiet, zone))
        assertNull(ReminderEscalation.afterFire(r, state(tries = 3, lastFiredAt = now), now, quiet, zone))
    }

    @Test fun insistentRepeatsTwoMinutesUpToFiveTries() {
        val r = ReminderEscalation.rule(ReminderEscalation.INSISTENT)
        assertEquals(2, r.repeatMin)
        assertEquals(5, r.maxTries)
        // Insistent means it rings, not that it borrows the phone's alarm tune.
        assertEquals(ReminderEscalation.SOUND_DEFAULT, r.sound)
        assertEquals(now + 2 * MIN, ReminderEscalation.afterFire(r, state(tries = 1, lastFiredAt = now), now, quiet, zone))
        assertNull(ReminderEscalation.afterFire(r, state(tries = 5, lastFiredAt = now), now, quiet, zone))
    }

    @Test fun insistentCanStillChooseTheAlarmTone() {
        assertEquals(ReminderEscalation.SOUND_ALARM, ReminderEscalation.rule(ReminderEscalation.INSISTENT, ReminderEscalation.SOUND_ALARM).sound)
    }

    @Test fun escalationStopsAtSixHourCap() {
        val r = ReminderEscalation.rule(ReminderEscalation.INSISTENT, repeatMin = 60, maxTries = 10)
        val last = now + 6 * 60 * MIN - 30 * MIN
        assertNull(ReminderEscalation.afterFire(r, state(tries = 1, lastFiredAt = last), now, quiet, zone))
        val atCap = ReminderEscalation.afterFire(
            r, state(tries = 1, lastFiredAt = now + 5 * 60 * MIN), now, quiet, zone,
        )
        assertEquals(now + 6 * 60 * MIN, atCap)
    }

    @Test fun evenACappedDeferralNeverRingsPastTheSixHourMark() {
        val r = ReminderEscalation.rule(ReminderEscalation.INSISTENT, repeatMin = 60, maxTries = 10)
        val due = Instant.parse("2020-09-13T23:30:00Z").toEpochMilli()
        // 00:30 is inside quiet hours, so the real ring would be 07:00 — past due + six hours.
        assertNull(ReminderEscalation.afterFire(r, state(tries = 1, lastFiredAt = due, dueAt = due), due, quiet, zone))
    }

    @Test fun quietHoursDeferWithoutSpendingATry() {
        // Due inside quiet hours, so the first ring is the moment quiet hours end; that deferral is still
        // inside the six-hour cap, and repeating five minutes later does not count as another try.
        val due = Instant.parse("2020-09-14T06:30:00Z").toEpochMilli()
        val r = ReminderEscalation.rule(ReminderEscalation.NORMAL)
        val first = ReminderEscalation.firstAt(r, due, quiet, zone)
        assertEquals(Instant.parse("2020-09-14T07:00:00Z").toEpochMilli(), first)
        val s = state(tries = 1, lastFiredAt = first, dueAt = due)
        val next = ReminderEscalation.afterFire(r, s, first, quiet, zone)
        assertEquals(Instant.parse("2020-09-14T07:05:00Z").toEpochMilli(), next)
        assertEquals(1, s.tries)
    }

    @Test fun urgentBypassesQuietHours() {
        val due = Instant.parse("2020-09-13T23:30:00Z").toEpochMilli()
        val r = ReminderEscalation.rule(ReminderEscalation.INSISTENT, urgent = true)
        assertEquals(due, ReminderEscalation.firstAt(r, due, quiet, zone))
    }

    @Test fun allModeDefersUrgentRemindersToo() {
        val due = Instant.parse("2020-09-14T05:30:00Z").toEpochMilli()
        val r = ReminderEscalation.rule(ReminderEscalation.INSISTENT, urgent = true)
        val all = QuietState(quiet.hours, com.past9.phoneaos.triggers.QuietMode.ALL)
        assertEquals(Instant.parse("2020-09-14T07:00:00Z").toEpochMilli(), ReminderEscalation.firstAt(r, due, all, zone))
        val s = state(tries = 1, lastFiredAt = Instant.parse("2020-09-14T07:00:00Z").toEpochMilli(), dueAt = due)
        assertEquals(
            Instant.parse("2020-09-14T07:02:00Z").toEpochMilli(),
            ReminderEscalation.afterFire(r, s, s.lastFiredAt, all, zone),
        )
    }

    @Test fun acknowledgeStopsAndKeepsTaskOpen() {
        val s = ReminderEscalation.acknowledge(state(tries = 2, lastFiredAt = now), now + 1)
        assertEquals(ReminderEscalation.ACK_ACKED, s.ack)
        assertNull(s.nextAt)
        assertFalse(ReminderEscalation.active(s))
    }

    @Test fun startMovesToCheckInWindow() {
        val s = ReminderEscalation.start(state(tries = 2, lastFiredAt = now), now)
        assertEquals(ReminderEscalation.PHASE_CHECKIN, s.phase)
        assertEquals(ReminderEscalation.ACK_STARTED, s.ack)
        assertEquals(1, s.tries)
        assertEquals(now + 25 * MIN, s.nextAt)
        assertTrue(ReminderEscalation.active(s))
    }

    @Test fun ruleClampsRepeatAndTries() {
        val high = ReminderEscalation.rule(ReminderEscalation.NORMAL, repeatMin = 999, maxTries = 0)
        assertEquals(60, high.repeatMin)
        assertEquals(1, high.maxTries)
        val low = ReminderEscalation.rule(ReminderEscalation.INSISTENT, repeatMin = 0, maxTries = 99)
        assertEquals(1, low.repeatMin)
        assertEquals(10, low.maxTries)
    }

    @Test fun unknownIntensityFallsBackToNormal() {
        val r = ReminderEscalation.rule("loud")
        assertEquals(ReminderEscalation.NORMAL, r.intensity)
        assertEquals(ReminderEscalation.SOUND_DEFAULT, r.sound)
        assertEquals(5, r.repeatMin)
        assertEquals(3, r.maxTries)
    }

    @Test fun channelIdIsStable() {
        assertEquals("reminders_normal_default", ReminderEscalation.channelId("normal", "default"))
        assertEquals("reminders_normal_soft", ReminderEscalation.channelId("normal", "soft"))
        assertEquals("reminders_insistent_alarm_r2", ReminderEscalation.channelId("insistent", "alarm"))
    }

    @Test fun dndChannelIdIsSuffixed() {
        assertEquals("reminders_insistent_alarm_r2_dnd", ReminderEscalation.channelId("insistent", "alarm", dnd = true))
        assertEquals("reminders_gentle_soft", ReminderEscalation.channelId("gentle", "soft", dnd = true))
    }
}
