package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import com.past9.phoneaos.data.ListDao
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone's own checklists. A list is local (D32): a computer has no list entity, so the same screen and these tools
 * both read `g.db` whether or not a computer is linked.
 */

/** The list with this title, ignoring case, or a new one; both the list's stamp and the items land together. */
private suspend fun listFor(dao: ListDao, title: String, now: Long): ListRow {
    val wanted = title.trim()
    return dao.lists().first().firstOrNull { it.title.equals(wanted, ignoreCase = true) }
        ?: ListRow(title = wanted, createdAt = now, updatedAt = now).let { row ->
            row.copy(id = dao.insertList(row))
        }
}

class ListAddTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_add",
        "Adds items to one of the user's lists on the phone, creating the list when it does not exist yet. Use it for shopping, packing and checklists; tasks with dates belong in task_add.",
        schema(listOf("list", "items"), "list" to str("The list's name, e.g. Groceries"), "items" to strList("Items to add, in order")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val name = input.optString("list").trim()
        if (name.isBlank()) return "Not added: a list needs a name."
        val array = input.optJSONArray("items")
        val texts = buildList {
            if (array != null) for (i in 0 until array.length()) array.optString(i).trim().takeIf { it.isNotBlank() }?.let(::add)
        }
        if (texts.isEmpty()) return "Not added: no items to add."
        val now = System.currentTimeMillis()
        val list = listFor(dao, name, now)
        for (text in texts) {
            dao.insertItem(ListItemRow(listId = list.id, text = text, position = dao.nextPosition(list.id), createdAt = now, updatedAt = now))
        }
        dao.updateList(list.copy(updatedAt = now))
        return "Added ${texts.size} to ${list.title}"
    }
}

class ListCheckTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_check",
        "Checks or unchecks one item on the user's list. The item is matched exactly first, then by a unique part of its text; an ambiguous name is refused with the candidates.",
        schema(listOf("list", "item"), "list" to str("The list's name"), "item" to str("The item's text, or a unique part of it"),
            "checked" to bool("True checks it off, false puts it back")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val name = input.optString("list").trim()
        val wanted = input.optString("item").trim()
        if (wanted.isBlank()) return "Not changed: which item?"
        val list = dao.lists().first().firstOrNull { it.title.equals(name, ignoreCase = true) }
            ?: return "Not changed: no list called $name."
        val items = dao.itemsOnce(list.id)
        if (items.isEmpty()) return "Not changed: ${list.title} is empty."
        val match = items.firstOrNull { it.text.equals(wanted, ignoreCase = true) }
            ?: items.filter { it.text.contains(wanted, ignoreCase = true) }.let { found ->
                if (found.size == 1) found.single() else return "Not changed: $wanted matches ${found.size}: ${found.joinToString { it.text }}."
            }
        val checked = if (input.has("checked")) input.optBoolean("checked") else true
        dao.updateItem(match.copy(checked = checked, updatedAt = System.currentTimeMillis()))
        dao.updateList(list.copy(updatedAt = System.currentTimeMillis()))
        return "${if (checked) "Checked" else "Unchecked"} ${match.text} on ${list.title}"
    }
}

class ListItemsTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_items", "Lists the items of one of the user's lists, in the order the screen shows them, each marked [x] or [ ].",
        schema(listOf("list"), "list" to str("The list's name")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val name = input.optString("list").trim()
        val lists = dao.lists().first()
        val list = lists.firstOrNull { it.title.equals(name, ignoreCase = true) }
            ?: return JSONObject().put("error", "no list called $name").put("lists", JSONArray(lists.map { it.title })).toString()
        val items = dao.itemsOnce(list.id)
        val rows = JSONArray()
        items.forEach { rows.put(JSONObject().put("text", it.text).put("checked", it.checked)) }
        return JSONObject().put("list", list.title).put("items", rows)
            .put("text", items.joinToString("\n") { (if (it.checked) "[x] " else "[ ] ") + it.text })
            .toString()
    }
}
