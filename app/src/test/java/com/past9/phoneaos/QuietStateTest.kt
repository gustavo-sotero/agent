package com.past9.phoneaos

import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.triggers.QuietState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The pure quiet model: one parser, one predicate, and no Android in the arithmetic. */
class QuietStateTest {
    private val zone = ZoneId.of("Africa/Johannesburg")
    private val night = ZonedDateTime.of(2026, 12, 15, 2, 0, 0, 0, zone)
    private val day = ZonedDateTime.of(2026, 12, 15, 12, 0, 0, 0, zone)
    private val hours = QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0))

    @Test fun absentBlankAndUnknownModeMeanUrgent() {
        assertEquals(QuietMode.URGENT, QuietMode.parse(null))
        assertEquals(QuietMode.URGENT, QuietMode.parse(""))
        assertEquals(QuietMode.URGENT, QuietMode.parse("  "))
        assertEquals(QuietMode.URGENT, QuietMode.parse("everything"))
        assertEquals(QuietMode.ALL, QuietMode.parse(" ALL "))
        assertEquals(QuietMode.ALL, QuietMode.parse("all"))
        assertEquals(QuietMode.URGENT, QuietMode.parse("Urgent"))
        assertEquals("all", QuietMode.ALL.wire)
        assertEquals("urgent", QuietMode.URGENT.wire)
    }

    @Test fun defaultStateIsUrgentWithTheDefaultWindow() {
        val state = QuietState()
        assertEquals(QuietHours(), state.hours)
        assertEquals(QuietMode.URGENT, state.mode)
    }

    @Test fun allowsMatrixInsideTheWindow() {
        val urgent = QuietState(hours, QuietMode.URGENT)
        val all = QuietState(hours, QuietMode.ALL)
        assertFalse("non-urgent waits", urgent.allows(false, night))
        assertTrue("urgent passes in Let urgent through", urgent.allows(true, night))
        assertFalse("non-urgent still waits in ALL", all.allows(false, night))
        assertFalse("urgent waits too in ALL", all.allows(true, night))
    }

    @Test fun everythingIsAllowedOutsideTheWindow() {
        for (mode in QuietMode.entries) {
            val state = QuietState(hours, mode)
            assertTrue(state.allows(false, day))
            assertTrue(state.allows(true, day))
        }
    }

    @Test fun offWindowAllowsEverything() {
        val off = QuietState(QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT), QuietMode.ALL)
        assertTrue(off.allows(false, night))
        assertTrue(off.allows(true, night))
        assertEquals(night, off.deferredAt(true, night))
    }

    @Test fun promptLineAndLabelsNameStateAndWindow() {
        val urgent = QuietState(hours, QuietMode.URGENT)
        val all = QuietState(hours, QuietMode.ALL)
        assertEquals("Let urgent through", QuietMode.URGENT.label)
        assertEquals("Silence everything, including urgent", QuietMode.ALL.label)
        assertEquals("Quiet hours: off (no quiet window).", QuietState.OFF.promptLine(night))
        assertEquals("Quiet hours: 23:00-07:00 (Let urgent through). Now is outside quiet hours; the quiet window is 23:00-07:00.", urgent.promptLine(day))
        assertEquals("Quiet hours: 23:00-07:00 (Silence everything, including urgent). Now is outside quiet hours; the quiet window is 23:00-07:00.", all.promptLine(day))
        assertEquals("Quiet hours: 23:00-07:00 (Let urgent through). Now is inside quiet hours: urgent items go out; non-urgent reminders, wakes and habits wait until 07:00.", urgent.promptLine(night))
        assertEquals("Quiet hours: 23:00-07:00 (Silence everything, including urgent). Now is inside quiet hours: all reminders, wakes and habits, including urgent ones, wait until 07:00.", all.promptLine(night))
    }

    @Test fun promptLineMarksANextDayEndAsTomorrow() {
        val late = ZonedDateTime.of(2026, 12, 15, 23, 30, 0, 0, zone)
        assertEquals(
            "Quiet hours: 23:00-07:00 (Let urgent through). Now is inside quiet hours: urgent items go out; non-urgent reminders, wakes and habits wait until 07:00 tomorrow.",
            QuietState(hours, QuietMode.URGENT).promptLine(late),
        )
    }

    @Test fun deferralNoticeIsOnlyForDeferredItems() {
        val urgent = QuietState(hours, QuietMode.URGENT)
        val all = QuietState(hours, QuietMode.ALL)
        assertEquals(null, urgent.deferralNotice(false, day, "This reminder"))
        assertEquals(null, urgent.deferralNotice(true, night, "This reminder"))
        assertEquals(
            "This reminder will wait until 2026-12-15 07:00: quiet hours 23:00-07:00 are active and the mode is Let urgent through.",
            urgent.deferralNotice(false, night, "This reminder"),
        )
        assertEquals(
            "This wake-up will wait until 2026-12-15 07:00: quiet hours 23:00-07:00 are active and the mode is Silence everything, including urgent.",
            all.deferralNotice(true, night, "This wake-up"),
        )
    }

    @Test fun deferredAtMovesOnlyWhatTheStateDoesNotAllow() {
        val urgent = QuietState(hours, QuietMode.URGENT)
        val all = QuietState(hours, QuietMode.ALL)
        assertEquals(night, urgent.deferredAt(true, night))
        assertEquals(ZonedDateTime.of(2026, 12, 15, 7, 0, 0, 0, zone), urgent.deferredAt(false, night))
        assertEquals(ZonedDateTime.of(2026, 12, 15, 7, 0, 0, 0, zone), all.deferredAt(true, night))
        assertEquals(day, all.deferredAt(true, day))
    }
}
