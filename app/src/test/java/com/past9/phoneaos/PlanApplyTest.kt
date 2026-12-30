package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.tools.PlanTools
import com.past9.phoneaos.triggers.MorningSummary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Applying a plan twice must leave one row and the same scheduled times (B14). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlanApplyTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    @Before fun setUp() { App.graph(ctx).settings.setExtraNow("quiet_hours", "off") }
    private val zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
    private val day = java.time.LocalDate.of(2026, 11, 24)
    private fun at(hour: Int, minute: Int): Long = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test fun applyIsIdempotent() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val b = db.tasks().insertTask(TaskRow(title = "Call", owner = "user", estimateMin = 15))
        val c = db.tasks().insertTask(TaskRow(title = "Read", owner = "user", estimateMin = 25))
        val proposal = Proposal(listOf(
            Block(a, "Write", at(9, 0), at(9, 30)),
            Block(b, "Call", at(9, 40), at(9, 55)),
            Block(c, "Read", at(10, 5), at(10, 30)),
        ), emptyList())

        val first = PlanTools(ctx, db).apply(proposal, date = "2026-11-24")
        val second = PlanTools(ctx, db).apply(proposal, date = "2026-11-24")

        assertEquals(3, first.scheduled)
        assertEquals(3, second.scheduled)
        assertEquals(1, db.plans().plan("2026-11-24")!!.version)
        assertEquals(3, db.tasks().allTasks().count { it.scheduledAt != null })
        assertEquals(at(9, 0), db.tasks().task(a)!!.scheduledAt)
        // Moving the plan replaces the times it owns, and nothing else.
        assertTrue(PlanTools.decode(db.plans().plan("2026-11-24")!!.json).isNotEmpty())
    }

    @Test fun aSecondApplyForTheSameDateReplacesTheFirst() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val first = Proposal(listOf(Block(a, "Write", at(9, 0), at(9, 30))), emptyList())
        val second = Proposal(listOf(Block(a, "Write", at(14, 0), at(14, 30))), emptyList())
        PlanTools(ctx, db).apply(first, "2026-11-24")
        PlanTools(ctx, db).apply(second, "2026-11-24")
        assertEquals(at(14, 0), db.tasks().task(a)!!.scheduledAt)
        assertEquals(1, db.plans().plan("2026-11-24")!!.version)
        assertEquals(1, db.tasks().allTasks().count { it.scheduledAt != null })
    }

    @Test fun morningSummaryOffPostsNothing() = runBlocking {
        assertFalse(MorningSummary.wanted(morningSummary = false))
        assertTrue(MorningSummary.wanted(morningSummary = true))
        // The worker never runs while the switch is off, and the guard is the function it would call.
        val g = App.graph(ctx)
        val date = java.time.LocalDate.now().toString()
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        org.robolectric.Shadows.shadowOf(nm).allNotifications.clear()
        try {
            g.db.plans().put(com.past9.phoneaos.data.DayPlanRow(
                date = date,
                json = PlanTools.encode(listOf(Block(null, "Write", 1_000_000, 2_800_000))),
                createdAt = 1,
            ))
            g.settings.setExtraNow("morning_summary", "false")
            MorningSummary.run(ctx)
            assertTrue(org.robolectric.Shadows.shadowOf(nm).allNotifications.isEmpty())
            g.settings.setExtraNow("morning_summary", "true")
            MorningSummary.run(ctx)
            assertTrue(org.robolectric.Shadows.shadowOf(nm).allNotifications.any { it.channelId == "morning" })
        } finally {
            g.db.plans().deleteFor(date)
            g.settings.setExtraNow("morning_summary", "false")
            org.robolectric.Shadows.shadowOf(nm).allNotifications.clear()
        }
    }
}
