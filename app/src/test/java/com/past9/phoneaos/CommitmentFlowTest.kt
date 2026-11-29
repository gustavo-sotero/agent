package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.triggers.EventInfo
import com.past9.phoneaos.triggers.Wakes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The commitment marks go through the one calendar sync: three wakes, a moved event, a cancelled one and the late notice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommitmentFlowTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val g get() = App.graph(ctx)
    private val store get() = Wakes.Store(ctx)
    private val engine get() = Wakes.engine(ctx)

    @Before fun setUp() = runBlocking {
        g.settings.setExtraNow("quiet_hours", "off")
        g.settings.setExtraNow("prep_minutes", "20")
        g.settings.setExtraNow("travel_minutes", "25")
        g.settings.setExtraNow("after_meeting", "off")
        ctx.getSharedPreferences("wakes", Context.MODE_PRIVATE).edit().clear().commit()
        store.all().forEach { store.delete(it.id) }
    }

    private fun event(id: Long = 901L, begin: Long) = EventInfo(id, "Dentist", begin, begin + 1_800_000L, attendees = 2)
    private fun calendarWakes() = runBlocking { store.all().filter { it.source == "calendar" } }
    private fun marks() = calendarWakes().filter { it.key.startsWith("getready:") || it.key.startsWith("leave:") || it.key.startsWith("start:") || it.key.startsWith("late:") }

    @Test fun meetingArmsThreeHeadsUpWakes() = runBlocking {
        val begin = System.currentTimeMillis() + 3 * 3_600_000L
        engine.syncCalendar(listOf(event(begin = begin)), System.currentTimeMillis())
        assertEquals(setOf("getready:901:$begin", "leave:901:$begin", "start:901:$begin"), marks().map { it.key }.toSet())
        assertTrue(calendarWakes().none { it.key.startsWith("prep:") })
    }

    @Test fun movedEventRemovesOldMarks() = runBlocking {
        val now = System.currentTimeMillis()
        val begin = now + 3 * 3_600_000L
        engine.syncCalendar(listOf(event(begin = begin)), now)
        val moved = begin + 3_600_000L
        engine.syncCalendar(listOf(event(begin = moved)), now + 1_000)
        assertEquals(setOf("getready:901:$moved", "leave:901:$moved", "start:901:$moved"), marks().map { it.key }.toSet())
    }

    @Test fun cancelledEventFiresNothing() = runBlocking {
        val now = System.currentTimeMillis()
        engine.syncCalendar(listOf(event(begin = now + 3 * 3_600_000L)), now)
        engine.syncCalendar(emptyList(), now + 1_000)
        assertTrue(calendarWakes().isEmpty())
    }

    @Test fun lateNoticeComesTenMinutesAfterTheLeaveMarkWasTold() = runBlocking {
        val now = System.currentTimeMillis()
        val begin = now + 3 * 3_600_000L
        engine.syncCalendar(listOf(event(begin = begin)), now)
        store.markDone("leave:901:$begin")
        engine.syncCalendar(listOf(event(begin = begin)), now + 1_000)
        val late = calendarWakes().firstOrNull { it.key == "late:901" }
        assertNotNull(late)
        // leave = begin - 25 min, late = leave + 10 min.
        assertEquals(begin - 15 * 60_000L, late!!.at)
        assertTrue(late.urgent)
    }

    @Test fun startMarkStillTellsInTheInstantAfterItsAlarm() = runBlocking {
        val begin = System.currentTimeMillis() + 3 * 3_600_000L
        val wake = com.past9.phoneaos.triggers.Wake(
            reason = "Dentist starts now", job = "", at = begin,
            check = com.past9.phoneaos.triggers.Check(com.past9.phoneaos.triggers.Check.HEADS_UP),
            source = "calendar", key = "start:901:$begin", since = begin,
        )
        val probe = Wakes.Probes(ctx).check(wake, begin + 1)
        assertTrue(probe is com.past9.phoneaos.triggers.Probe.Tell)
    }
}
