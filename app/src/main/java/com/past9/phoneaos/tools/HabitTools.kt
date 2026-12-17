package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.system.TimeText
import com.past9.phoneaos.triggers.HabitReminders
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.triggers.Wakes
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private suspend fun habitQuietNotice(context: Context, habit: HabitRow): String? {
    val now = ZonedDateTime.now()
    val state = Wakes.state(context)
    val actual = HabitReminders.nextSlotFor(context, habit, now, state)
    val free = HabitReminders.nextSlotFor(context, habit, now, QuietState.OFF)
    if (free == null || (actual != null && !actual.isAfter(free))) return null
    return if (actual == null) {
        "Quiet hours will skip the next reminder(s); no next slot is available while quiet hours apply."
    } else {
        "Quiet hours will skip the next reminder(s); next at ${actual.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))} (${state.mode.label})."
    }
}

/** The phone keeps the habits; a computer has its own list, so these are lent as `phone`. */
class HabitAddTool(private val context: Context) : Tool {
    override val spec = ToolSpec("habit_add",
        "Adds a habit to the phone's own list. Frequency is daily, weekly (with days_of_week like \"1,3,5\") or times_per_week (with per_week). A window (window_end plus every_min) sets a cadence of reminders; daily_target and unit say how many times the day asks for (8 glasses). 'urgent' (insistent only) lets the reminder pass the app's quiet hours in Let urgent through mode and break Do Not Disturb only with access and the Total silence answer on; in Silence everything mode it waits for the window to end. Use it only when the user would want the phone to interrupt them.",
        schema(listOf("title"), "title" to str("What the habit is"), "frequency" to str("daily, weekly or times_per_week"),
            "days_of_week" to str("ISO days, Monday is 1"), "per_week" to int("How many times a week"),
            "preferred_time" to str("HH:mm"), "intensity" to str("gentle, normal, insistent or none"),
            "urgent" to bool("Pass the app's quiet hours only in Let urgent through mode; an insistent urgent habit can break Do Not Disturb with access and the Total silence answer on"),
            "window_end" to str("HH:mm, the end of a window that starts at preferred_time"),
            "every_min" to int("0 for one reminder, or 15..720 minutes between reminders"),
            "daily_target" to int("1..99, how many times the day asks for"),
            "unit" to str("what is counted, e.g. glasses or pages"),
            "max_per_day" to int("0 or 1..96, the most reminders in a day")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val title = input.optString("title").trim()
        if (title.isBlank()) return JSONObject().put("error", "title is required").toString()
        val frequency = input.optString("frequency").ifBlank { "daily" }
        if (frequency !in setOf("daily", "weekly", "times_per_week")) return JSONObject().put("error", "frequency is daily, weekly or times_per_week").toString()
        val intensity = input.optString("intensity").ifBlank { "normal" }
        if (intensity !in setOf("gentle", "normal", "insistent", "none")) return JSONObject().put("error", "intensity is gentle, normal, insistent or none").toString()
        val time = input.optString("preferred_time").ifBlank { "08:00" }
        val parsed = runCatching { LocalTime.parse(time) }.getOrNull()
            ?: return JSONObject().put("error", "preferred_time is HH:mm").toString()
        val shape = readShape(input, parsed)
        if (shape is Shape.Invalid) return JSONObject().put("error", shape.line).toString()
        val s = (shape as Shape.Ok).value
        val db = App.graph(context).db
        val row = HabitSchedule.normalise(HabitRow(title = title, frequency = frequency,
            daysOfWeek = input.optString("days_of_week").trim(),
            perWeek = input.optInt("per_week").coerceAtLeast(0),
            preferredTime = TimeText.clock(parsed),
            windowEnd = s.windowEnd, everyMin = s.everyMin, dailyTarget = s.target, unit = s.unit, maxPerDay = s.maxPerDay,
            reminderIntensity = intensity, urgent = input.optBoolean("urgent"), createdAt = System.currentTimeMillis()))
        if (!row.isWeeklyRinging()) return JSONObject().put("error", WEEKLY_NEEDS_DAY).toString()
        if (row.windowEnd.isNotEmpty() && row.everyMin == 0) return JSONObject().put("error", "every_min is needed with a window").toString()
        val id = db.habits().insert(row)
        HabitReminders.syncAll(context, force = true)
        val saved = row.copy(id = id)
        val out = JSONObject().put("id", id).put("title", title).put("frequency", frequency)
            .put("preferred_time", row.preferredTime).put("window_end", row.windowEnd)
            .put("every_min", row.everyMin).put("daily_target", row.dailyTarget).put("unit", row.unit)
            .put("urgent", row.urgent)
        habitQuietNotice(context, saved)?.let { out.put("quiet_notice", it) }
        return out.toString()
    }
}

class HabitListTool(private val context: Context) : Tool {
    override val spec = ToolSpec("habit_list",
        "Lists the phone's own active habits, at most 50, with their window, cadence, target, unit and reminder intensity.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val rows = App.graph(context).db.habits().all().filter { it.active }.take(50)
        val items = JSONArray()
        rows.forEach { h ->
            items.put(JSONObject().put("id", h.id).put("title", h.title).put("frequency", h.frequency)
                .put("days_of_week", h.daysOfWeek).put("per_week", h.perWeek)
                .put("preferred_time", h.preferredTime).put("intensity", h.reminderIntensity)
                .put("urgent", h.urgent)
                .put("window_end", h.windowEnd).put("every_min", h.everyMin).put("daily_target", h.dailyTarget)
                .put("unit", h.unit).put("max_per_day", h.maxPerDay))
        }
        return JSONObject().put("items", items).toString()
    }
}

class HabitCheckinTool(private val context: Context) : Tool {
    override val spec = ToolSpec("habit_checkin",
        "Records a habit check-in on the phone. A habit is only ever marked done when the user says they did it.",
        schema(listOf("habit_id"), "habit_id" to int("Habit id"), "state" to str("done, partial, paused or not_applicable"),
            "date" to str("YYYY-MM-DD, today when absent")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val habitId = input.optLong("habit_id", -1)
        val habit = App.graph(context).db.habits().habit(habitId)
            ?: return JSONObject().put("error", "no such habit").toString()
        val state = input.optString("state").ifBlank { "done" }
        if (state !in setOf("done", "partial", "paused", "not_applicable")) return JSONObject().put("error", "state is done, partial, paused or not_applicable").toString()
        val date = input.optString("date").ifBlank { LocalDate.now().toString() }
        val day = runCatching { LocalDate.parse(date) }.getOrNull()
            ?: return JSONObject().put("error", "date is YYYY-MM-DD").toString()
        App.graph(context).db.habits().upsertCheckin(HabitCheckinRow(habitId = habit.id, date = day.toString(), state = state, at = System.currentTimeMillis()))
        HabitReminders.syncAll(context, force = true)
        return JSONObject().put("ok", true).put("habit_id", habit.id).put("date", day.toString()).put("state", state).toString()
    }
}

class HabitUpdateTool(private val context: Context) : Tool {
    override val spec = ToolSpec("habit_update",
        "Changes a habit on the phone: title, frequency, window, cadence, target, unit, cap or reminder intensity. 'urgent' (insistent only) lets the reminder pass the app's quiet hours in Let urgent through mode and break Do Not Disturb only with access and the Total silence answer on; in Silence everything mode it waits for the window to end.",
        schema(listOf("habit_id"), "habit_id" to int("Habit id"), "title" to str("New title"),
            "frequency" to str("daily, weekly or times_per_week"), "days_of_week" to str("ISO days, Monday is 1"),
            "per_week" to int("How many times a week"), "preferred_time" to str("HH:mm"),
            "window_end" to str("HH:mm, or empty to remove the window"),
            "every_min" to int("0 for one reminder, or 15..720 minutes between reminders"),
            "daily_target" to int("1..99, how many times the day asks for"),
            "unit" to str("what is counted, e.g. glasses or pages"),
            "max_per_day" to int("0 or 1..96, the most reminders in a day"),
            "intensity" to str("gentle, normal, insistent or none"),
            "urgent" to bool("Pass the app's quiet hours only in Let urgent through mode; an insistent urgent habit can break Do Not Disturb with access and the Total silence answer on")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = App.graph(context).db
        val habit = db.habits().habit(input.optLong("habit_id", -1))
            ?: return JSONObject().put("error", "no such habit").toString()
        var row = habit
        if (input.has("title")) {
            val title = input.optString("title").trim()
            if (title.isBlank()) return JSONObject().put("error", "title cannot be blank").toString()
            row = row.copy(title = title)
        }
        if (input.has("frequency")) {
            val frequency = input.optString("frequency")
            if (frequency !in setOf("daily", "weekly", "times_per_week")) return JSONObject().put("error", "frequency is daily, weekly or times_per_week").toString()
            row = row.copy(frequency = frequency)
        }
        if (input.has("days_of_week")) row = row.copy(daysOfWeek = input.optString("days_of_week").trim())
        if (input.has("per_week")) row = row.copy(perWeek = input.optInt("per_week").coerceAtLeast(0))
        if (input.has("preferred_time")) {
            val parsed = runCatching { LocalTime.parse(input.optString("preferred_time")) }.getOrNull()
                ?: return JSONObject().put("error", "preferred_time is HH:mm").toString()
            row = row.copy(preferredTime = TimeText.clock(parsed))
        }
        if (input.has("intensity")) {
            val intensity = input.optString("intensity")
            if (intensity !in setOf("gentle", "normal", "insistent", "none")) return JSONObject().put("error", "intensity is gentle, normal, insistent or none").toString()
            row = row.copy(reminderIntensity = intensity)
        }
        if (input.has("window_end")) {
            val raw = input.optString("window_end").trim()
            if (raw.isNotEmpty()) {
                val end = runCatching { LocalTime.parse(raw) }.getOrNull()
                    ?: return JSONObject().put("error", "window_end is HH:mm").toString()
                row = row.copy(windowEnd = TimeText.clock(end))
            } else row = row.copy(windowEnd = "")
        }
        if (input.has("every_min")) {
            val every = input.optInt("every_min")
            if (every != 0 && every !in 15..720) return JSONObject().put("error", "every_min is 0 or 15..720").toString()
            row = row.copy(everyMin = every)
        }
        if (input.has("daily_target")) {
            val target = input.optInt("daily_target")
            if (target !in 1..99) return JSONObject().put("error", "daily_target is 1..99").toString()
            row = row.copy(dailyTarget = target)
        }
        if (input.has("unit")) row = row.copy(unit = input.optString("unit").trim().take(12))
        if (input.has("urgent")) row = row.copy(urgent = input.optBoolean("urgent"))
        if (input.has("max_per_day")) {
            val max = input.optInt("max_per_day")
            if (max !in 0..96) return JSONObject().put("error", "max_per_day is 0..96").toString()
            row = row.copy(maxPerDay = max)
        }
        if (!row.isWeeklyRinging()) return JSONObject().put("error", WEEKLY_NEEDS_DAY).toString()
        val start = runCatching { LocalTime.parse(row.preferredTime) }.getOrDefault(LocalTime.of(8, 0))
        val end = runCatching { LocalTime.parse(row.windowEnd) }.getOrNull()
        if (row.everyMin > 0 && (end == null || !end.isAfter(start))) return JSONObject().put("error", "window_end must be after preferred_time").toString()
        row = HabitSchedule.normalise(row)
        db.habits().update(row)
        HabitReminders.syncAll(context, force = true)
        val out = JSONObject().put("id", row.id).put("title", row.title).put("frequency", row.frequency)
            .put("preferred_time", row.preferredTime).put("intensity", row.reminderIntensity)
            .put("urgent", row.urgent)
            .put("window_end", row.windowEnd).put("every_min", row.everyMin).put("daily_target", row.dailyTarget)
        habitQuietNotice(context, row)?.let { out.put("quiet_notice", it) }
        return out.toString()
    }
}

class HabitArchiveTool(private val context: Context) : Tool {
    override val spec = ToolSpec("habit_archive",
        "Archives a habit on the phone, keeping its history and clearing its alarm.",
        schema(listOf("habit_id"), "habit_id" to int("Habit id")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = App.graph(context).db
        val habit = db.habits().habit(input.optLong("habit_id", -1))
            ?: return JSONObject().put("error", "no such habit").toString()
        db.habits().archive(habit.id, System.currentTimeMillis())
        HabitReminders.syncAll(context, force = true)
        return JSONObject().put("archived", true).put("habit_id", habit.id).toString()
    }
}

/** A habit's window, cadence and target, already validated for the tool boundary. */
private const val WEEKLY_NEEDS_DAY = "A weekly habit needs days_of_week, e.g. \"1,3,5\": without one it never rings."

/** A weekly habit with no day never applies, so the phone would save a habit that cannot ring. */
private fun HabitRow.isWeeklyRinging(): Boolean = frequency != "weekly" || HabitSchedule.daysOfWeek(daysOfWeek).isNotEmpty()

private data class ShapeValues(val windowEnd: String, val everyMin: Int, val target: Int, val unit: String, val maxPerDay: Int)

private sealed interface Shape {
    data class Ok(val value: ShapeValues) : Shape
    data class Invalid(val line: String) : Shape
}

/** E3/B0: a window needs a real end after its start; an interval is 15..720; the target and cap stay bounded. */
private fun readShape(input: JSONObject, start: LocalTime): Shape {
    val raw = input.optString("window_end").trim()
    var end: LocalTime? = null
    if (raw.isNotEmpty()) {
        end = runCatching { LocalTime.parse(raw) }.getOrNull()
            ?: return Shape.Invalid("window_end is HH:mm")
        if (!end.isAfter(start)) return Shape.Invalid("window_end must be after preferred_time")
    }
    val every = input.optInt("every_min", 0)
    if (every != 0 && every !in 15..720) return Shape.Invalid("every_min is 0 or 15..720")
    if (every > 0 && end == null) return Shape.Invalid("window_end is needed with every_min")
    if (end != null && every == 0) return Shape.Invalid("every_min is needed with window_end")
    val target = input.optInt("daily_target", 1)
    if (target !in 1..99) return Shape.Invalid("daily_target is 1..99")
    val max = input.optInt("max_per_day", 0)
    if (max !in 0..96) return Shape.Invalid("max_per_day is 0..96")
    return Shape.Ok(ShapeValues(end?.let { TimeText.clock(it) }.orEmpty(), every, target, input.optString("unit").trim().take(12), max))
}
