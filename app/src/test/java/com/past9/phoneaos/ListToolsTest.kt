package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.tools.ListAddTool
import com.past9.phoneaos.tools.ListCheckTool
import com.past9.phoneaos.tools.ListCreateTool
import com.past9.phoneaos.tools.ListDeleteTool
import com.past9.phoneaos.tools.ListItemDeleteTool
import com.past9.phoneaos.tools.ListItemMoveTool
import com.past9.phoneaos.tools.ListItemUpdateTool
import com.past9.phoneaos.tools.ListItemsTool
import com.past9.phoneaos.tools.ListListsTool
import com.past9.phoneaos.tools.ListRenameTool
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

    private fun toolCtx(answer: String? = null, asked: MutableList<String>? = null) = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? {
            asked?.add(question)
            return answer
        }
        override suspend fun notify(title: String, body: String) {}
    }
    private val toolCtx = toolCtx()

    private val add = ListAddTool(ctx)
    private val check = ListCheckTool(ctx)
    private val items = ListItemsTool(ctx)
    private val lists = ListListsTool(ctx)
    private val create = ListCreateTool(ctx)
    private val rename = ListRenameTool(ctx)
    private val delete = ListDeleteTool(ctx)
    private val updateItem = ListItemUpdateTool(ctx)
    private val deleteItem = ListItemDeleteTool(ctx)
    private val moveItem = ListItemMoveTool(ctx)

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

    @Test fun duplicatesAreSkipped() = runBlocking {
        addItems("Groceries", "Milk", "Bread")
        assertEquals("Nothing added: Milk, Bread already on Groceries.", addItems("Groceries", " milk ", "BREAD"))
        assertEquals("Added 1 to Groceries (1 already there: Milk).", addItems("Groceries", "Milk", "Eggs"))
        assertEquals(listOf("Milk", "Bread", "Eggs"), texts(dao.lists().first().single().id))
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
        val answer = JSONObject(check.run(JSONObject().put("list", "Groceries").put("item", "ilk"), toolCtx))
        assertTrue(answer.getString("error").startsWith("ilk matches 2"))
        val candidates = answer.getJSONArray("candidates")
        assertEquals(2, candidates.length())
        assertTrue(candidates.toString().contains("Milk chocolate"))
        assertTrue(candidates.getJSONObject(0).has("id"))
    }

    @Test fun anUnknownListSaysSoWithIds() = runBlocking {
        addItems("Groceries", "Milk")
        val unknown = JSONObject(check.run(JSONObject().put("list", "Nope").put("item", "Milk"), toolCtx))
        assertTrue(unknown.getString("error").contains("no list called Nope"))
        assertEquals("Groceries", unknown.getJSONArray("lists").getJSONObject(0).getString("title"))
        assertTrue(unknown.getJSONArray("lists").getJSONObject(0).getLong("id") > 0)
        val blank = JSONObject(check.run(JSONObject().put("list", "Nope").put("item", " "), toolCtx))
        assertTrue(blank.getString("error").contains("which item"))
    }

    @Test fun zeroMatchesAndEmptyListAreJsonErrors() = runBlocking {
        addItems("Groceries", "Milk")
        val zero = JSONObject(check.run(JSONObject().put("list", "Groceries").put("item", "zzz"), toolCtx))
        assertTrue(zero.getString("error").contains("zzz matches 0"))
        addItems("Empty", "x")
        val list = dao.lists().first().first { it.title == "Empty" }
        val empty = dao.itemsOnce(list.id).single()
        dao.deleteItem(empty.id)
        val answer = JSONObject(check.run(JSONObject().put("list", "Empty").put("item", "x"), toolCtx))
        assertEquals("list is empty", answer.getString("error"))
    }

    @Test fun listingShowsTheOrderAndTheCheckState() = runBlocking {
        addItems("Groceries", "Milk", "Bread")
        check.run(JSONObject().put("list", "Groceries").put("item", "Milk"), toolCtx)
        val out = JSONObject(items.run(JSONObject().put("list", "groceries"), toolCtx))
        assertEquals("Groceries", out.getString("list"))
        assertEquals("[x] Milk\n[ ] Bread", out.getString("text"))
        val rows = out.getJSONArray("items")
        assertEquals(2, rows.length())
        assertTrue(rows.getJSONObject(0).getLong("id") > 0)
        assertEquals(0, rows.getJSONObject(0).getInt("position"))
        assertTrue(rows.getJSONObject(0).getBoolean("checked"))
        assertFalse(rows.getJSONObject(1).getBoolean("checked"))
    }

    @Test fun listingAnUnknownListNamesTheOnesThatExist() = runBlocking {
        addItems("Groceries", "Milk")
        val out = JSONObject(items.run(JSONObject().put("list", "Packing"), toolCtx))
        assertEquals("Groceries", out.getJSONArray("lists").getJSONObject(0).getString("title"))
        assertTrue(out.getJSONArray("lists").getJSONObject(0).getLong("id") > 0)
    }

    @Test fun listListsCreateRenameAndDuplicateTitle() = runBlocking {
        assertTrue(JSONObject(lists.run(JSONObject(), toolCtx)).getJSONArray("lists").length() == 0)
        val created = create.run(JSONObject().put("title", " Groceries "), toolCtx)
        val groceriesId = dao.lists().first().single().id
        assertEquals("Created list Groceries (#$groceriesId).", created)
        val dup = JSONObject(create.run(JSONObject().put("title", "groceries"), toolCtx))
        assertEquals("list already exists", dup.getString("error"))
        assertEquals(groceriesId, dup.getJSONArray("lists").getJSONObject(0).getLong("id"))
        assertTrue(JSONObject(create.run(JSONObject().put("title", " "), toolCtx)).getString("error") == "a list needs a name")

        val out = JSONObject(lists.run(JSONObject(), toolCtx))
        assertEquals(1, out.getJSONArray("lists").length())
        assertEquals(groceriesId, out.getJSONArray("lists").getJSONObject(0).getLong("id"))
        assertEquals("Groceries", out.getJSONArray("lists").getJSONObject(0).getString("title"))

        val packingCreated = create.run(JSONObject().put("title", "Packing"), toolCtx)
        val packingId = dao.lists().first().first { it.title == "Packing" }.id
        assertEquals("Created list Packing (#$packingId).", packingCreated)
        assertEquals("Renamed Packing to Travel.", rename.run(JSONObject().put("list_id", packingId).put("title", "Travel"), toolCtx))
        val conflict = JSONObject(rename.run(JSONObject().put("list", "Travel").put("title", "groceries"), toolCtx))
        assertEquals("list already exists", conflict.getString("error"))
        assertEquals("Groceries", conflict.getJSONArray("lists").getJSONObject(0).getString("title"))
        assertEquals("no list called Nope", JSONObject(rename.run(JSONObject().put("list", "Nope").put("title", "X"), toolCtx)).getString("error"))
        assertEquals("a list needs a name", JSONObject(rename.run(JSONObject().put("list", "Travel").put("title", " "), toolCtx)).getString("error"))
    }

    @Test fun deletingAListAndAnItemAsksFirst() = runBlocking {
        addItems("Groceries", "Milk", "Bread")
        val list = dao.lists().first().single()
        val asked = mutableListOf<String>()

        assertEquals("approval_required: no interactive answer in a background run.",
            delete.run(JSONObject().put("list", "Groceries"), toolCtx(null, asked)))
        assertEquals(1, dao.lists().first().size)
        assertEquals("policy_denied: the user declined.",
            delete.run(JSONObject().put("list", "Groceries"), toolCtx("Decline")))
        assertEquals(1, dao.lists().first().size)
        assertTrue(asked.single().startsWith("APPROVAL|Delete list \"Groceries\"?|Deletes 2 items."))

        val milk = dao.itemsOnce(list.id).first()
        assertEquals("approval_required: no interactive answer in a background run.",
            deleteItem.run(JSONObject().put("list", "Groceries").put("item_id", milk.id), toolCtx(null)))
        assertEquals("policy_denied: the user declined.",
            deleteItem.run(JSONObject().put("list", "Groceries").put("item", "milk"), toolCtx("Decline")))
        assertEquals(2, dao.itemsOnce(list.id).size)

        assertEquals("Deleted \"Milk\" from Groceries.",
            deleteItem.run(JSONObject().put("list", "Groceries").put("item_id", milk.id), toolCtx("Approve")))
        assertEquals(listOf("Bread"), texts(list.id))
        assertEquals("Deleted list Groceries and 1 items.",
            delete.run(JSONObject().put("list_id", list.id), toolCtx("Approve")))
        assertTrue(dao.lists().first().isEmpty())
    }

    @Test fun updatingAnItemRefusesDuplicatesAndTouchesTheList() = runBlocking {
        addItems("Groceries", "Milk", "Bread")
        val list = dao.lists().first().single()
        val milk = dao.itemsOnce(list.id).first { it.text == "Milk" }
        assertEquals("Updated item in Groceries.",
            updateItem.run(JSONObject().put("list", "Groceries").put("item_id", milk.id).put("text", "Oat milk"), toolCtx))
        assertEquals(listOf("Oat milk", "Bread"), texts(list.id))
        val dup = JSONObject(updateItem.run(JSONObject().put("list", "Groceries").put("item", "Oat milk").put("text", "bread"), toolCtx))
        assertEquals("item already on list", dup.getString("error"))
        assertEquals("Bread", dup.getJSONArray("candidates").getJSONObject(0).getString("text"))
        assertTrue(dao.lists().first().single().updatedAt >= list.updatedAt)
        assertTrue(JSONObject(updateItem.run(JSONObject().put("list", "Groceries").put("item", "Bread").put("text", " "), toolCtx)).has("error"))
    }

    @Test fun movingItemsUpDownAndAtTheEdges() = runBlocking {
        addItems("Groceries", "Milk", "Bread", "Eggs")
        val list = dao.lists().first().single()
        val milk = dao.itemsOnce(list.id).first { it.text == "Milk" }
        val bread = dao.itemsOnce(list.id).first { it.text == "Bread" }
        assertEquals("Moved \"Bread\" up in Groceries.",
            moveItem.run(JSONObject().put("list", "Groceries").put("item_id", bread.id).put("direction", "up"), toolCtx))
        assertEquals(listOf("Bread", "Milk", "Eggs"), texts(list.id))
        val edge = JSONObject(moveItem.run(JSONObject().put("list", "Groceries").put("item", "bread").put("direction", "up"), toolCtx))
        assertEquals("already_first", edge.getString("error"))
        assertEquals(list.id, edge.getJSONObject("list").getLong("id"))
        assertEquals(bread.id, edge.getLong("item_id"))
        assertEquals(listOf("Bread", "Milk", "Eggs"), texts(list.id))
        val last = JSONObject(moveItem.run(JSONObject().put("list", "Groceries").put("item", "Eggs").put("direction", "down"), toolCtx))
        assertEquals("already_last", last.getString("error"))
        assertEquals("Moved \"Bread\" down in Groceries.",
            moveItem.run(JSONObject().put("list", "Groceries").put("item", "bread").put("direction", "down"), toolCtx))
        assertEquals(listOf("Milk", "Bread", "Eggs"), texts(list.id))
        assertTrue(JSONObject(moveItem.run(JSONObject().put("list", "Groceries").put("item", "Bread").put("direction", "sideways"), toolCtx)).has("error"))
    }
}
