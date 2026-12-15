package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.system.TimeText
import org.json.JSONObject
import java.time.LocalTime

/** The day planner's work window: no Settings row exists for it, so the agent is the only door to it. */
class WorkHoursTool(private val context: Context) : Tool {
    override val spec = ToolSpec("work_hours",
        "See or set the work window the day planner packs into (default 09:00-18:00). With no range it reports the current window.",
        schema(emptyList(), "range" to str("Local time like 09:00-18:00; start must be before end.")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val store = App.graph(context).settings
        val raw = input.optString("range").trim()
        if (raw.isNotEmpty()) {
            val match = RANGE.matchEntire(raw)
                ?: return "Not changed: use a range like 09:00-18:00 with start before end."
            val parts = raw.split("-", limit = 2)
            val start = LocalTime.parse(parts[0])
            val end = LocalTime.parse(parts[1])
            if (!end.isAfter(start)) return "Not changed: use a range like 09:00-18:00 with start before end."
            store.setWorkHours(start, end)
        }
        val (start, end) = store.workHours()
        return "Work hours: ${TimeText.range(start, end)}."
    }

    private companion object {
        val RANGE = Regex("^([01]\\d|2[0-3]):[0-5]\\d-([01]\\d|2[0-3]):[0-5]\\d$")
    }
}
