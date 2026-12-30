package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.inbox.InboxActions
import com.past9.phoneaos.inbox.InboxTriage
import org.json.JSONArray
import org.json.JSONObject

/** The inbox the notification reader fills: read, triage and silence an app. */
class InboxListTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_list",
        "Lists what arrived in the phone's inbox, newest first, with the local triage already applied.",
        schema(emptyList(), "state" to str("new, seen, actioned, dismissed or snoozed; all when absent"), "limit" to int("how many, at most 50")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = App.graph(context).db
        val state = input.optString("state").trim()
        val limit = input.optInt("limit", 20).coerceIn(1, 50)
        val items = if (state.isBlank()) db.inbox().recent(limit) else db.inbox().page(state, limit)
        return JSONObject().put("items", JSONArray(items.map { item ->
            JSONObject()
                .put("id", item.id)
                .put("app", item.app)
                .put("title", item.title)
                .put("body", item.body)
                .put("received_at", item.receivedAt)
                .put("priority", item.priority)
                .put("state", item.state)
                .put("why", item.why)
                .put("triaged_at", item.triagedAt)
                .put("task_id", item.taskId ?: JSONObject.NULL)
        })).toString()
    }
}

class InboxTriageTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_triage",
        "Triages up to twenty new inbox items: priority, a short reason and, when automatic tasks are on, the suggested task.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val triaged = InboxTriage.run(context)
        return JSONObject().put("triaged", triaged).toString()
    }
}

class InboxMuteTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_mute",
        "Stops an app from reaching the inbox: its future notifications produce no row at all.",
        schema(listOf("app"), "app" to str("the app name as the inbox shows it")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val app = input.optString("app").trim()
        if (app.isBlank()) return JSONObject().put("error", "app is required").toString()
        val g = App.graph(context)
        // The model sees labels ("Banco"), the mute list holds packages: resolve a label against the
        // notification table, and take a package as it came.
        val pkg = if (app.contains('.')) app else g.db.notifications().latestByLabel(app)?.pkg ?: app
        val muted = (g.settings.inboxMuted() + pkg).distinct()
        g.settings.setInboxMuted(muted.toSet())
        return JSONObject().put("muted", pkg).put("apps", JSONArray(muted)).toString()
    }
}

private fun inboxId(input: JSONObject): Long =
    if (input.has("item_id") && !input.isNull("item_id")) input.optLong("item_id", -1L)
    else if (input.has("id") && !input.isNull("id")) input.optLong("id", -1L)
    else -1L

private fun noInboxItem(id: Long): String = JSONObject().put("error", "no inbox item $id").toString()

class InboxUnmuteTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_unmute",
        "Lets a muted app reach the inbox again. Takes the app name the inbox showed or its package.", schema(listOf("app"), "app" to str("the app name or package")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val app = input.optString("app").trim()
        if (app.isBlank()) return JSONObject().put("error", "app is required").toString()
        val g = App.graph(context)
        val current = g.settings.inboxMuted()
        val pkg = if (app.contains('.')) app else g.db.notifications().latestByLabel(app)?.pkg ?: app.takeIf { it in current }
        val list = pkg ?: return JSONObject().put("error", "unknown app $app").put("apps", JSONArray(current.toList())).toString()
        val after = (current - list).toSet()
        g.settings.setInboxMuted(after)
        return JSONObject().put("unmuted", list).put("apps", JSONArray(after.toList())).toString()
    }
}

class InboxToTaskTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_to_task",
        "Turns one inbox item into a task, reusing the task already made for it if there is one.",
        schema(listOf("id"), "id" to int("from inbox_list"), "item_id" to int("same as id")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = inboxId(input)
        val g = App.graph(context)
        if (g.db.inbox().byId(id) == null) return noInboxItem(id)
        val taskId = InboxActions(context, g.db).toTask(id) ?: return noInboxItem(id)
        return JSONObject().put("task_id", taskId).put("state", "actioned").toString()
    }
}

class InboxSnoozeTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_snooze",
        "Hides one inbox item until later: it comes back after the given minutes (1 to 10080).",
        schema(listOf("id", "minutes"), "id" to int("from inbox_list"), "item_id" to int("same as id"),
            "minutes" to int("whole minutes from 1 to 10080")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = inboxId(input)
        val raw = input.opt("minutes")
        val minutes = when (raw) {
            is Int -> raw
            is Long -> if (raw in 1..10080) raw.toInt() else null
            else -> null
        }
        if (minutes == null || minutes !in 1..10080) {
            return JSONObject().put("error", "minutes must be an integer from 1 to 10080").toString()
        }
        val g = App.graph(context)
        val item = g.db.inbox().byId(id) ?: return noInboxItem(id)
        InboxActions(context, g.db).snooze(id, minutes)
        return "Snoozed \"${item.title}\" for $minutes minutes."
    }
}

class InboxArchiveTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_archive", "Archives one inbox item: it leaves the waiting list and its snooze is cancelled.",
        schema(listOf("id"), "id" to int("from inbox_list"), "item_id" to int("same as id")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = inboxId(input)
        val g = App.graph(context)
        val item = g.db.inbox().byId(id) ?: return noInboxItem(id)
        InboxActions(context, g.db).archive(id)
        return "Archived ${item.title}."
    }
}

class InboxRestoreTool(private val context: Context) : Tool {
    override val spec = ToolSpec("inbox_restore", "Puts one archived or snoozed inbox item back in the waiting list as new; its snooze alarm is cancelled.",
        schema(listOf("id"), "id" to int("from inbox_list"), "item_id" to int("same as id")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = inboxId(input)
        val g = App.graph(context)
        val item = g.db.inbox().byId(id) ?: return noInboxItem(id)
        InboxActions(context, g.db).restore(id)
        return "Restored ${item.title} to the inbox."
    }
}
