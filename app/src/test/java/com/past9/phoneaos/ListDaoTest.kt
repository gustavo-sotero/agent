package com.past9.phoneaos

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The list tables: sparse positions, a swap that survives, checked state, and a delete that takes its items. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListDaoTest {
    private lateinit var db: AppDb
    private val dao get() = db.listDao()

    @Before fun setUp() {
        db = AppDb.inMemory(ApplicationProvider.getApplicationContext<Application>())
    }

    @After fun tearDown() = db.close()

    private fun list(title: String = "Groceries") = runBlocking { dao.insertList(ListRow(title = title, createdAt = 1, updatedAt = 1)) }
    private fun item(listId: Long, text: String) = runBlocking {
        dao.insertItem(ListItemRow(listId = listId, text = text, position = dao.nextPosition(listId), createdAt = 1, updatedAt = 1))
    }

    @Test fun positionsStartAtZeroAndNeverRepeatAfterADelete() {
        val id = list()
        assertEquals(0, runBlocking { dao.nextPosition(id) })
        val milk = item(id, "Milk")
        assertEquals(1, runBlocking { dao.nextPosition(id) })
        item(id, "Bread")
        assertEquals(2, runBlocking { dao.nextPosition(id) })

        runBlocking { dao.deleteItem(milk) }
        assertEquals(2, runBlocking { dao.nextPosition(id) })
        item(id, "Eggs")
        val positions = runBlocking { dao.itemsOnce(id) }.map { it.position }
        assertEquals(listOf(1, 2), positions)
    }

    @Test fun moveItemSwapsTwoPositionsAndRefusesTheEnds() {
        val id = list()
        val milk = item(id, "Milk")
        val bread = item(id, "Bread")
        val eggs = item(id, "Eggs")

        assertTrue(runBlocking { dao.moveItem(id, bread, up = true) })
        assertEquals(listOf(bread, milk, eggs), runBlocking { dao.itemsOnce(id) }.map { it.id })

        assertTrue(runBlocking { dao.moveItem(id, bread, up = false) })
        assertEquals(listOf(milk, bread, eggs), runBlocking { dao.itemsOnce(id) }.map { it.id })

        assertFalse(runBlocking { dao.moveItem(id, milk, up = true) })
        assertFalse(runBlocking { dao.moveItem(id, eggs, up = false) })
        assertFalse("an item from another list is not moved", runBlocking { dao.moveItem(list("Other"), milk, up = false) })
    }

    @Test fun checkingAnItemPersists() {
        val id = list()
        val milk = item(id, "Milk")
        val row = runBlocking { dao.items(id).first() }.single()
        runBlocking { dao.updateItem(row.copy(checked = true, updatedAt = 2)) }
        assertTrue(runBlocking { dao.itemsOnce(id) }.single().checked)
        assertEquals(milk, runBlocking { dao.itemsOnce(id) }.single().id)
        runBlocking { dao.updateItem(row.copy(checked = false, updatedAt = 3)) }
        assertFalse(runBlocking { dao.itemsOnce(id) }.single().checked)
    }

    @Test fun deletingAListTakesItsItemsAndLeavesOtherListsAlone() {
        val id = list("Groceries")
        item(id, "Milk")
        item(id, "Bread")
        val other = list("Packing")
        item(other, "Passport")

        runBlocking { dao.deleteListWithItems(id) }

        assertNull(runBlocking { dao.list(id).first() })
        assertTrue(runBlocking { dao.itemsOnce(id) }.isEmpty())
        assertEquals(listOf("Passport"), runBlocking { dao.itemsOnce(other) }.map { it.text })
    }

    @Test fun itemTextIsStoredExactly() {
        val id = list()
        item(id, "  Milk, semi-skimmed  ")
        assertEquals("  Milk, semi-skimmed  ", runBlocking { dao.itemsOnce(id) }.single().text)
    }

    @Test fun listsComeBackMostRecentlyChangedFirst() {
        val first = list("Groceries")
        val second = list("Packing")
        val rows = runBlocking { dao.lists().first() }
        assertEquals(listOf(second, first), rows.map { it.id })
        runBlocking { dao.updateList(rows.last().copy(title = "Groceries and more", updatedAt = 99)) }
        assertEquals(first, runBlocking { dao.lists().first() }.first().id)
    }
}
