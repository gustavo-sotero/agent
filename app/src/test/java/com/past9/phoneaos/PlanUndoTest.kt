package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.PlanInvalid
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.tools.PlanTools
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * D1: a proposal is previewed before it writes, refused whole when it is empty or malformed, applied in
 * one transaction with a receipt, and undone only for the rows the apply itself wrote and that still
 * match it. A scheduled time the plan does not own is never cleared.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlanUndoTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val zone: ZoneId = ZoneId.systemDefault()
    private val day = LocalDate.of(2026, 11, 24)
    private val date = day.toString()
    private fun at(hour: Int, minute: Int): Long = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test fun emptyProposalCannotApply() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val tools = PlanTools(ctx, db)
        val error = runCatching { tools.apply(Proposal(emptyList(), emptyList()), date) }.exceptionOrNull()
        assertTrue("an empty proposal must be refused", error is PlanInvalid)
        assertNull(db.plans().plan(date))
    }

    @Test fun applyReturnsReceipt() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val b = db.tasks().insertTask(TaskRow(title = "Call", owner = "user", estimateMin = 15))
        val receipt = PlanTools(ctx, db).apply(
            Proposal(listOf(Block(a, "Write", at(9, 0), at(9, 30)), Block(b, "Call", at(9, 40), at(9, 55))), emptyList()),
            date,
        )
        assertEquals(date, receipt.date)
        assertEquals(2, receipt.scheduled)
        assertEquals(0, receipt.cleared)
        assertEquals(0, receipt.skipped)
        assertTrue(receipt.conflicts.isEmpty())
        assertEquals(1, receipt.version)
    }

    @Test fun aTaskThatMovedOnIsSkippedAndNamedInTheReceipt() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val done = db.tasks().insertTask(TaskRow(title = "Call", owner = "user", status = "done", estimateMin = 15))
        val receipt = PlanTools(ctx, db).apply(
            Proposal(listOf(Block(a, "Write", at(9, 0), at(9, 30)), Block(done, "Call", at(9, 40), at(9, 55))), emptyList()),
            date,
        )
        assertEquals(1, receipt.scheduled)
        assertEquals(1, receipt.skipped)
        assertEquals(listOf("Call"), receipt.conflicts)
        assertNull(db.tasks().task(done)!!.scheduledAt)
    }

    @Test fun undoRestoresOnlyUnchangedRows() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val b = db.tasks().insertTask(TaskRow(title = "Call", owner = "user", estimateMin = 15))
        db.tasks().updateTask(db.tasks().task(b)!!.copy(scheduledAt = at(16, 0)))
        val tools = PlanTools(ctx, db)
        tools.apply(
            Proposal(listOf(Block(a, "Write", at(9, 0), at(9, 30)), Block(b, "Call", at(9, 40), at(9, 55))), emptyList()),
            date,
        )
        // Somebody moved the second task after the apply: the undo must not overwrite that.
        db.tasks().updateTask(db.tasks().task(b)!!.copy(scheduledAt = at(17, 0), updatedAt = System.currentTimeMillis()))
        val undone = tools.undo()
        assertTrue(undone.found)
        assertEquals(1, undone.restored)
        assertEquals(1, undone.conflicts)
        assertNull(db.tasks().task(a)!!.scheduledAt)
        assertEquals(at(17, 0), db.tasks().task(b)!!.scheduledAt)
        // The plan record the apply replaced is gone with the rows it wrote.
        assertNull(db.plans().plan(date))
    }

    @Test fun undoPutsThePreviousPlanBack() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val tools = PlanTools(ctx, db)
        tools.apply(Proposal(listOf(Block(a, "Write", at(9, 0), at(9, 30))), emptyList()), date)
        val firstPlan = PlanTools.decode(db.plans().plan(date)!!.json)
        tools.apply(Proposal(listOf(Block(a, "Write", at(14, 0), at(14, 30))), emptyList()), date)
        val undone = tools.undo()
        assertEquals(1, undone.restored)
        assertEquals(at(9, 0), db.tasks().task(a)!!.scheduledAt)
        assertEquals(firstPlan, PlanTools.decode(db.plans().plan(date)!!.json))
    }

    /** H1: the broad pre-day sweep is gone; a future manual schedule is not planning's to clear. */
    @Test fun applyingTodayKeepsAFutureScheduledTask() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val today = LocalDate.now()
        val future = today.plusDays(3).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val manual = db.tasks().insertTask(TaskRow(title = "Dentist", owner = "user", scheduledAt = future))
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val blocks = listOf(Block(a, "Write", today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli(), today.atTime(9, 30).atZone(zone).toInstant().toEpochMilli()))
        PlanTools(ctx, db).apply(Proposal(blocks, emptyList()), today.toString())
        assertEquals("a manual future schedule survives a plan of today", future, db.tasks().task(manual)!!.scheduledAt)
    }

    @Test fun aBlockOutsideTheWorkWindowIsRefused() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val tools = PlanTools(ctx, db)
        val error = runCatching {
            tools.apply(Proposal(listOf(Block(a, "Write", at(21, 0), at(21, 30))), emptyList()), date)
        }.exceptionOrNull()
        assertTrue(error is PlanInvalid)
        assertNull(db.tasks().task(a)!!.scheduledAt)
    }

    @Test fun aDuplicatedTaskIsRefused() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val error = runCatching {
            PlanTools(ctx, db).apply(
                Proposal(listOf(Block(a, "Write", at(9, 0), at(9, 30)), Block(a, "Write", at(10, 0), at(10, 30))), emptyList()),
                date,
            )
        }.exceptionOrNull()
        assertTrue(error is PlanInvalid)
        assertNull(db.tasks().task(a)!!.scheduledAt)
    }

    @Test fun aBlockThatEndsBeforeItStartsIsRefused() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val error = runCatching {
            PlanTools(ctx, db).apply(Proposal(listOf(Block(a, "Write", at(10, 0), at(9, 0))), emptyList()), date)
        }.exceptionOrNull()
        assertTrue(error is PlanInvalid)
    }

    /** D5: a released row is named with the time its own plan gave it. */
    @Test fun previewNamesTheBoundsAndWhatItWouldClear() = runBlocking {
        val db = AppDb.inMemory(ctx)
        val a = db.tasks().insertTask(TaskRow(title = "Write", owner = "user", estimateMin = 30))
        val b = db.tasks().insertTask(TaskRow(title = "Call", owner = "user", estimateMin = 15))
        val tools = PlanTools(ctx, db)
        tools.apply(Proposal(listOf(Block(a, "Write", at(9, 0), at(9, 30)), Block(b, "Call", at(9, 40), at(9, 55))), emptyList()), date)
        // A preview of the same day still holds both: nothing to clear.
        val same = tools.preview(day, useCalendar = false)
        assertEquals(date, same.date)
        assertFalse(same.calendarRead)
        assertTrue(same.workStart.isBefore(same.workEnd))
        assertTrue(same.staleClears.isEmpty())
        // b is done now, so the next plan no longer lists it: the preview names the row it would release.
        db.tasks().updateTask(db.tasks().task(b)!!.copy(status = "done"))
        val preview = tools.preview(day, useCalendar = false)
        val cleared = preview.staleClears.firstOrNull { it.first == "Call" }
        assertTrue("b is reported as released", cleared?.second == at(9, 40))
    }
}
