package com.past9.phoneaos.plan

import com.past9.phoneaos.data.TaskRow
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime

/**
 * Lossless JSON codec for a [PlanPreview], used by the plan sheet's Saver so a rotation keeps the
 * proposal the person was looking at. Every [TaskRow] field and every preview field is written;
 * unknown or missing required fields return null (the sheet then restores as Closed).
 */
object PlanPreviewCodec {
    private const val VERSION = 1

    fun encode(preview: PlanPreview): String = JSONObject()
        .put("v", VERSION)
        .put("date", preview.date)
        .put("blocks", JSONArray().apply {
            preview.blocks.forEach { b ->
                put(JSONObject()
                    .put("taskId", b.taskId ?: JSONObject.NULL)
                    .put("title", b.title)
                    .put("start", b.start)
                    .put("end", b.end))
            }
        })
        .put("notFit", JSONArray().apply {
            preview.notFit.forEach { n ->
                put(JSONObject()
                    .put("task", encodeTask(n.task))
                    .put("neededMin", n.neededMin)
                    .put("windowMin", n.windowMin))
            }
        })
        .put("workStart", preview.workStart.toString())
        .put("workEnd", preview.workEnd.toString())
        .put("bufferMin", preview.bufferMin)
        .put("excluded", JSONArray(preview.excluded))
        .put("staleClears", JSONArray().apply {
            preview.staleClears.forEach { (title, at) -> put(JSONArray().put(title).put(at)) }
        })
        .put("calendarRead", preview.calendarRead)
        .toString()

    fun decode(raw: String?): PlanPreview? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val o = JSONObject(raw)
            require(o.optInt("v", -1) == VERSION)
            require(o.has("date") && o.has("blocks") && o.has("notFit") && o.has("workStart") && o.has("workEnd"))
            val blocks = o.getJSONArray("blocks").let { a ->
                (0 until a.length()).map { i ->
                    val b = a.getJSONObject(i)
                    Block(
                        taskId = if (b.isNull("taskId")) null else b.getLong("taskId"),
                        title = b.getString("title"),
                        start = b.getLong("start"),
                        end = b.getLong("end"),
                    )
                }
            }
            val notFit = o.getJSONArray("notFit").let { a ->
                (0 until a.length()).map { i ->
                    val n = a.getJSONObject(i)
                    NotFit(
                        task = decodeTask(n.getJSONObject("task")),
                        neededMin = n.getInt("neededMin"),
                        windowMin = n.getInt("windowMin"),
                    )
                }
            }
            val excluded = o.getJSONArray("excluded").let { a -> (0 until a.length()).map { a.getString(it) } }
            val stale = o.optJSONArray("staleClears")?.let { a ->
                (0 until a.length()).map { i ->
                    val pair = a.getJSONArray(i)
                    pair.getString(0) to pair.getLong(1)
                }
            }.orEmpty()
            PlanPreview(
                date = o.getString("date"),
                blocks = blocks,
                notFit = notFit,
                workStart = LocalTime.parse(o.getString("workStart")),
                workEnd = LocalTime.parse(o.getString("workEnd")),
                bufferMin = o.getInt("bufferMin"),
                excluded = excluded,
                staleClears = stale,
                calendarRead = o.optBoolean("calendarRead", true),
            )
        }.getOrNull()
    }

    private fun encodeTask(t: TaskRow): JSONObject = JSONObject()
        .put("id", t.id)
        .put("goalId", t.goalId ?: JSONObject.NULL)
        .put("title", t.title)
        .put("notes", t.notes)
        .put("status", t.status)
        .put("dueAt", t.dueAt ?: JSONObject.NULL)
        .put("owner", t.owner)
        .put("blocker", t.blocker)
        .put("createdAt", t.createdAt)
        .put("updatedAt", t.updatedAt)
        .put("urgent", t.urgent)
        .put("reminder", t.reminder)
        .put("reminderSound", t.reminderSound ?: JSONObject.NULL)
        .put("reminderRepeatMin", t.reminderRepeatMin ?: JSONObject.NULL)
        .put("reminderMaxTries", t.reminderMaxTries ?: JSONObject.NULL)
        .put("reminderRingMs", t.reminderRingMs)
        .put("estimateMin", t.estimateMin ?: JSONObject.NULL)
        .put("difficulty", t.difficulty ?: JSONObject.NULL)
        .put("prereq", t.prereq)
        .put("order", t.order)
        .put("priority", t.priority)
        .put("scheduledAt", t.scheduledAt ?: JSONObject.NULL)
        .put("repeatRule", t.repeatRule)
        .put("seriesId", t.seriesId)
        .put("source", t.source)
        .put("sourceRef", t.sourceRef)

    private fun decodeTask(t: JSONObject): TaskRow = TaskRow(
        id = t.getLong("id"),
        goalId = if (t.isNull("goalId")) null else t.getLong("goalId"),
        title = t.getString("title"),
        notes = t.getString("notes"),
        status = t.getString("status"),
        dueAt = if (t.isNull("dueAt")) null else t.getLong("dueAt"),
        owner = t.getString("owner"),
        blocker = t.getString("blocker"),
        createdAt = t.getLong("createdAt"),
        updatedAt = t.getLong("updatedAt"),
        urgent = t.getBoolean("urgent"),
        reminder = t.getString("reminder"),
        reminderSound = if (t.isNull("reminderSound")) null else t.getString("reminderSound"),
        reminderRepeatMin = if (t.isNull("reminderRepeatMin")) null else t.getInt("reminderRepeatMin"),
        reminderMaxTries = if (t.isNull("reminderMaxTries")) null else t.getInt("reminderMaxTries"),
        reminderRingMs = t.getInt("reminderRingMs"),
        estimateMin = if (t.isNull("estimateMin")) null else t.getInt("estimateMin"),
        difficulty = if (t.isNull("difficulty")) null else t.getString("difficulty"),
        prereq = t.getString("prereq"),
        order = t.getInt("order"),
        priority = t.getString("priority"),
        scheduledAt = if (t.isNull("scheduledAt")) null else t.getLong("scheduledAt"),
        repeatRule = t.getString("repeatRule"),
        seriesId = t.getString("seriesId"),
        source = t.getString("source"),
        sourceRef = t.getString("sourceRef"),
    )
}
