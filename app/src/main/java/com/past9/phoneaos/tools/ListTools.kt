package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import com.past9.phoneaos.agent.schema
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

private fun listJson(row: ListRow): JSONObject = JSONObject().put("id", row.id).put("title", row.title)
private fun listsJson(rows: List<ListRow>): JSONArray = JSONArray(rows.map(::listJson))
private fun itemsJson(rows: List<ListItemRow>): JSONArray = JSONArray(rows.map {
    JSONObject().put("id", it.id).put("text", it.text).put("checked", it.checked).put("position", it.position)
})
private fun itemCandidates(rows: List<ListItemRow>): JSONArray = JSONArray(rows.map {
    JSONObject().put("id", it.id).put("text", it.text).put("checked", it.checked)
})
private fun listError(message: String, lists: List<ListRow>): String =
    JSONObject().put("error", message).put("lists", listsJson(lists)).toString()

private sealed interface ListTarget {
    data class Found(val list: ListRow) : ListTarget
    data class Missing(val json: String) : ListTarget
}

/** `list_id` wins over the name; both resolve against the same DAO rows the screen reads. */
private suspend fun resolveList(dao: ListDao, input: JSONObject): ListTarget {
    val all = dao.lists().first()
    if (input.has("list_id") && !input.isNull("list_id")) {
        val id = input.optLong("list_id", -1L)
        return all.firstOrNull { it.id == id }?.let { ListTarget.Found(it) }
            ?: ListTarget.Missing(listError("no list with id ${input.opt("list_id")}", all))
    }
    val name = input.optString("list").trim()
    if (name.isBlank()) return ListTarget.Missing(listError("which list?", all))
    return all.firstOrNull { it.title.equals(name, ignoreCase = true) }?.let { ListTarget.Found(it) }
        ?: ListTarget.Missing(listError("no list called $name", all))
}

private sealed interface ItemTarget {
    data class Found(val item: ListItemRow) : ItemTarget
    data class Missing(val json: String) : ItemTarget
}

/** `item_id` wins; otherwise exact text ignoring case, then a unique part of it, like list_check always did. */
private suspend fun resolveItem(dao: ListDao, list: ListRow, input: JSONObject): ItemTarget {
    val items = dao.itemsOnce(list.id)
    if (input.has("item_id") && !input.isNull("item_id")) {
        val id = input.optLong("item_id", -1L)
        return items.firstOrNull { it.id == id }?.let { ItemTarget.Found(it) }
            ?: ItemTarget.Missing(JSONObject().put("error", "no item with id ${input.opt("item_id")}")
                .put("list", listJson(list)).put("candidates", itemCandidates(items)).toString())
    }
    val wanted = input.optString("item").trim()
    if (wanted.isBlank()) return ItemTarget.Missing(JSONObject().put("error", "which item?")
        .put("list", listJson(list)).put("candidates", itemCandidates(items)).toString())
    if (items.isEmpty()) return ItemTarget.Missing(JSONObject().put("error", "list is empty")
        .put("list", listJson(list)).toString())
    items.firstOrNull { it.text.trim().equals(wanted, ignoreCase = true) }?.let { return ItemTarget.Found(it) }
    val found = items.filter { it.text.contains(wanted, ignoreCase = true) }
    if (found.size == 1) return ItemTarget.Found(found.single())
    return ItemTarget.Missing(JSONObject().put("error", "$wanted matches ${found.size}")
        .put("list", listJson(list)).put("candidates", itemCandidates(found)).toString())
}

class ListListsTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_lists", "Lists the user's lists with their ids and titles, so you can address one by id.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val lists = App.graph(context).db.listDao().lists().first()
        return JSONObject().put("lists", listsJson(lists)).toString()
    }
}

class ListCreateTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_create", "Creates a new empty list on the phone. A list whose title is already there is not created again.",
        schema(listOf("title"), "title" to str("The new list's name")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val title = input.optString("title").trim()
        if (title.isBlank()) return JSONObject().put("error", "a list needs a name").toString()
        val lists = dao.lists().first()
        lists.firstOrNull { it.title.equals(title, ignoreCase = true) }?.let { existing ->
            return JSONObject().put("error", "list already exists").put("lists", listsJson(listOf(existing))).toString()
        }
        val now = System.currentTimeMillis()
        val id = dao.insertList(ListRow(title = title, createdAt = now, updatedAt = now))
        return "Created list $title (#$id)."
    }
}

class ListRenameTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_rename", "Renames one of the user's lists. A title already used by another list is refused with that list's id.",
        schema(listOf("title"), "list" to str("The list's name"), "list_id" to int("The list's id, preferred over the name when known"),
            "title" to str("The new name")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val target = when (val t = resolveList(dao, input)) {
            is ListTarget.Found -> t.list
            is ListTarget.Missing -> return t.json
        }
        val title = input.optString("title").trim()
        if (title.isBlank()) return JSONObject().put("error", "a list needs a name").toString()
        val others = dao.lists().first().filter { it.id != target.id }
        others.firstOrNull { it.title.equals(title, ignoreCase = true) }?.let { existing ->
            return JSONObject().put("error", "list already exists").put("lists", listsJson(listOf(existing))).toString()
        }
        dao.updateList(target.copy(title = title, updatedAt = System.currentTimeMillis()))
        return "Renamed ${target.title} to $title."
    }
}

class ListDeleteTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_delete", "Deletes one of the user's lists and everything on it. This cannot be undone, so it asks first.",
        schema(listOf("list"), "list" to str("The list's name"), "list_id" to int("The list's id, preferred over the name when known")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val list = when (val t = resolveList(dao, input)) {
            is ListTarget.Found -> t.list
            is ListTarget.Missing -> return t.json
        }
        val count = dao.itemsOnce(list.id).size
        val answer = ctx.ask("APPROVAL|Delete list \"${list.title}\"?|Deletes $count items. This cannot be undone.", listOf("Approve", "Decline"))
            ?: return "approval_required: no interactive answer in a background run."
        if (answer != "Approve") return "policy_denied: the user declined."
        dao.deleteListWithItems(list.id)
        return "Deleted list ${list.title} and $count items."
    }
}

class ListAddTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_add",
        "Adds items to one of the user's lists on the phone, creating the list when it does not exist yet. Items already on the list are skipped. Use it for shopping, packing and checklists; tasks with dates belong in task_add.",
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
        val existingBefore = dao.lists().first().firstOrNull { it.title.equals(name, ignoreCase = true) }
        val list = listFor(dao, name, now)
        val existing = existingBefore?.let { dao.itemsOnce(it.id) }.orEmpty()
        val seen = existing.associate { it.text.trim().lowercase() to it.text.trim() }.toMutableMap()
        val added = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        for (text in texts) {
            val key = text.lowercase()
            val current = seen[key]
            if (current != null) skipped += current else { seen[key] = text; added += text }
        }
        if (added.isNotEmpty()) {
            for (text in added) {
                dao.insertItem(ListItemRow(listId = list.id, text = text, position = dao.nextPosition(list.id), createdAt = now, updatedAt = now))
            }
            dao.updateList(list.copy(updatedAt = now))
        }
        return when {
            added.isEmpty() -> "Nothing added: ${skipped.joinToString(", ")} already on ${list.title}."
            skipped.isEmpty() -> "Added ${added.size} to ${list.title}"
            else -> "Added ${added.size} to ${list.title} (${skipped.size} already there: ${skipped.joinToString(", ")})."
        }
    }
}

class ListCheckTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_check",
        "Checks or unchecks one item on the user's list. The item is matched by id, exactly by text, then by a unique part of its text; an ambiguous name is refused with the candidates.",
        schema(listOf("list", "item"), "list" to str("The list's name"), "list_id" to int("The list's id, preferred over the name when known"),
            "item" to str("The item's text, or a unique part of it"), "item_id" to int("The item's id, preferred over the text when known"),
            "checked" to bool("True checks it off, false puts it back")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val wanted = input.optString("item").trim()
        val hasItemId = input.has("item_id") && !input.isNull("item_id")
        if (wanted.isBlank() && !hasItemId) {
            val list = (resolveList(dao, input) as? ListTarget.Found)?.list
            val candidates = if (list != null) itemCandidates(dao.itemsOnce(list.id)) else JSONArray()
            return JSONObject().put("error", "which item?").put("candidates", candidates).toString()
        }
        val list = when (val t = resolveList(dao, input)) {
            is ListTarget.Found -> t.list
            is ListTarget.Missing -> return t.json
        }
        val match = when (val t = resolveItem(dao, list, input)) {
            is ItemTarget.Found -> t.item
            is ItemTarget.Missing -> return t.json
        }
        val checked = if (input.has("checked")) input.optBoolean("checked") else true
        val now = System.currentTimeMillis()
        dao.updateItem(match.copy(checked = checked, updatedAt = now))
        dao.updateList(list.copy(updatedAt = now))
        return "${if (checked) "Checked" else "Unchecked"} ${match.text} on ${list.title}"
    }
}

class ListItemsTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_items", "Lists the items of one of the user's lists with their ids, in the order the screen shows them, each marked [x] or [ ].",
        schema(listOf("list"), "list" to str("The list's name"), "list_id" to int("The list's id, preferred over the name when known")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val list = when (val t = resolveList(dao, input)) {
            is ListTarget.Found -> t.list
            is ListTarget.Missing -> return t.json
        }
        val items = dao.itemsOnce(list.id)
        return JSONObject().put("list", list.title).put("items", itemsJson(items))
            .put("text", items.joinToString("\n") { (if (it.checked) "[x] " else "[ ] ") + it.text })
            .toString()
    }
}

class ListItemUpdateTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_item_update", "Changes the text of one item on a list. Text already on the same list is refused with the existing item's id.",
        schema(listOf("list", "text"), "list" to str("The list's name"), "list_id" to int("The list's id, preferred over the name when known"),
            "item" to str("The item's text, or a unique part of it"), "item_id" to int("The item's id, preferred over the text when known"),
            "text" to str("The new text")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val list = when (val t = resolveList(dao, input)) {
            is ListTarget.Found -> t.list
            is ListTarget.Missing -> return t.json
        }
        val item = when (val t = resolveItem(dao, list, input)) {
            is ItemTarget.Found -> t.item
            is ItemTarget.Missing -> return t.json
        }
        val text = input.optString("text").trim()
        if (text.isBlank()) return JSONObject().put("error", "an item needs text").toString()
        val duplicate = dao.itemsOnce(list.id).firstOrNull { it.id != item.id && it.text.trim().equals(text, ignoreCase = true) }
        if (duplicate != null) {
            return JSONObject().put("error", "item already on list").put("list", listJson(list))
                .put("candidates", itemCandidates(listOf(duplicate))).toString()
        }
        val now = System.currentTimeMillis()
        dao.updateItem(item.copy(text = text, updatedAt = now))
        dao.updateList(list.copy(updatedAt = now))
        return "Updated item in ${list.title}."
    }
}

class ListItemDeleteTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_item_delete", "Deletes one item from a list. This cannot be undone, so it asks first.",
        schema(listOf("list"), "list" to str("The list's name"), "list_id" to int("The list's id, preferred over the name when known"),
            "item" to str("The item's text, or a unique part of it"), "item_id" to int("The item's id, preferred over the text when known")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val list = when (val t = resolveList(dao, input)) {
            is ListTarget.Found -> t.list
            is ListTarget.Missing -> return t.json
        }
        val item = when (val t = resolveItem(dao, list, input)) {
            is ItemTarget.Found -> t.item
            is ItemTarget.Missing -> return t.json
        }
        val answer = ctx.ask("APPROVAL|Delete \"${item.text}\" from \"${list.title}\"?|This cannot be undone.", listOf("Approve", "Decline"))
            ?: return "approval_required: no interactive answer in a background run."
        if (answer != "Approve") return "policy_denied: the user declined."
        dao.deleteItem(item.id)
        dao.updateList(list.copy(updatedAt = System.currentTimeMillis()))
        return "Deleted \"${item.text}\" from ${list.title}."
    }
}

class ListItemMoveTool(private val context: Context) : Tool {
    override val spec = ToolSpec("list_item_move", "Moves one item one place up or down within its list.",
        schema(listOf("list", "direction"), "list" to str("The list's name"), "list_id" to int("The list's id, preferred over the name when known"),
            "item" to str("The item's text, or a unique part of it"), "item_id" to int("The item's id, preferred over the text when known"),
            "direction" to str("up or down")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val dao = App.graph(context).db.listDao()
        val direction = input.optString("direction").trim().lowercase()
        if (direction != "up" && direction != "down") return JSONObject().put("error", "direction must be up or down").toString()
        val list = when (val t = resolveList(dao, input)) {
            is ListTarget.Found -> t.list
            is ListTarget.Missing -> return t.json
        }
        val item = when (val t = resolveItem(dao, list, input)) {
            is ItemTarget.Found -> t.item
            is ItemTarget.Missing -> return t.json
        }
        val up = direction == "up"
        val moved = dao.moveItem(list.id, item.id, up)
        if (!moved) {
            return JSONObject().put("error", if (up) "already_first" else "already_last")
                .put("list", listJson(list)).put("item_id", item.id).toString()
        }
        dao.updateList(list.copy(updatedAt = System.currentTimeMillis()))
        return "Moved \"${item.text}\" $direction in ${list.title}."
    }
}
