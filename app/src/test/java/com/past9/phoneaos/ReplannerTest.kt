package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.tools.PlanTools
import com.past9.phoneaos.triggers.Replanner
import com.past9.phoneaos.ui.AppNotice
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The watcher names a stale plan and never touches a task before the user applies it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplannerTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val today = LocalDate.now().toString()

    @Before fun setUp() {
        AppNotice.current.value = null
        runBlocking { db.plans().deleteFor(today) }
    }

    @After fun tearDown() {
        AppNotice.current.value = null
        runBlocking { db.plans().deleteFor(today) }
    }

    @Test fun replannerNeverWritesWithoutApply() = runBlocking {
        val zone = java.time.ZoneId.systemDefault()
        val day = LocalDate.now()
        fun at(hour: Int, minute: Int): Long = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        val first = db.tasks().insertTask(TaskRow(title = "Move the boxes", owner = "user", estimateMin = 30))
        val second = db.tasks().insertTask(TaskRow(title = "Label the shelves", owner = "user", estimateMin = 30))
        // A gap the packer would not leave: anchored at its own first block, a fresh plan puts the second at 09:40.
        val stored = Proposal(listOf(
            Block(first, "Move the boxes", at(9, 0), at(9, 30)),
            Block(second, "Label the shelves", at(10, 0), at(10, 30)),
        ), emptyList())
        PlanTools(ctx, db).apply(stored, today)
        val scheduled = db.tasks().task(first)!!.scheduledAt
        assertNotNull(scheduled)

        val fresh = Replanner.check(ctx)

        assertNotNull(fresh)
        assertNotNull(AppNotice.current.value)
        assertEquals(scheduled, db.tasks().task(first)!!.scheduledAt)
        db.tasks().deleteTask(second)
    }

    @Test fun noPlanMeansNoNotice() = runBlocking {
        assertNull(Replanner.check(ctx))
        assertNull(AppNotice.current.value)
    }
}
