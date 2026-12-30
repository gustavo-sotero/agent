package com.past9.phoneaos.notify

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.triggers.HabitReminders
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardActionTest {
    private lateinit var ctx: Context
    private val db get() = App.graph(ctx).db

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        runBlocking { db.chat().clear() }
    }

    @Test fun habitDoneUpdatesCardAndUndoRestoresTheCheckIn() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Water", frequency = "daily", preferredTime = "08:00", createdAt = 1))
        val date = LocalDate.now().toString()
        val card = CardStore.upsert(ctx, CardSpec(
            key = "habit:$id:$date:100", type = "habit", title = "Water", text = "Time for Water",
            category = CardCategory.HABITS, channelId = "messages",
            actions = listOf(
                CardAction("done", ctx.getString(R.string.action_done), "done", primary = true),
                CardAction("later", ctx.getString(R.string.action_later), "snooze"),
            ),
            ref = JSONObject().put("habitId", id).put("date", date),
        ))
        // before snapshot: no check-in today
        assertTrue(CardActions.perform(ctx, card.id, "done"))
        val mark = db.habits().checkins(id, date).first { it.date == date }
        assertEquals(HabitPlan.DONE, mark.state)
        val meta = JSONObject(CardStore.card(ctx, card.id)!!.meta)
        assertEquals("done", meta.getString("state"))
        assertTrue(meta.getString("stateLabel").isNotEmpty())
        assertTrue(meta.getJSONObject("undo").has("snapshot"))

        assertTrue(CardActions.perform(ctx, card.id, "undo"))
        assertTrue("undo removes the day's check-in", db.habits().checkins(id, date).none { it.date == date })
        val after = JSONObject(CardStore.card(ctx, card.id)!!.meta)
        assertEquals("open", after.getString("state"))
        assertTrue(!after.has("undo"))
        assertTrue(after.getJSONArray("events").length() >= 3)
    }

    @Test fun existingQuestionItemSupportsOpenActionFromTrayFallback() = runBlocking {
        val questionId = db.chat().insert(com.past9.phoneaos.data.ChatItem(
            kind = "question", text = "Which?",
            meta = JSONObject().put("options", org.json.JSONArray(listOf("A", "B"))).toString(),
        ))
        assertTrue(CardActions.perform(ctx, questionId, "open"))
    }

    @Test fun unknownActionIdAndKindNeverMutateTheCard() = runBlocking {
        val card = CardStore.upsert(ctx, CardSpec(
            key = "task:unknown-action", type = "task", title = "Task", text = "Body",
            category = CardCategory.REMINDERS, channelId = "messages",
            actions = listOf(CardAction("mystery", "Mystery", "mystery_kind", primary = true)),
            ref = JSONObject().put("taskId", 999999L),
        ))
        val before = CardStore.card(ctx, card.id)!!.meta
        assertEquals(CardActions.PerformResult.UNKNOWN_ACTION, CardActions.performResult(ctx, card.id, "missing-id"))
        assertEquals(CardActions.PerformResult.UNKNOWN_ACTION, CardActions.performResult(ctx, card.id, "mystery"))
        assertEquals(CardActions.PerformResult.MISSING_CARD, CardActions.performResult(ctx, -42L, "open"))
        val after = CardStore.card(ctx, card.id)!!.meta
        assertEquals(before, after)
        val meta = JSONObject(after)
        assertEquals("open", meta.getString("state"))
        assertEquals(1, meta.getJSONArray("events").length())
    }
}
