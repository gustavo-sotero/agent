package com.past9.phoneaos

import android.app.NotificationManager
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.triggers.ReminderDnd
import com.past9.phoneaos.triggers.ReminderEscalation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ReminderDndTest {
    private val gentle = ReminderEscalation.rule(ReminderEscalation.GENTLE)
    private val normal = ReminderEscalation.rule(ReminderEscalation.NORMAL)
    private val insistent = ReminderEscalation.rule(ReminderEscalation.INSISTENT)
    private val urgent = ReminderEscalation.rule(ReminderEscalation.INSISTENT, urgent = true)

    @Test fun onlyInsistentRings() {
        assertFalse(ReminderDnd.shouldRing(gentle))
        assertFalse(ReminderDnd.shouldRing(normal))
        assertTrue(ReminderDnd.shouldRing(insistent))
        assertEquals(0L, ReminderDnd.ringMs(normal))
    }

    @Test fun ringIsShortEnoughToStopByItself() {
        assertEquals(3_500L, ReminderDnd.ringMs(insistent))
    }

    @Test fun liftOnlyForUrgentInsistentWithAccess() {
        assertTrue(ReminderDnd.shouldLift(urgent, access = true, filter = NotificationManager.INTERRUPTION_FILTER_NONE, liftEnabled = true))
        assertFalse(ReminderDnd.shouldLift(insistent, access = true, filter = NotificationManager.INTERRUPTION_FILTER_NONE, liftEnabled = true))
        assertFalse(ReminderDnd.shouldLift(urgent, access = false, filter = NotificationManager.INTERRUPTION_FILTER_NONE, liftEnabled = true))
        assertFalse(ReminderDnd.shouldLift(urgent, access = true, filter = NotificationManager.INTERRUPTION_FILTER_NONE, liftEnabled = false))
    }

    @Test fun liftNeverWhenFilterIsAlreadyAudible() {
        assertFalse(ReminderDnd.shouldLift(urgent, access = true, filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY, liftEnabled = true))
        assertFalse(ReminderDnd.shouldLift(urgent, access = true, filter = NotificationManager.INTERRUPTION_FILTER_ALARMS, liftEnabled = true))
        assertTrue(ReminderDnd.audible(NotificationManager.INTERRUPTION_FILTER_ALARMS))
    }

    @Test fun liftRejectedWithoutPolicyAccess() {
        assertFalse(ReminderDnd.shouldLift(urgent, access = false, filter = NotificationManager.INTERRUPTION_FILTER_NONE, liftEnabled = true))
    }

    @Test fun unknownFilterIsTreatedAsAudible() {
        assertTrue(ReminderDnd.audible(99))
        assertFalse(ReminderDnd.needsLift(99))
    }

    @Test fun ringNeverExceedsTheCap() {
        assertTrue(ReminderDnd.ringMs(insistent) <= ReminderDnd.RING_CAP_MS)
        assertTrue(ReminderDnd.RING_MS <= ReminderDnd.RING_CAP_MS)
    }

    @Test fun silenceEverythingDefersUrgentButLeavesTheDndPredicateUnchanged() {
        val all = QuietState(QuietHours(), QuietMode.ALL)
        val zone = ZoneId.of("UTC")
        val due = Instant.parse("2020-09-14T05:30:00Z").toEpochMilli()
        assertEquals(
            "the app window defers the urgent reminder in ALL mode",
            Instant.parse("2020-09-14T07:00:00Z").toEpochMilli(),
            ReminderEscalation.firstAt(urgent, due, all, zone),
        )
        assertTrue(
            "the DND layer still looks only at the rule, access, lift preference and filter",
            ReminderDnd.shouldLift(urgent, access = true, filter = NotificationManager.INTERRUPTION_FILTER_NONE, liftEnabled = true),
        )
        assertFalse(ReminderDnd.shouldLift(insistent, access = true, filter = NotificationManager.INTERRUPTION_FILTER_NONE, liftEnabled = true))
    }
}
