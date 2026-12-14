package com.past9.phoneaos

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.remote.DataOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * One deletion contract (audit C.9, decision 7): every deletion that can be put back keeps a working Undo, and only
 * the irreversible ones keep a confirmation sheet. This pins the "put back" half for every action that gained one;
 * the sheet half lives in the screen tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DestructiveContractTest {
    private lateinit var ctx: Application

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
    }

    /** restoreTask writes through a scope, so the assertion waits for the row rather than for a flag. */
    private suspend fun awaitTask(id: Long): TaskRow? {
        val db = App.graph(ctx).db
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            db.tasks().task(id)?.let { return it }
            delay(20)
        }
        return db.tasks().task(id)
    }

    @Test
    fun aDeletedTaskComesBackIdentical() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        val ops = DataOps(ctx, null, this)
        val task = TaskRow(id = 901, title = "Buy stamps", notes = "the blue ones", status = "todo", createdAt = 1_700_000_000_000, updatedAt = 1_700_000_100_000)
        db.tasks().insertTask(task)

        ops.deleteTask(task.id)
        withTimeout(5_000) { while (db.tasks().task(task.id) != null) delay(20) }
        assertNull(db.tasks().task(task.id))

        ops.restoreTask(task)
        assertEquals(task, awaitTask(task.id))
    }

    @Test
    fun aDeletedListAndItsItemsComeBackTogether() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        val ops = DataOps(ctx, null, this)
        val list = ListRow(id = 902, title = "Groceries", createdAt = 10, updatedAt = 20)
        val items = listOf(
            ListItemRow(id = 911, listId = list.id, text = "Milk", position = 0, createdAt = 10, updatedAt = 10),
            ListItemRow(id = 912, listId = list.id, text = "Bread", checked = true, position = 1, createdAt = 11, updatedAt = 12),
        )
        db.listDao().insertList(list)
        items.forEach { db.listDao().insertItem(it) }
        // The snapshot the caller takes before deleting is exactly what the Undo is handed back.
        val snapshot = db.listDao().itemsOnce(list.id)

        db.listDao().deleteListWithItems(list.id)
        assertNull(db.listDao().itemsOnce(list.id).firstOrNull())
        assertEquals(emptyList<ListItemRow>(), db.listDao().itemsOnce(list.id))

        assertTrue(ops.restoreList(list, snapshot))
        assertEquals(list, db.listDao().lists().first().firstOrNull { it.id == list.id })
        assertEquals(items, db.listDao().itemsOnce(list.id))
    }

    @Test
    fun aDeletedListItemComesBackInItsPosition() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        val list = ListRow(id = 903, title = "Packing", createdAt = 1, updatedAt = 1)
        db.listDao().insertList(list)
        val rows = (0..2).map { i ->
            ListItemRow(id = 920L + i, listId = list.id, text = "item $i", position = i, createdAt = 1, updatedAt = 1)
        }
        rows.forEach { db.listDao().insertItem(it) }

        db.listDao().deleteItem(rows[1].id)
        assertEquals(listOf("item 0", "item 2"), db.listDao().itemsOnce(list.id).map { it.text })

        // Undo re-inserts the same row, id and position included, so the order is the order it had.
        db.listDao().insertItem(rows[1])
        assertEquals(listOf("item 0", "item 1", "item 2"), db.listDao().itemsOnce(list.id).map { it.text })
    }

    @Test
    fun aRemovedCheckinComesBackWithItsState() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        val habit = HabitRow(id = 904, title = "Water", frequency = "daily", dailyTarget = 8, createdAt = 1_700_000_000_000)
        db.habits().insert(habit)
        val checkin = HabitCheckinRow(id = 0, habitId = habit.id, date = "2026-12-07", state = "partial", count = 3, note = "two more", at = 1_765_000_000_000)
        db.habits().upsertCheckin(checkin)

        val gone = db.habits().checkins(habit.id, "2026-12-07").firstOrNull { it.date == "2026-12-07" }
        db.habits().deleteCheckin(habit.id, "2026-12-07")
        assertTrue(db.habits().checkins(habit.id, "2026-12-07").none { it.date == "2026-12-07" })

        // Undo restores the same state, count and note, not a bare "done".
        db.habits().upsertCheckin(gone!!)
        val back = db.habits().checkins(habit.id, "2026-12-07").first { it.date == "2026-12-07" }
        assertEquals("partial", back.state)
        assertEquals(3, back.count)
        assertEquals("two more", back.note)
    }

    @Test
    fun anArchivedHabitComesBackActive() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        val habit = HabitRow(id = 905, title = "Stretch", frequency = "daily", createdAt = 1_700_000_000_000)
        db.habits().insert(habit)

        db.habits().archive(habit.id, 1_765_000_000_000)
        val archived = db.habits().habit(habit.id)!!
        assertFalse(archived.active)
        assertEquals(1_765_000_000_000, archived.archivedAt)

        db.habits().update(habit.copy(active = true, archivedAt = null))
        assertEquals(habit, db.habits().habit(habit.id))
    }

    @Test
    fun everyDeletionNoticeNamesItsUndo() {
        val s = { id: Int -> ctx.getString(id) }
        // The notice and the button are separate strings, and both are localized: the line says what went, the button
        // says there is a way back.
        assertTrue(s(R.string.tasks_deleted).isNotBlank())
        assertTrue(s(R.string.lists_deleted).isNotBlank())
        assertTrue(s(R.string.lists_item_deleted).isNotBlank())
        assertTrue(s(R.string.habit_undone).isNotBlank())
        assertTrue(s(R.string.habits_archived).isNotBlank())
        assertTrue(s(R.string.ui_undo).isNotBlank())
    }
}
