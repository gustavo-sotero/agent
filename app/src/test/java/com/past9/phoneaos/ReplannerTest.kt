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
        val id = db.tasks().insertTask(TaskRow(title = "Move the boxes", owner = "user", estimateMin = 30))
        val stored = Proposal(listOf(Block(id, "Move the boxes", 1_000L, 1_800_000L)), emptyList())
        PlanTools(ctx, db).apply(stored, today)
        val scheduled = db.tasks().task(id)!!.scheduledAt
        assertNotNull(scheduled)

        val fresh = Replanner.check(ctx)

        assertNotNull(fresh)
        assertNotNull(AppNotice.current.value)
        assertEquals(scheduled, db.tasks().task(id)!!.scheduledAt)
    }

    @Test fun noPlanMeansNoNotice() = runBlocking {
        assertNull(Replanner.check(ctx))
        assertNull(AppNotice.current.value)
    }
}
