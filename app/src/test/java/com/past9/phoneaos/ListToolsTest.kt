package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.ListAddTool
import com.past9.phoneaos.tools.ListCheckTool
import com.past9.phoneaos.tools.ListItemsTool
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The agent operates the same rows the Lists screen shows; nothing here invents a second store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListToolsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val dao get() = App.graph(ctx).db.listDao()
    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private val add = ListAddTool(ctx)
    private val check = ListCheckTool(ctx)
    private val items = ListItemsTool(ctx)

    @Before fun setUp() {
        runBlocking { dao.lists().first().forEach { dao.deleteListWithItems(it.id) } }
    }

    private suspend fun addItems(list: String, vararg texts: String) =
        add.run(JSONObject().put("list", list).put("items", JSONArray(texts.toList())), toolCtx)

    private suspend fun texts(listId: Long) = dao.itemsOnce(listId).map { it.text }

    @Test fun addingCreatesTheListAndAppendsInOrder() = runBlocking {
        assertEquals("Added 2 to Groceries", addItems("Groceries", "Milk", "Bread"))
        val list = dao.lists().first().single()
        assertEquals("Groceries", list.title)
        assertEquals(listOf("Milk", "Bread"), texts(list.id))

        addItems("groceries", "Eggs")
        assertEquals("a name in another case is the same list", 1, dao.lists().first().size)
        assertEquals(listOf("Milk", "Bread", "Eggs"), texts(list.id))
    }

    @Test fun aBlankItemIsSkippedAndNothingIsAddedWhenAllAreBlank() = runBlocking {
        assertEquals("Added 1 to Packing", addItems("Packing", "Passport", "  "))
        assertEquals("Not added: no items to add.", addItems("Packing", " "))
        assertEquals(listOf("Passport"), texts(dao.lists().first().single().id))
    }

    @Test fun checkingMatchesExactlyFirstThenByAUniquePart() = runBlocking {
        addItems("Groceries", "Milk", "Bread")
        val list = dao.lists().first().single()
        check.run(JSONObject().put("list", "Groceries").put("item", "bread"), toolCtx)
        assertTrue(dao.itemsOnce(list.id).single { it.text == "Bread" }.checked)
        check.run(JSONObject().put("list", "Groceries").put("item", "Mil"), toolCtx)
        assertTrue(dao.itemsOnce(list.id).single { it.text == "Milk" }.checked)

        check.run(JSONObject().put("list", "Groceries").put("item", "Milk").put("checked", false), toolCtx)
        assertFalse(dao.itemsOnce(list.id).single { it.text == "Milk" }.checked)
    }

    @Test fun anAmbiguousNameIsRefusedWithTheCandidates() = runBlocking {
        addItems("Groceries", "Milk", "Milk chocolate")
        val answer = check.run(JSONObject().put("list", "Groceries").put("item", "ilk"), toolCtx)
        assertTrue(answer.startsWith("Not changed:"))
        assertTrue(answer.contains("Milk chocolate"))
        assertTrue(answer.contains("Milk"))
    }

    @Test fun anUnknownListSaysSo() = runBlocking {
        assertTrue(check.run(JSONObject().put("list", "Nope").put("item", "Milk"), toolCtx).contains("no list called Nope"))
        assertTrue(check.run(JSONObject().put("list", "Nope").put("item", " "), toolCtx).contains("which item"))
    }

    @Test fun listingShowsTheOrderAndTheCheckState() = runBlocking {
        addItems("Groceries", "Milk", "Bread")
        check.run(JSONObject().put("list", "Groceries").put("item", "Milk"), toolCtx)
        val out = JSONObject(items.run(JSONObject().put("list", "groceries"), toolCtx))
        assertEquals("Groceries", out.getString("list"))
        assertEquals("[x] Milk\n[ ] Bread", out.getString("text"))
    }

    @Test fun listingAnUnknownListNamesTheOnesThatExist() = runBlocking {
        addItems("Groceries", "Milk")
        val out = JSONObject(items.run(JSONObject().put("list", "Packing"), toolCtx))
        assertEquals("Groceries", out.getJSONArray("lists").getString(0))
    }
}
