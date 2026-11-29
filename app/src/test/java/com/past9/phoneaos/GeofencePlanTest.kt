package com.past9.phoneaos

import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.places.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeofencePlanTest {
    private fun trigger(
        cooldownMin: Int = 30,
        lastFiredAt: Long = 0,
        enabled: Boolean = true,
        event: String = "enter",
    ) = GeofenceTriggerRow(
        placeId = 1,
        event = event,
        action = "remind",
        text = "Take the umbrella",
        enabled = enabled,
        lastFiredAt = lastFiredAt,
        cooldownMin = cooldownMin,
    )

    @Test fun cooldownBlocksTheSecondArrival() {
        val t = trigger(cooldownMin = 30, lastFiredAt = 1_000_000)
        assertEquals(Verdict.Skip, GeofencePlan.verdict(t, now = 1_000_000 + 29 * 60_000, transition = "enter"))
        assertEquals(Verdict.Fire, GeofencePlan.verdict(t, now = 1_000_000 + 30 * 60_000, transition = "enter"))
    }

    @Test fun disabledTriggerNeverFires() {
        assertEquals(Verdict.Skip, GeofencePlan.verdict(trigger(enabled = false), now = 2_000_000, transition = "enter"))
    }

    @Test fun theOtherEventIsSkipped() {
        assertEquals(Verdict.Skip, GeofencePlan.verdict(trigger(event = "exit"), now = 2_000_000, transition = "enter"))
    }

    @Test fun radiusClamps() {
        assertEquals(100, GeofencePlan.clampRadius(10))
        assertEquals(500, GeofencePlan.clampRadius(9999))
        assertEquals(150, GeofencePlan.clampRadius(150))
    }

    @Test fun fenceIdRoundTrips() {
        assertEquals(7L to "exit", GeofencePlan.parseFenceId(GeofencePlan.fenceId(7, "exit")))
        assertNull(GeofencePlan.parseFenceId("something_else"))
    }

    @Test fun dayKeyIsPerTrigger() {
        assertEquals("12:2026-11-24", GeofencePlan.dayKey(12, "2026-11-24"))
    }

    @Test fun validationRejectsWhatTheToolMustRefuse() {
        assertEquals("name is required", GeofencePlan.validationError("", 0.0, 0.0, 150, 0, 0))
        assertEquals("location is invalid", GeofencePlan.validationError("Home", 91.0, 0.0, 150, 0, 0))
        assertEquals("radius is 100 to 500 m", GeofencePlan.validationError("Home", 0.0, 0.0, 50, 0, 0))
        assertEquals("50 places at most", GeofencePlan.validationError("Home", 0.0, 0.0, 150, 50, 0))
        assertEquals("100 triggers at most", GeofencePlan.validationError("Home", 0.0, 0.0, 150, 0, 100))
        assertNull(GeofencePlan.validationError("Home", 38.7, -9.1, 150, 3, 5))
    }
}
