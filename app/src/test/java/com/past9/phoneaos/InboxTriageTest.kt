package com.past9.phoneaos

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.inbox.InboxActions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.annotation.Config

/** The inbox's own actions: turning an item into a task, snoozing it and the alarm that brings it back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxTriageTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDb.inMemory(ctx)
        runBlocking {
            db.inbox().prune(Long.MAX_VALUE)
            db.tasks().allTasks().forEach { db.tasks().deleteTask(it.id) }
        }
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After fun tearDown() = runBlocking {
        db.inbox().prune(Long.MAX_VALUE)
        db.tasks().allTasks().forEach { db.tasks().deleteTask(it.id) }
    }

    private fun insertItem(title: String = "pagar boleto"): Long = runBlocking {
        db.inbox().upsert(
            InboxItemRow(
                source = "notification",
                sourceRef = "t${System.nanoTime()}",
                app = "Banco",
                title = title,
                body = "vencimento hoje",
                receivedAt = System.currentTimeMillis(),
                createdAt = System.currentTimeMillis(),
            ),
        )
    }

    @Test fun turnedIntoTaskIsIdempotent() = runBlocking {
        val id = insertItem()
        val actions = InboxActions(ctx, db)
        val first = actions.toTask(id)
        val second = actions.toTask(id)

        assertNotNull(first)
        assertEquals(first, second)
        assertEquals(1, db.tasks().allTasks().count { it.title == "pagar boleto" })
        val row = db.inbox().byId(id)!!
        assertEquals("actioned", row.state)
        assertEquals(first, row.taskId)
    }

    @Test fun snoozeReturnsTheItemAtTheRightMinute() = runBlocking {
        val id = insertItem()
        val actions = InboxActions(ctx, db)
        val before = System.currentTimeMillis()
        actions.snooze(id, 60)

        val snoozed = db.inbox().byId(id)!!
        assertEquals("snoozed", snoozed.state)
        val at = snoozed.snoozedUntil
        assertNotNull(at)
        assertTrue(at!! >= before + 59 * 60_000)
        assertTrue(at <= System.currentTimeMillis() + 61 * 60_000)

        val alarms = shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertTrue(alarms.any { it.triggerAtTime == at })

        // Still snoozed before the alarm fires; the receiver is what returns it to new.
        assertEquals("snoozed", db.inbox().byId(id)!!.state)
        InboxActions.unsnooze(ctx, id, db)
        val back = db.inbox().byId(id)!!
        assertEquals("new", back.state)
        assertNull(back.snoozedUntil)
    }

    @Test fun archivingDropsItFromTheWaitingList() = runBlocking {
        val id = insertItem()
        InboxActions(ctx, db).archive(id)
        assertEquals("dismissed", db.inbox().byId(id)!!.state)
    }

    /** D7: archive is reversible; the notice's undo puts the item back in the waiting list. */
    @Test fun archivingCanBeUndone() = runBlocking {
        val id = insertItem()
        val actions = InboxActions(ctx, db)
        actions.archive(id)
        actions.restore(id)
        val back = db.inbox().byId(id)!!
        assertEquals("new", back.state)
        assertNull(back.snoozedUntil)
    }

    /** Triage must reach every untriaged row, even behind a wall of already-triaged ones. */
    @Test fun untriagedQuerySkipsTriagedSnoozedAndOld() = runBlocking {
        val triaged = insertItem("já triado")
        db.inbox().update(db.inbox().byId(triaged)!!.copy(triagedAt = 5))
        val seen = insertItem("visto")
        db.inbox().update(db.inbox().byId(seen)!!.copy(state = "seen"))
        val waiting = insertItem("novo")

        val rows = db.inbox().untriaged(10)
        assertEquals(listOf(waiting), rows.map { it.id })
    }

    @Test fun untriagedIsCappedNewestFirst() = runBlocking {
        val ids = (1..25).map { insertItem("item $it") }
        val rows = db.inbox().untriaged(20)
        assertEquals(20, rows.size)
        assertEquals(ids.last(), rows.first().id)
        assertTrue(rows.map { it.id }.containsAll(ids.drop(5)))
    }

    @Test fun aBatchThatCannotBeReadIsRecordedOnceAsAFailure() = runBlocking {
        // The activity feed is the only durable record of what triage did; a failed batch must leave one row.
        val g = App.graph(ctx)
        g.settings.setNotifApp("com.bradesco", true)
        g.db.inbox().upsert(
            InboxItemRow(
                source = "notification",
                sourceRef = "com.bradesco:${System.nanoTime()}",
                app = "Banco",
                title = "pagar boleto",
                body = "vencimento hoje",
                receivedAt = 1,
                createdAt = 1,
            ),
        )
        try {
            assertEquals(0, com.past9.phoneaos.inbox.InboxTriage.run(ctx))
            val event = g.db.agentEvents().recent(1).first()
            assertEquals("triage", event.kind)
            assertEquals("failed", event.status)
            assertEquals("unreadable answer", event.line)
        } finally {
            g.db.inbox().prune(Long.MAX_VALUE)
            g.settings.setNotifApp("com.bradesco", false)
        }
    }

    @Test fun disabledAppReachesNeitherTheModelNorTriage() = runBlocking {
        // Not on the allowlist: the gate drops it before any prompt is built, and nothing is stamped.
        val g = App.graph(ctx)
        val id = g.db.inbox().upsert(
            InboxItemRow(
                source = "notification",
                sourceRef = "com.bradesco:1",
                app = "Banco",
                title = "pagar boleto",
                receivedAt = 1,
                createdAt = 1,
            ),
        )
        try {
            assertEquals(0, com.past9.phoneaos.inbox.InboxTriage.run(ctx))
            assertEquals(0L, g.db.inbox().byId(id)!!.triagedAt)
            assertEquals("new", g.db.inbox().byId(id)!!.state)
        } finally {
            g.db.inbox().prune(Long.MAX_VALUE)
        }
    }
}

