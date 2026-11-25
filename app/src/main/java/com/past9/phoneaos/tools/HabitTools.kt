package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.triggers.HabitReminders
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/** The phone keeps the habits; a computer has its own list, so these are lent as `phone`. */
class HabitAddTool(private val context: Context) : Tool {
    override val spec = ToolSpec("habit_add",
        "Adds a habit to the phone's own list. Frequency is daily, weekly (with days_of_week like \"1,3,5\") or times_per_week (with per_week).",
        schema(listOf("title"), "title" to str("What the habit is"), "frequency" to str("daily, weekly or times_per_week"),
            "days_of_week" to str("ISO days, Monday is 1"), "per_week" to int("How many times a week"),
            "preferred_time" to str("HH:mm"), "intensity" to str("gentle, normal, insistent or none")))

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
        val db = App.graph(context).db
        val id = db.habits().insert(HabitRow(title = title, frequency = frequency,
            daysOfWeek = input.optString("days_of_week").trim(),
            perWeek = input.optInt("per_week").coerceAtLeast(0),
            preferredTime = "%02d:%02d".format(parsed.hour, parsed.minute),
            reminderIntensity = intensity, createdAt = System.currentTimeMillis()))
        HabitReminders.syncAll(context, force = true)
        return JSONObject().put("id", id).put("title", title).put("frequency", frequency)
            .put("preferred_time", "%02d:%02d".format(parsed.hour, parsed.minute)).toString()
    }
}

class HabitListTool(private val context: Context) : Tool {
    override val spec = ToolSpec("habit_list",
        "Lists the phone's own active habits, at most 50, with their schedule and reminder intensity.",
        schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val rows = App.graph(context).db.habits().all().filter { it.active }.take(50)
        val items = JSONArray()
        rows.forEach { h ->
            items.put(JSONObject().put("id", h.id).put("title", h.title).put("frequency", h.frequency)
                .put("days_of_week", h.daysOfWeek).put("per_week", h.perWeek)
                .put("preferred_time", h.preferredTime).put("intensity", h.reminderIntensity))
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
        "Changes a habit on the phone: title, schedule or reminder intensity.",
        schema(listOf("habit_id"), "habit_id" to int("Habit id"), "title" to str("New title"),
            "frequency" to str("daily, weekly or times_per_week"), "days_of_week" to str("ISO days, Monday is 1"),
            "per_week" to int("How many times a week"), "preferred_time" to str("HH:mm"),
            "intensity" to str("gentle, normal, insistent or none")))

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
            row = row.copy(preferredTime = "%02d:%02d".format(parsed.hour, parsed.minute))
        }
        if (input.has("intensity")) {
            val intensity = input.optString("intensity")
            if (intensity !in setOf("gentle", "normal", "insistent", "none")) return JSONObject().put("error", "intensity is gentle, normal, insistent or none").toString()
            row = row.copy(reminderIntensity = intensity)
        }
        db.habits().update(row)
        HabitReminders.syncAll(context, force = true)
        return JSONObject().put("id", row.id).put("title", row.title).put("frequency", row.frequency)
            .put("preferred_time", row.preferredTime).put("intensity", row.reminderIntensity).toString()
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
