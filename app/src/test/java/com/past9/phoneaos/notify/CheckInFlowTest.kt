package com.past9.phoneaos.notify

import android.content.Context
import android.content.Context as Ctx
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B4/B-G4: check-in has exactly done/stay/later, repeats every 25 min without cap, quiet defers it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CheckInFlowTest {
    private lateinit var ctx: Ctx
    private val db get() = App.graph(ctx).db
    private val toolCtx = object : com.past9.phoneaos.agent.ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject) = 0L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        runBlocking {
            ctx = ApplicationProvider.getApplicationContext()
            App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
            App.graph(ctx).settings.setExtraNow("quiet_mode", null)
            db.chat().clear()
            ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    private suspend fun latestTaskCard() = db.chat().notificationByKey("%\"type\":\"task\"%")!!

    @Test fun startSchedules25mThenStayRepeatsWithSameCardActionsAndDoneCloses() = runBlocking {
        val now = System.currentTimeMillis()
        val due = now - 60_000
        val id = db.tasks().insertTask(TaskRow(title = "Report", notes = "notes not used", owner = "user", dueAt = due, reminder = ReminderEscalation.NORMAL, createdAt = due, updatedAt = due))
        Reminders.fire(ctx, id, due)
        val firstCard = latestTaskCard()
        assertEquals(listOf("start", "done", "later"), CardMeta.actions(JSONObject(firstCard.meta)).map { it.id })

        Reminders.start(ctx, id)
        val started = db.reminders().state(id)!!
        assertEquals(ReminderEscalation.PHASE_CHECKIN, started.phase)
        assertTrue(started.nextAt!! in (System.currentTimeMillis() + 24 * 60_000L)..(System.currentTimeMillis() + 26 * 60_000L))
        assertEquals("doing", db.tasks().task(id)!!.status)

        // first check-in
        Reminders.fire(ctx, id, started.nextAt!!)
        val card = latestTaskCard()
        assertEquals(firstCard.id, card.id)
        val meta = JSONObject(card.meta)
        assertTrue(meta.getString("text").contains("Report"))
        assertTrue(!meta.getString("text").contains("notes not used"))
        val actions = CardMeta.actions(meta)
        assertEquals(listOf(ctx.getString(R.string.action_checkin_done), ctx.getString(R.string.action_stay), ctx.getString(R.string.action_later)), actions.map { it.label })
        assertEquals(listOf("done", "stay", "later"), actions.map { it.id })

        // stay repeats 3 times without cap on the same card/key
        repeat(3) {
            assertTrue(CardActions.perform(ctx, card.id, "stay"))
            val row = db.reminders().state(id)!!
            assertEquals(ReminderEscalation.PHASE_CHECKIN, row.phase)
            assertTrue(row.nextAt!! > System.currentTimeMillis() + 20 * 60_000L)
            Reminders.fire(ctx, id, row.nextAt!!)
            assertEquals(card.id, latestTaskCard().id)
            assertEquals("doing", db.tasks().task(id)!!.status)
        }

        // done completes and closes the card
        assertTrue(CardActions.perform(ctx, card.id, "done"))
        assertEquals("done", db.tasks().task(id)!!.status)
        val closed = JSONObject(db.chat().get(card.id)!!.meta)
        assertEquals("done", closed.getString("state"))
        assertTrue(closed.has("undo"))
    }

    @Test fun laterSetsDueIn60MinutesAndCloses() = runBlocking {
        val now = System.currentTimeMillis()
        val due = now - 60_000
        val id = db.tasks().insertTask(TaskRow(title = "Report", owner = "user", dueAt = due, reminder = ReminderEscalation.NORMAL, createdAt = due, updatedAt = due))
        Reminders.fire(ctx, id, due)
        Reminders.start(ctx, id)
        Reminders.fire(ctx, id, db.reminders().state(id)!!.nextAt!!)
        val card = latestTaskCard()
        assertTrue(CardActions.perform(ctx, card.id, "later"))
        val t = db.tasks().task(id)!!
        assertTrue(t.dueAt!! in (now + 59 * 60_000L)..(System.currentTimeMillis() + 61 * 60_000L))
        assertEquals("done", JSONObject(db.chat().get(card.id)!!.meta).getString("state"))
    }
}
