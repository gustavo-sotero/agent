package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.focus.FocusPlan
import com.past9.phoneaos.triggers.ExtendOutcome
import com.past9.phoneaos.triggers.FocusActions
import com.past9.phoneaos.triggers.FocusAlarms
import org.json.JSONArray
import org.json.JSONObject

/** Starts a focus block on the phone; the end alarm and the check-in are FocusAlarms' job. */
class FocusStartTool(private val context: Context) : Tool {
    override val spec = ToolSpec("focus_start",
        "Start a focus session on the phone: one block, no break. Starting on a task marks that task as being done.",
        schema(listOf("label", "minutes"),
            "label" to str("What the block is for"),
            "minutes" to int("The block size, 5 to 120 minutes"),
            "task_id" to int("The task this block works on, when there is one")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = App.graph(context).db
        FocusAlarms.current(context)?.let {
            return JSONObject().put("error", "A session is already running.").toString()
        }
        val label = input.optString("label").trim()
        if (label.isBlank()) return JSONObject().put("error", "label is required").toString()
        val minutes = FocusPlan.clamp(input.optInt("minutes", 25))
        val taskId = if (input.has("task_id")) input.optLong("task_id") else null
        val id = FocusAlarms.start(context, minutes, label, taskId)
        val row = db.focus().session(id)
        return JSONObject()
            .put("id", id)
            .put("label", row?.label ?: label)
            .put("planned_min", row?.plannedMin ?: minutes)
            .put("ends_at", row?.let { com.past9.phoneaos.focus.FocusPlan.endAt(it) } ?: (System.currentTimeMillis() + minutes * 60_000L))
            .toString()
    }
}

/** +5 minutes on the running block; at 120 it says so instead of silently doing nothing (H3). */
class FocusExtendTool(private val context: Context) : Tool {
    override val spec = ToolSpec("focus_extend",
        "Add 5 minutes to the phone's focus session. 120 minutes is the ceiling: at 120 the block cannot grow and the tool says so.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = App.graph(context).db
        return when (FocusActions(context).extend()) {
            ExtendOutcome.Extended -> {
                val row = FocusAlarms.current(context)
                JSONObject().put("ok", true)
                    .put("planned_min", row?.plannedMin ?: 0)
                    .put("ends_at", row?.let { FocusPlan.endAt(it) } ?: JSONObject.NULL)
                    .toString()
            }
            ExtendOutcome.AtCeiling -> JSONObject()
                .put("error", "${FocusPlan.MAX_MINUTES} minutes is the longest block.")
                .put("at_ceiling", true)
                .toString()
            ExtendOutcome.NoSession -> JSONObject().put("error", "No focus session is running.").toString()
        }
    }
}

/** What the phone's focus timer is doing right now, from the row alone. */
class FocusStatusTool(private val context: Context) : Tool {
    override val spec = ToolSpec("focus_status",
        "Read the phone's focus session: idle, or the label, state and minutes left.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = App.graph(context).db
        val row = FocusAlarms.current(context) ?: return JSONObject().put("state", "idle").toString()
        val now = System.currentTimeMillis()
        val state = FocusPlan.state(row, now)
        return JSONObject()
            .put("state", row.state)
            .put("id", row.id)
            .put("label", row.label)
            .put("planned_min", row.plannedMin)
            .put("elapsed_min", state.elapsedMin)
            .put("remaining_min", (state.remainingMs / 60_000L).toInt())
            .put("task_id", row.taskId ?: JSONObject.NULL)
            .toString()
    }
}

/** Stops the running block with an outcome, or abandons it when no outcome is given. */
class FocusStopTool(private val context: Context) : Tool {
    override val spec = ToolSpec("focus_stop",
        "Stop the phone's focus session. With an outcome the block is done; without one it is abandoned.",
        schema(emptyList(),
            "outcome" to JSONObject().put("type", "string").put("description", "How the block went")
                .put("enum", JSONArray(listOf("advanced", "stuck", "partial"))),
            "note" to str("One line worth keeping with the session")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val outcome = input.optString("outcome").trim().lowercase()
        if (outcome.isNotEmpty() && outcome !in listOf("advanced", "stuck", "partial")) {
            return JSONObject().put("error", "outcome is advanced, stuck or partial.").toString()
        }
        val note = input.optString("note").trim()
        val stopped = FocusActions(context).stop(outcome.ifEmpty { null }, note)
        if (!stopped) return JSONObject().put("error", "No focus session is running.").toString()
        return JSONObject().put("ok", true).put("outcome", outcome.ifEmpty { "abandoned" }).toString()
    }
}
