package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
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
        val muted = g.settings.inboxMuted() + pkg
        g.settings.setInboxMuted(muted)
        return JSONObject().put("muted", pkg).put("apps", JSONArray(muted.toList())).toString()
    }
}
