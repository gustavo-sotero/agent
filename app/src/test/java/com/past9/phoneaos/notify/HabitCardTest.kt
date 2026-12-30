package com.past9.phoneaos.notify

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.triggers.HabitReminders
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** B2: habit cards use due copy for target <= 1, progress copy for > 1, honest actions, and live +1/Undo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HabitCardTest {
    private lateinit var ctx: Context
    private val db get() = App.graph(ctx).db

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        runBlocking {
            db.chat().clear()
            db.habits().all().forEach { h ->
                db.habits().checkinsSince("0000-01-01").filter { it.habitId == h.id }.forEach { db.habits().deleteCheckin(it.habitId, it.date) }
                db.habits().archive(h.id, System.currentTimeMillis())
            }
        }
    }

    private suspend fun fixed() = db.chat().items().single { it.kind == CardMeta.KIND && JSONObject(it.meta).optString("type") == "habit" }

    @Test fun targetOneUsesDueCopyAndThreeNonSecondaryActions() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Read", frequency = "daily", preferredTime = "08:00", dailyTarget = 1, unit = "pages", createdAt = 1))
        HabitReminders.fire(ctx, id, System.currentTimeMillis())
        val meta = JSONObject(fixed().meta)
        val actions = CardMeta.actions(meta)
        assertEquals(listOf("done", "later", "silence"), actions.map { it.id })
        assertTrue(actions.none { it.secondary })
        assertTrue(meta.getString("text").contains("Read"))
        assertFalse(meta.getString("text").contains("0 of 1"))
        assertTrue(meta.getString("key").startsWith("habit:$id:"))
    }

    @Test fun targetManyShowsProgressAndPlusOneUpdatesCardWithUndo() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Water", frequency = "daily", preferredTime = "08:00", dailyTarget = 2, unit = "cups", createdAt = 2))
        val at = System.currentTimeMillis()
        HabitReminders.fire(ctx, id, at)
        val card = fixed()
        val meta = JSONObject(card.meta)
        val actions = CardMeta.actions(meta)
        assertEquals(listOf("step", "done", "later", "silence"), actions.map { it.id })
        assertTrue(actions.single { it.id == "silence" }.secondary)
        assertTrue(meta.getString("text").contains("0 of 2"))
        assertTrue(CardActions.perform(ctx, card.id, "step"))
        val mark = db.habits().checkins(id, LocalDate.now().toString()).first()
        assertEquals(1, mark.count)
        val after = JSONObject(CardStore.card(ctx, card.id)!!.meta)
        assertTrue(after.getString("text").contains("1 of 2"))
        assertEquals("open", after.getString("state"))
        assertTrue(after.has("undo"))
        // UI/legacy answers refresh an existing card too
        HabitReminders.record(ctx, db.habits().habit(id)!!, LocalDate.now(), 1)
        HabitReminders.refreshCard(ctx, id, LocalDate.now().toString(), null)
        assertTrue(JSONObject(CardStore.card(ctx, card.id)!!.meta).getString("text").contains("2 of 2"))
    }
}
