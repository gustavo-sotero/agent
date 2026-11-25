package com.past9.phoneaos.tools

import android.content.Context
import androidx.room.withTransaction
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.DayPlanRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.DayPlan
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.triggers.Calendar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

/**
 * The planner the model and the card both use: propose never writes, apply writes every block and the
 * day's row in one transaction, and applying the same day twice replaces it instead of piling up (B14).
 */
class PlanTools(private val context: Context, val db: AppDb) {
    val planDay = PlanDayTool(this)
    val planApply = PlanApplyTool(this)
    val planShow = PlanShowTool(this)

    suspend fun proposal(date: LocalDate = LocalDate.now()): Proposal {
        val now = System.currentTimeMillis()
        val events = runCatching { Calendar.events(context, now) }.getOrElse { emptyList() }
        val settings = App.graph(context).settings
        val (start, end) = settings.workHours()
        return DayPlan.propose(
            tasks = db.tasks().allTasks(),
            events = events,
            day = date,
            workStart = start,
            workEnd = end,
            bufferMin = settings.planBufferMin(),
            defaultTaskMin = settings.defaultTaskMin(),
            zone = ZoneId.systemDefault(),
            now = if (date == LocalDate.now()) now else 0L,
        )
    }

    suspend fun apply(proposal: Proposal, date: String) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            val previous = db.plans().plan(date)?.let { decode(it.json) }.orEmpty()
            val kept = proposal.blocks.mapNotNull { it.taskId }.toSet()
            for (block in proposal.blocks) {
                val id = block.taskId ?: continue
                db.tasks().task(id)?.let { db.tasks().updateTask(it.copy(scheduledAt = block.start, updatedAt = now)) }
            }
            for (old in previous) {
                val id = old.taskId ?: continue
                if (id in kept) continue
                db.tasks().task(id)?.let { db.tasks().updateTask(it.copy(scheduledAt = null, updatedAt = now)) }
            }
            db.plans().put(DayPlanRow(date = date, json = encode(proposal.blocks), version = 1, createdAt = now))
        }
    }

    companion object {
        private val iso: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME

        fun encode(blocks: List<Block>): String {
            val out = JSONArray()
            for (b in blocks) {
                out.put(JSONObject().put("task_id", b.taskId ?: JSONObject.NULL).put("title", b.title).put("start", b.start).put("end", b.end))
            }
            return out.toString()
        }

        fun decode(json: String): List<Block> = runCatching {
            val array = JSONArray(json)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                Block(
                    taskId = if (o.isNull("task_id")) null else o.optLong("task_id"),
                    title = o.optString("title"),
                    start = o.getLong("start"),
                    end = o.getLong("end"),
                )
            }
        }.getOrElse { emptyList() }

        fun json(proposal: Proposal, date: String): JSONObject {
            val blocks = JSONArray()
            for (b in proposal.blocks) {
                blocks.put(JSONObject().put("task_id", b.taskId ?: JSONObject.NULL).put("title", b.title)
                    .put("start", b.start).put("end", b.end).put("at", iso.format(Instant.ofEpochMilli(b.start).atZone(ZoneId.systemDefault()))))
            }
            val nao = JSONArray()
            for (n in proposal.naoCabe) {
                nao.put(JSONObject().put("task_id", n.task.id).put("title", n.task.title)
                    .put("needed_min", n.neededMin).put("window_min", n.windowMin))
            }
            return JSONObject().put("date", date).put("blocks", blocks).put("nao_cabe", nao)
        }

        fun appliedJson(row: DayPlanRow): JSONObject {
            val blocks = JSONArray()
            for (b in decode(row.json)) {
                blocks.put(JSONObject().put("task_id", b.taskId ?: JSONObject.NULL).put("title", b.title).put("start", b.start).put("end", b.end))
            }
            return JSONObject().put("date", row.date).put("version", row.version).put("blocks", blocks)
        }

        fun dateOf(input: JSONObject): String = input.optString("date").ifBlank { LocalDate.now().toString() }
    }

    private fun error(message: String) = JSONObject().put("error", message).toString()
}

class PlanDayTool(private val tools: PlanTools) : Tool {
    override val spec = ToolSpec("plan_day",
        "Propose today's work blocks around the calendar, inside the work window and with a buffer between blocks. Returns the proposal, writes nothing; the user applies it.",
        schema(emptyList(), "date" to str("YYYY-MM-DD; today when left out")),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val date = runCatching { LocalDate.parse(PlanTools.dateOf(input)) }.getOrElse { LocalDate.now() }
        return PlanTools.json(tools.proposal(date), date.toString()).toString()
    }
}

class PlanApplyTool(private val tools: PlanTools) : Tool {
    override val spec = ToolSpec("plan_apply",
        "Write today's plan: schedule each block's task and store the day. Applying the same day again replaces the previous plan.",
        schema(emptyList(), "date" to str("YYYY-MM-DD; today when left out")),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val date = runCatching { LocalDate.parse(PlanTools.dateOf(input)) }.getOrElse { LocalDate.now() }
        val proposal = tools.proposal(date)
        tools.apply(proposal, date.toString())
        return PlanTools.json(proposal, date.toString()).toString()
    }
}

class PlanShowTool(private val tools: PlanTools) : Tool {
    override val spec = ToolSpec("plan_show",
        "Read the plan already applied to a day. Empty when the user has not applied one.",
        schema(emptyList(), "date" to str("YYYY-MM-DD; today when left out")),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val date = PlanTools.dateOf(input)
        val row = tools.db.plans().plan(date) ?: return JSONObject().put("empty", true).put("date", date).toString()
        return PlanTools.appliedJson(row).toString()
    }
}
