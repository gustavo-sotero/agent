package com.past9.phoneaos

import com.past9.phoneaos.triggers.Check
import com.past9.phoneaos.triggers.LocalWakes
import com.past9.phoneaos.triggers.Wake
import com.past9.phoneaos.wakeup.WakeSnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The local wake-up contract (W3): a single look, non-urgent, quiet hours respected, at most 24 open, and the same
 * registry the agent's follow-ups use. The computer-driven wake model is untouched.
 */
class WakeModelTest {
    private val now = ZonedDateTime.of(2026, 11, 26, 12, 0, 0, 0, ZoneId.of("Africa/Johannesburg")).toInstant().toEpochMilli()
    private fun draft(reason: String = "Call the dentist", at: Long = now + 3_600_000) = LocalWakes.Draft(reason, at)

    @Test fun aLocalWakeIsOneOffAndNonUrgent() {
        val w = LocalWakes.wake(draft(), now)
        assertEquals("Call the dentist", w.reason)
        assertEquals(LocalWakes.SOURCE, w.source)
        assertEquals(1, w.maxTries)
        assertEquals("non-urgent, so the person's quiet hours apply", false, w.urgent)
        assertEquals(15, w.retryMinutes)
        assertEquals(Check.NONE, w.check.type)
        assertTrue("a wake with no job still tells the person why", w.job.contains("Call the dentist"))
        assertNull(LocalWakes.problem(draft(), now, active = 0, exactAlarms = true))
    }

    @Test fun localWakeRequiresExactAlarm() {
        assertEquals(LocalWakes.Why.NO_EXACT_ALARM, LocalWakes.problem(draft(), now, active = 0, exactAlarms = false))
        assertNull("with the alarm there, the same draft is fine", LocalWakes.problem(draft(), now, active = 0, exactAlarms = true))
    }

    @Test fun wakeListCapsAt24() {
        assertEquals(24, LocalWakes.MAX_ACTIVE)
        assertNull(LocalWakes.problem(draft(), now, active = 23, exactAlarms = true))
        assertEquals(LocalWakes.Why.FULL, LocalWakes.problem(draft(), now, active = 24, exactAlarms = true))
        assertEquals("24 of 24 wake-ups set", LocalWakes.capacity(24))
    }

    @Test fun aTimeInThePastOrNoReasonIsRefused() {
        assertEquals(LocalWakes.Why.REASON, LocalWakes.problem(draft(reason = ""), now, 0, exactAlarms = true))
        assertEquals(LocalWakes.Why.PAST_TIME, LocalWakes.problem(draft(at = now - 5_000), now, 0, exactAlarms = true))
        assertEquals(LocalWakes.Why.RETRY, LocalWakes.problem(draft().copy(retryMinutes = 5), now, 0, exactAlarms = true))
    }

    @Test fun quietHoursMoveANonUrgentWakeToTheirEnd() {
        // 02:00 local is inside 23:00-07:00: the same registry rule the agent's wakes use moves it to 07:00.
        val two = ZonedDateTime.of(2026, 11, 27, 2, 0, 0, 0, ZoneId.of("Africa/Johannesburg"))
        val w = LocalWakes.wake(draft(at = two.toInstant().toEpochMilli()), now)
        val rings = LocalWakes.ringsAt(w, LocalWakes.QUIET, two.zone)
        val at = java.time.Instant.ofEpochMilli(rings).atZone(two.zone)
        assertEquals(7, at.hour)
        assertEquals(0, at.minute)
        // An urgent one is never moved.
        assertEquals(two.toInstant().toEpochMilli(), LocalWakes.ringsAt(w.copy(urgent = true), LocalWakes.QUIET, two.zone))
    }

    @Test fun onlyThePersonsOwnWakesAreListedAsTheirs() {
        val mine = LocalWakes.wake(draft(), now)
        val all = listOf(mine, Wake(reason = "Brightwater reply", job = "read", at = now + 1, source = "agent"),
            Wake(reason = "Standup ended", job = "", at = now + 2, source = "calendar"))
        assertEquals(listOf(mine), LocalWakes.mine(all))
    }

    @Test fun theComputerDrivenWakeModelIsUnchanged() {
        val snap = WakeSnapshot.fromWire(JSONObject().put("now", 1_000L).put("wakes", org.json.JSONArray().put(
            JSONObject().put("id", "w1").put("ringAt", 5_000L).put("severity", "urgent"))), phoneNow = 1_000L)!!
        assertEquals(5_000L, snap.wakes.single().ringAt)
    }
}
