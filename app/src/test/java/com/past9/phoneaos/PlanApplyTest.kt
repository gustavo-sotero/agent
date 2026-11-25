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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Applying a plan twice must leave one row and the same scheduled times (B14). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlanApplyTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun applyIsIdempotent() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val b = db.tasks().insertTask(TaskRow(title = "Call", owner = "user", estimateMin = 15))
        val c = db.tasks().insertTask(TaskRow(title = "Read", owner = "user", estimateMin = 25))
        val proposal = Proposal(listOf(
            Block(a, "Write", 1_000_000, 2_800_000),
            Block(b, "Call", 2_800_000 + 600_000, 3_700_000),
            Block(c, "Read", 3_700_000 + 600_000, 5_200_000),
        ), emptyList())

        PlanTools(ctx, db).apply(proposal, date = "2026-11-24")
        PlanTools(ctx, db).apply(proposal, date = "2026-11-24")

        assertEquals(1, db.plans().plan("2026-11-24")!!.version)
        assertEquals(3, db.tasks().allTasks().count { it.scheduledAt != null })
        assertEquals(1_000_000L, db.tasks().task(a)!!.scheduledAt)
        // Moving the plan replaces the times it owns, and nothing else.
        assertTrue(PlanTools.decode(db.plans().plan("2026-11-24")!!.json).isNotEmpty())
    }

    @Test fun aSecondApplyForTheSameDateReplacesTheFirst() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val first = Proposal(listOf(Block(a, "Write", 1_000_000, 2_800_000)), emptyList())
        val second = Proposal(listOf(Block(a, "Write", 9_000_000, 10_800_000)), emptyList())
        PlanTools(ctx, db).apply(first, "2026-11-24")
        PlanTools(ctx, db).apply(second, "2026-11-24")
        assertEquals(9_000_000L, db.tasks().task(a)!!.scheduledAt)
        assertEquals(1, db.plans().plan("2026-11-24")!!.version)
        assertEquals(1, db.tasks().allTasks().count { it.scheduledAt != null })
    }

    @Test fun morningSummaryOffPostsNothing() {
        assertFalse(MorningSummary.wanted(morningSummary = false))
        assertTrue(MorningSummary.wanted(morningSummary = true))
    }
}
