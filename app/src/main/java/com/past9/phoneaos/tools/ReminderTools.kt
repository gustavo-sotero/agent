package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import com.past9.phoneaos.triggers.WakeClock
import com.past9.phoneaos.triggers.Wakes
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * Adjusts the reminder on an existing task: its intensity, sound, repeat, urgency, a one-off snooze,
 * or stopping it. Creating a task stays on task_add, so there is one creation path.
 */
class ReminderSetTool(private val context: Context) : Tool {
    override val spec = ToolSpec("reminder_set",
        "Adjust the reminder on an existing task. Reminder intensities are gentle (one soft notice), normal (every 5 minutes, up to 3) and insistent (full screen when allowed, every 2 minutes, up to 5). 'urgent' let it pass the app's quiet hours in Let urgent through mode, and an insistent urgent reminder can break Do Not Disturb only with access and the Total silence answer on; in Silence everything mode even urgent waits for the window to end, and gentle/normal never break Do Not Disturb. Use it only when the user would want the phone to interrupt them. 'stop' ends the escalation without touching the task; 'snooze_min' moves only the next attempt. Only an insistent reminder rings: 3.5 seconds by default, and 'ring_ms' sets 1 s to 2 minutes.",
        schema(listOf("task_id"), "task_id" to int("Task id"),
            "reminder" to enumOf("Intensity: none, gentle, normal or insistent", ReminderEscalation.OFF, *ReminderEscalation.INTENSITIES.toTypedArray()),
            "urgent" to bool("Pass the app's quiet hours only in Let urgent through mode; an insistent urgent reminder can break Do Not Disturb with access and the Total silence answer on"),
            "sound" to enumOf("Reminder tone: default and soft play the phone's notification sound, alarm plays its alarm tone", *ReminderEscalation.SOUNDS.toTypedArray()),
            "repeat_min" to int("Minutes between attempts, 1-60"),
            "max_tries" to int("Total attempts, 1-10"),
            "ring_ms" to int("How long one ring plays, 1000-120000 ms; 3500 by default, 120000 at most"),
            "snooze_min" to int("Move only the next attempt this many minutes ahead, 1-1440"),
            "stop" to bool("Stop the escalation now; the task stays open")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val g = App.graph(context)
        val dao = g.db.tasks()
        val id = input.optLong("task_id", -1)
        val t = dao.task(id) ?: return "No task #$id."

        if (input.optBoolean("stop")) {
            Reminders.stop(context, id)
            ctx.activity("Stopped reminding: ${t.title}", JSONObject().put("tool", "tasks"))
            return "Reminder for task #$id stopped; the task is still ${t.status}."
        }

        val reminder = if (input.has("reminder")) input.optString("reminder") else t.reminder
        if (reminder != ReminderEscalation.OFF && reminder !in ReminderEscalation.INTENSITIES) {
            return "Not changed: reminder is none, gentle, normal or insistent."
        }
        val sound = if (input.has("sound")) {
            input.optString("sound").takeIf { it in ReminderEscalation.SOUNDS }
                ?: return "Not changed: sound is default, soft or alarm."
        } else t.reminderSound
        val rule = ReminderEscalation.rule(reminder, sound,
            if (input.has("repeat_min")) input.optInt("repeat_min") else t.reminderRepeatMin,
            if (input.has("max_tries")) input.optInt("max_tries") else t.reminderMaxTries,
            if (input.has("urgent")) input.optBoolean("urgent") else t.urgent,
            if (input.has("ring_ms")) input.optInt("ring_ms") else t.reminderRingMs)
        val updated = t.copy(urgent = rule.urgent, reminder = rule.intensity, reminderSound = sound,
            reminderRepeatMin = if (input.has("repeat_min")) rule.repeatMin else t.reminderRepeatMin,
            reminderMaxTries = if (input.has("max_tries")) rule.maxTries else t.reminderMaxTries,
            reminderRingMs = rule.ringMs,
            updatedAt = System.currentTimeMillis())
        if (updated != t) dao.updateTask(updated)

        if (input.has("snooze_min")) {
            val minutes = input.optInt("snooze_min").coerceIn(1, 1_440)
            val requestedAt = System.currentTimeMillis() + minutes * 60_000L
            Reminders.snooze(context, id, minutes)
            ctx.activity("Reminder for ${t.title} snoozed $minutes min", JSONObject().put("tool", "tasks"))
            val next = g.db.reminders().state(id)?.nextAt
            val notice = Wakes.state(context).deferralNotice(rule.urgent, Instant.ofEpochMilli(requestedAt).atZone(ZoneId.systemDefault()), "This reminder")
            return "Reminder for task #$id: next at ${next?.let { WakeClock.label(it) } ?: "unknown"}." + (notice?.let { "\n$it" } ?: "")
        }

        if (updated.reminder == ReminderEscalation.OFF) {
            Reminders.syncAll(context)
            ctx.activity("Reminder off: ${t.title}", JSONObject().put("tool", "tasks"))
            return "Reminder for task #$id: off" + if (updated.dueAt != null) ", due date kept." else "."
        }

        Reminders.syncAll(context)
        ctx.activity("Reminder for ${t.title}: ${updated.reminder}", JSONObject().put("tool", "tasks"))
        val repeat = if (!rule.repeats) "once"
            else "every ${rule.repeatMin} min, up to ${rule.maxTries} tries"
        val state = g.db.reminders().state(id)
        val next = state?.nextAt?.let { ", next at ${WakeClock.label(it)}" } ?: ""
        val overdueNote = if (updated.dueAt == null) "; set a due date to arm it" else ""
        val notice = if (updated.owner == "user" && updated.status != "done" && updated.reminder != ReminderEscalation.OFF && updated.dueAt != null) {
            Wakes.state(context).deferralNotice(rule.urgent, Instant.ofEpochMilli(updated.dueAt).atZone(ZoneId.systemDefault()), "This reminder")
        } else null
        return "Reminder for task #$id: ${rule.intensity}" +
            (if (rule.urgent) ", urgent" else "") + ", $repeat$next$overdueNote." + (notice?.let { "\n$it" } ?: "")
    }
}
