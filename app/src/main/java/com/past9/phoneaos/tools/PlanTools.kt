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
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.plan.Block
import com.past9.phoneaos.plan.DayPlan
import com.past9.phoneaos.plan.PlanInvalid
import com.past9.phoneaos.plan.PlanPreview
import com.past9.phoneaos.plan.PlanReceipt
import com.past9.phoneaos.plan.PlanSignals
import com.past9.phoneaos.plan.PlanUndoLog
import com.past9.phoneaos.plan.PlanUndoResult
import com.past9.phoneaos.plan.Proposal
import com.past9.phoneaos.triggers.Calendar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The planner the model and the card both use: propose never writes; preview names what an apply
 * would do; apply validates and writes every listed block and the day's row in one transaction; and
 * the undo restores only the rows the apply itself wrote and nothing moved since (D1, H1).
 *
 * Applying the same day twice replaces the plan record instead of piling up (B14), and it never
 * clears a scheduled time it does not own: the old pre-day sweep is gone.
 */
class PlanTools(private val context: Context, val db: AppDb) {
    val planDay = PlanDayTool(this)
    val planApply = PlanApplyTool(this)
    val planShow = PlanShowTool(this)

    /** [anchoredAt] keeps a comparison stable: the replanner re-plans from the plan's own first block, not from the clock. */
    suspend fun proposal(date: LocalDate = LocalDate.now(), anchoredAt: Long? = null): Proposal = compute(date, anchoredAt).first

    /** Everything the preview card says, computed from the same run that produces the blocks. */
    suspend fun preview(date: LocalDate = LocalDate.now(), anchoredAt: Long? = null, useCalendar: Boolean = true): PlanPreview {
        val (proposal, calendarRead) = compute(date, anchoredAt, useCalendar)
        val settings = App.graph(context).settings
        val (start, end) = settings.workHours()
        val tasks = db.tasks().allTasks()
        val planned = proposal.blocks.mapNotNull { it.taskId }.toSet()
        val current = db.plans().plan(date.toString())?.let { decode(it.json) }.orEmpty()
        // Only rows the day's own plan still holds count as a stale clear; a manual schedule is never touched.
        val stale = current.mapNotNull { old ->
            val id = old.taskId ?: return@mapNotNull null
            if (id in planned) return@mapNotNull null
            val row = tasks.firstOrNull { it.id == id } ?: return@mapNotNull null
            if (row.scheduledAt != old.start) return@mapNotNull null
            row.title to old.start
        }
        return PlanPreview(
            date = date.toString(),
            blocks = proposal.blocks,
            notFit = proposal.naoCabe,
            workStart = start,
            workEnd = end,
            bufferMin = settings.planBufferMin(),
            excluded = tasks.filter { it.status == "done" || it.status == "blocked" }.map { it.title },
            staleClears = stale,
            calendarRead = calendarRead,
        )
    }

    private suspend fun compute(date: LocalDate, anchoredAt: Long?, useCalendar: Boolean = true): Pair<Proposal, Boolean> {
        val now = anchoredAt ?: System.currentTimeMillis()
        var calendarRead = useCalendar
        // A calendar provider query blocks: keep it off the main thread, where "Plan my day" opens.
        val events = if (!useCalendar) emptyList() else withContext(Dispatchers.IO) {
            runCatching { Calendar.events(context, now) }
                .onFailure { calendarRead = false }
                .getOrElse { emptyList() }
        }
        val settings = App.graph(context).settings
        val (start, end) = settings.workHours()
        val proposal = DayPlan.propose(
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
        return proposal to calendarRead
    }

    /**
     * Write exactly the proposal's blocks, in one transaction, and return what changed.
     *
     * A malformed proposal is refused whole ([PlanInvalid]); a task that moved on between the preview
     * and the tap (done, blocked, deleted) is skipped and named in [PlanReceipt.conflicts] so the rest
     * still lands. A block is only accepted inside the day's work window.
     */
    suspend fun apply(proposal: Proposal, date: String): PlanReceipt {
        val day = runCatching { LocalDate.parse(date) }.getOrElse { throw PlanInvalid("date must be YYYY-MM-DD") }
        if (proposal.blocks.isEmpty()) throw PlanInvalid(EMPTY_PROPOSAL)
        validate(proposal.blocks, day)
        val now = System.currentTimeMillis()
        lateinit var receipt: PlanReceipt
        db.withTransaction {
            val previousRow = db.plans().plan(date)
            val previous = previousRow?.let { decode(it.json) }.orEmpty()
            val written = LinkedHashMap<Long, Pair<TaskRow, TaskRow>>()
            val conflicts = mutableListOf<String>()
            var scheduled = 0
            var skipped = 0
            for (block in proposal.blocks) {
                val id = block.taskId ?: continue
                val row = db.tasks().task(id)
                if (row == null || row.status == "done" || row.status == "blocked") {
                    skipped++
                    conflicts += row?.title ?: block.title
                    continue
                }
                val after = row.copy(scheduledAt = block.start, updatedAt = now)
                written[id] = (written[id]?.first ?: row) to after
                db.tasks().updateTask(after)
                scheduled++
            }
            // The day's previous plan releases only the rows it still holds; a row moved by hand keeps its time.
            var cleared = 0
            for (old in previous) {
                val id = old.taskId ?: continue
                if (id in written) continue
                val row = db.tasks().task(id) ?: continue
                if (row.scheduledAt != old.start) continue
                val after = row.copy(scheduledAt = null, updatedAt = now)
                written[id] = row to after
                db.tasks().updateTask(after)
                cleared++
            }
            val version = previousRow?.version ?: 1
            db.plans().put(DayPlanRow(date = date, json = encode(proposal.blocks), version = version, createdAt = now))
            receipt = PlanReceipt(date, version, scheduled, cleared, skipped, conflicts)
            PlanUndoLog.record(PlanUndoLog.Snapshot(date, previousRow, written.values.toList()))
        }
        // Whoever applied it — the sheet, the notice or the watcher — Home has to re-read the timeline.
        PlanSignals.bump()
        return receipt
    }

    /**
     * Put back the rows the last apply wrote, and only while each one still holds exactly what that
     * apply left. A row somebody moved in the meantime is left alone and counted as a conflict.
     */
    suspend fun undo(): PlanUndoResult {
        val snapshot = PlanUndoLog.peek() ?: return PlanUndoResult(0, 0, found = false)
        var restored = 0
        var conflicts = 0
        db.withTransaction {
            for ((before, after) in snapshot.rows) {
                val current = db.tasks().task(before.id) ?: continue
                if (current != after) {
                    conflicts++
                    continue
                }
                db.tasks().updateTask(before)
                restored++
            }
            val plan = snapshot.plan
            if (plan == null) db.plans().deleteFor(snapshot.date) else db.plans().put(plan)
        }
        PlanUndoLog.clear()
        PlanSignals.bump()
        return PlanUndoResult(restored, conflicts, found = true)
    }

    /** Every block must be a real task, once, inside the day's work window. */
    private fun validate(blocks: List<Block>, day: LocalDate) {
        val settings = App.graph(context).settings
        val (start, end) = settings.workHours()
        val zone = ZoneId.systemDefault()
        val from = day.atTime(start).atZone(zone).toInstant().toEpochMilli()
        val to = day.atTime(end).atZone(zone).toInstant().toEpochMilli()
        val seen = mutableSetOf<Long>()
        for (block in blocks) {
            if (block.taskId == null) throw PlanInvalid(NO_TASK)
            if (!seen.add(block.taskId)) throw PlanInvalid(DUPLICATE)
            if (block.end <= block.start) throw PlanInvalid(END_BEFORE_START)
            if (block.start < from || block.end > to) throw PlanInvalid(OUTSIDE_DAY)
        }
    }

    companion object {
        const val EMPTY_PROPOSAL = "There is nothing to plan for this day."
        const val NO_TASK = "A block must belong to a task."
        const val DUPLICATE = "A task appears twice in the plan."
        const val END_BEFORE_START = "A block must end after it starts."
        const val OUTSIDE_DAY = "A block must fall inside the work hours of that day."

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

        fun receiptJson(receipt: PlanReceipt): JSONObject = JSONObject()
            .put("date", receipt.date)
            .put("version", receipt.version)
            .put("scheduled", receipt.scheduled)
            .put("cleared", receipt.cleared)
            .put("skipped", receipt.skipped)
            .put("conflicts", JSONArray(receipt.conflicts))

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
        "Write today's plan: schedule each block's task and store the day. Pass the blocks from plan_day to apply exactly those; without them a fresh proposal is applied. An empty proposal is refused, a task that moved on is skipped and reported, and applying the same day again replaces the previous plan. Returns a receipt of what was scheduled, cleared and skipped.",
        schema(emptyList(),
            "date" to str("YYYY-MM-DD; today when left out"),
            "blocks" to JSONObject().put("type", "array").put("description", "The proposal's blocks, as plan_day returned them")),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val date = runCatching { LocalDate.parse(PlanTools.dateOf(input)) }.getOrElse { LocalDate.now() }
        val supplied = input.optJSONArray("blocks")
        val proposal = if (supplied != null) Proposal(PlanTools.decode(supplied.toString()), emptyList()) else tools.proposal(date)
        return try {
            val receipt = tools.apply(proposal, date.toString())
            PlanTools.receiptJson(receipt).put("blocks", PlanTools.json(proposal, date.toString()).getJSONArray("blocks")).toString()
        } catch (e: PlanInvalid) {
            JSONObject().put("error", e.message).toString()
        }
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
