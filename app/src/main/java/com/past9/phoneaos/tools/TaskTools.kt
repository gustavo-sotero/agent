package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskDao
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.remote.RemoteHub
import com.past9.phoneaos.tasks.RepeatRule
import com.past9.phoneaos.tasks.planCompletion
import com.past9.phoneaos.tools.breakdown.StepPlan
import com.past9.phoneaos.triggers.QuietState
import com.past9.phoneaos.triggers.ReminderEscalation
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

fun parseWhen(s: String): Long? {
    if (s.isBlank()) return null
    val z = ZoneId.systemDefault()
    return runCatching { LocalDateTime.parse(s.trim().replace(' ', 'T')).atZone(z).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { LocalDate.parse(s.trim()).atTime(9, 0).atZone(z).toInstant().toEpochMilli() }.getOrNull()
}

private val PRIORITIES = listOf("low", "normal", "high")
private val TASK_SOURCES = listOf("you", "agent", "routine", "capture", "geofence", "inbox", "meeting")

/** Rules the model sent that mean nothing; said once each so a chatty model cannot flood the log. */
private val warnedRepeatRules = ConcurrentHashMap.newKeySet<String>()

/** The closed grammar, with one warning per unrecognised value; an unknown rule is a non-recurring task. */
private fun repeatOf(raw: String): RepeatRule {
    val rule = RepeatRule.parse(raw)
    val text = raw.trim().lowercase()
    if (text.isNotEmpty() && text != "none" && rule == RepeatRule.None && warnedRepeatRules.add(text)) {
        android.util.Log.w("TaskRepeat", "invalid rule=$text")
    }
    return rule
}

/**
 * Repeat and origin are hidden and rejected while a computer is linked: the desktop protocol cannot carry those
 * fields yet, so sending them would lose them on the next round-trip. Local mode has the whole feature.
 */
private fun linkedFieldRejection(input: JSONObject): String? =
    if (input.has("repeat") || input.has("source") || input.has("source_ref"))
        "Recurring tasks and task origin are available in local mode until the computer app is updated."
    else null

class GoalCreateTool(private val dao: TaskDao) : Tool {
    override val spec = ToolSpec("goal_create", "Start a goal for something bigger the user wants (e.g. 'Plan the Durban trip') and break it into tasks. The user sees goals and tasks in the Tasks tab.",
        schema(listOf("title"), "title" to str("The goal, in the user's words"), "why" to str("Why it matters / the outcome wanted"), "tasks" to strList("Steps that get it done, in order. Your own steps as plain text; steps only the user can do start with 'You:'")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val gid = dao.insertGoal(GoalRow(title = input.optString("title"), why = input.optString("why")))
        val arr = input.optJSONArray("tasks"); val ids = mutableListOf<Long>()
        // Steps under a goal are the agent's own work unless the user must do them (prefix "You:").
        if (arr != null) for (i in 0 until arr.length()) {
            val t = arr.getString(i); val mine = t.startsWith("You:", true)
            ids += dao.insertTask(TaskRow(goalId = gid, title = if (mine) t.substringAfter(':').trim() else t, owner = if (mine) "user" else "agent", source = "agent"))
        }
        ctx.activity("New goal: ${input.optString("title")} · ${ids.size} tasks", JSONObject().put("tool", "tasks"))
        return "Goal #$gid created with tasks ${ids.joinToString { "#$it" }}"
    }
}

/**
 * @param skipDuplicates for a routine, which runs again and again: a task still open with the same title, owner and due
 *   date is not added a second time. The main agent is told instead, because it can see the whole list and decides.
 * @param defaultSource what the row records as its origin when the model names none ("agent", or "routine" in a routine).
 */
class TaskAddTool(
    private val dao: TaskDao,
    private val skipDuplicates: Boolean = false,
    private val defaultSource: String = "agent",
    private val isLinked: () -> Boolean = { RemoteHub.session.value != null },
    private val quiet: () -> QuietState = { QuietState.OFF },
) : Tool {
    override val spec = ToolSpec("task_add", "Add a task. owner 'user' puts it on the user's own to-do list (things THEY must do, or reminders they asked for); owner 'agent' is a step you will do yourself. Optional goal and due date.",
        schema(listOf("title", "owner"), "title" to str("The task"), "owner" to enumOf("Whose task", "user", "agent"), "notes" to str("Details"), "goal_id" to int("Goal it belongs to"), "due" to str("Due, ISO like 2026-10-06T14:00 or 2026-10-06"),
            "reminder" to enumOf("Reminder intensity: none, gentle, normal or insistent", ReminderEscalation.OFF, *ReminderEscalation.INTENSITIES.toTypedArray()),
            "urgent" to bool("Pass the app's quiet hours only in Let urgent through mode; an insistent urgent reminder can break Do Not Disturb with access and the Total silence answer on"),
            "sound" to enumOf("Reminder tone: default and soft play the phone's notification sound, alarm plays its alarm tone", *ReminderEscalation.SOUNDS.toTypedArray()),
            "repeat_min" to int("Minutes between attempts, 1-60; overrides the intensity default"),
            "max_tries" to int("Total attempts, 1-10; overrides the intensity default"),
            "ring_ms" to int("How long one ring plays, 1000-120000 ms; 3500 by default"),
            "estimate_min" to int("Minutes the step takes"),
            "difficulty" to enumOf("How hard it feels", *StepPlan.DIFFICULTIES.toTypedArray()),
            "prereq" to str("What must exist first, in the user's words; empty when nothing"),
            "order" to int("Position inside its goal, starting at 0"),
            "priority" to enumOf("How pressing it is", *PRIORITIES.toTypedArray()),
            "scheduled_at" to str("When you plan to work on it, ISO like 2026-10-06T14:00; separate from the due date"),
            "repeat" to str("Repeat: none, daily, weekdays, every:<days> (1-365) or monthly:<day> (1-31); needs a due date"),
            "source" to enumOf("Where it came from; defaults to agent", *TASK_SOURCES.toTypedArray()),
            "source_ref" to str("Opaque origin detail, like an inbox item id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val owner = if (input.optString("owner") == "agent") "agent" else "user"
        val difficulty = input.optString("difficulty").trim().lowercase()
        if (difficulty.isNotBlank() && difficulty !in StepPlan.DIFFICULTIES) return "Not added: difficulty is easy, medium or hard."
        val dueAt = parseWhen(input.optString("due"))
        if (isLinked()) linkedFieldRejection(input)?.let { return "Not added: $it" }
        val repeat = repeatOf(input.optString("repeat"))
        if (repeat != RepeatRule.None && dueAt == null) return "Not added: a repeating task needs a due date."
        val priority = if (input.has("priority")) {
            val p = input.optString("priority").trim().lowercase()
            if (p !in PRIORITIES) return "Not added: priority is ${PRIORITIES.joinToString()}."
            p
        } else "normal"
        val source = if (input.has("source")) {
            val s = input.optString("source").trim().lowercase()
            if (s !in TASK_SOURCES) return "Not added: source is ${TASK_SOURCES.joinToString()}."
            s
        } else defaultSource
        // A routine comes round again: the same job still waiting on the list is not added twice.
        if (skipDuplicates) dao.openTasks().firstOrNull {
            it.title.trim().equals(input.optString("title").trim(), true) && it.owner == owner && it.dueAt == dueAt
        }?.let { return "Already on the list as task #${it.id} (${if (it.owner == "user") "the user's to-do" else "your own step"}, ${it.status}). Nothing added." }
        val reminderIn = input.optString("reminder").ifBlank { ReminderEscalation.NORMAL }
            .let { if (it == ReminderEscalation.OFF || it in ReminderEscalation.INTENSITIES) it else ReminderEscalation.NORMAL }
        val rule = ReminderEscalation.rule(
            intensity = reminderIn,
            sound = input.optString("sound").takeIf { it in ReminderEscalation.SOUNDS },
            repeatMin = if (input.has("repeat_min")) input.optInt("repeat_min") else null,
            maxTries = if (input.has("max_tries")) input.optInt("max_tries") else null,
            urgent = input.optBoolean("urgent"),
            ringMs = if (input.has("ring_ms")) input.optInt("ring_ms") else null,
        )
        val id = dao.insertTask(TaskRow(title = input.optString("title"), notes = input.optString("notes"),
            goalId = if (input.has("goal_id")) input.optLong("goal_id") else null, dueAt = dueAt, owner = owner,
            urgent = rule.urgent, reminder = reminderIn,
            reminderSound = input.optString("sound").takeIf { it in ReminderEscalation.SOUNDS },
            reminderRepeatMin = if (input.has("repeat_min")) rule.repeatMin else null,
            reminderMaxTries = if (input.has("max_tries")) rule.maxTries else null,
            reminderRingMs = rule.ringMs,
            estimateMin = input.optInt("estimate_min").takeIf { it > 0 },
            difficulty = difficulty.takeIf { it in StepPlan.DIFFICULTIES },
            prereq = input.optString("prereq").trim(),
            order = input.optInt("order").coerceAtLeast(0),
            priority = priority,
            scheduledAt = parseWhen(input.optString("scheduled_at")),
            repeatRule = repeat.encode(),
            source = source,
            sourceRef = input.optString("source_ref").trim()))
        ctx.activity((if (owner == "agent") "Planned: " else "Added to your to-dos: ") + input.optString("title"), JSONObject().put("tool", "tasks"))
        val notice = if (owner == "user" && reminderIn != ReminderEscalation.OFF && dueAt != null) {
            quiet().deferralNotice(rule.urgent, java.time.Instant.ofEpochMilli(dueAt).atZone(ZoneId.systemDefault()), "This reminder")
        } else null
        return "Task #$id added" + (repeat.takeIf { it != RepeatRule.None }?.let { " (repeats ${it.encode()})" } ?: "") + (notice?.let { "\n$it" } ?: "")
    }
}

class TaskUpdateTool(
    private val dao: TaskDao,
    private val isLinked: () -> Boolean = { RemoteHub.session.value != null },
    private val quiet: () -> QuietState = { QuietState.OFF },
) : Tool {
    override val spec = ToolSpec("task_update", "Change a task's status (todo, doing, done, blocked), title, notes or due date. Mark your steps doing/done as you go. When blocked, say exactly what would unblock it in 'blocker'. A task that no longer applies is removed with task_delete, not given another status.",
        schema(listOf("id"), "id" to int("Task id"), "status" to enumOf("New status", *STATUSES.toTypedArray()), "title" to str("New title"), "notes" to str("New notes"), "blocker" to str("What is needed to unblock, from whom"),
            "due" to str("New due date, ISO like 2026-10-06T14:00 or 2026-10-06; 'none' clears it"),
            "reminder" to enumOf("Reminder intensity: none, gentle, normal or insistent; 'none' silences it but keeps the due date", ReminderEscalation.OFF, *ReminderEscalation.INTENSITIES.toTypedArray()),
            "urgent" to bool("Pass the app's quiet hours only in Let urgent through mode; an insistent urgent reminder can break Do Not Disturb with access and the Total silence answer on"),
            "sound" to enumOf("Reminder tone: default and soft play the phone's notification sound, alarm plays its alarm tone", *ReminderEscalation.SOUNDS.toTypedArray()),
            "repeat_min" to int("Minutes between attempts, 1-60; overrides the intensity default"),
            "max_tries" to int("Total attempts, 1-10; overrides the intensity default"),
            "ring_ms" to int("How long one ring plays, 1000-120000 ms; 3500 by default"),
            "estimate_min" to int("Minutes the step takes; 0 clears it"),
            "difficulty" to enumOf("How hard it feels; 'none' clears it", *(StepPlan.DIFFICULTIES + "none").toTypedArray()),
            "prereq" to str("What must exist first, in the user's words; empty clears it"),
            "order" to int("Position inside its goal, starting at 0"),
            "priority" to enumOf("How pressing it is", *PRIORITIES.toTypedArray()),
            "scheduled_at" to str("When you plan to work on it, ISO like 2026-10-06T14:00; 'none' clears it"),
            "repeat" to str("Repeat: none, daily, weekdays, every:<days> (1-365) or monthly:<day> (1-31); needs a due date")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val t = dao.task(input.getLong("id")) ?: return "No such task"
        val status = input.optString("status")
        // Anything else (cancelled, deleted...) would leave the task open on the user's list.
        if (status.isNotBlank() && status !in STATUSES) return "Not changed: status is one of ${STATUSES.joinToString()}. To remove the task, use task_delete."
        if (isLinked()) linkedFieldRejection(input)?.let { return "Not changed: $it" }
        val difficulty = if (input.has("difficulty")) {
            val d = input.optString("difficulty").trim().lowercase()
            when {
                d.isEmpty() || d == "none" -> null
                d in StepPlan.DIFFICULTIES -> d
                else -> return "Not changed: difficulty is easy, medium or hard, or 'none'."
            }
        } else t.difficulty
        val due = input.optString("due").trim()
        val dueAt = when { due.isBlank() -> t.dueAt; due.equals("none", true) -> null; else -> parseWhen(due) ?: return "Not changed: due must be ISO like 2026-10-06T14:00 or 2026-10-06, or 'none'." }
        val repeat = if (input.has("repeat")) repeatOf(input.optString("repeat")) else RepeatRule.parse(t.repeatRule)
        if (repeat != RepeatRule.None && dueAt == null) return "Not changed: a repeating task needs a due date."
        val priority = if (input.has("priority")) {
            val p = input.optString("priority").trim().lowercase()
            if (p !in PRIORITIES) return "Not changed: priority is ${PRIORITIES.joinToString()}."
            p
        } else t.priority
        val scheduledAt = if (input.has("scheduled_at")) parseWhen(input.optString("scheduled_at")) else t.scheduledAt
        val reminderIn = if (input.has("reminder")) input.optString("reminder") else t.reminder
        if (reminderIn != ReminderEscalation.OFF && reminderIn !in ReminderEscalation.INTENSITIES) return "Not changed: reminder is none, gentle, normal or insistent."
        val sound = if (input.has("sound")) {
            input.optString("sound").takeIf { it in ReminderEscalation.SOUNDS }
                ?: return "Not changed: sound is default, soft or alarm."
        } else t.reminderSound
        val rule = ReminderEscalation.rule(reminderIn, sound,
            if (input.has("repeat_min")) input.optInt("repeat_min") else t.reminderRepeatMin,
            if (input.has("max_tries")) input.optInt("max_tries") else t.reminderMaxTries,
            if (input.has("urgent")) input.optBoolean("urgent") else t.urgent,
            if (input.has("ring_ms")) input.optInt("ring_ms") else t.reminderRingMs)
        val now = System.currentTimeMillis()
        val updated = t.copy(status = status.ifBlank { t.status }, title = input.optString("title").ifBlank { t.title },
            notes = input.optString("notes").ifBlank { t.notes }, dueAt = dueAt, updatedAt = now,
            urgent = rule.urgent, reminder = reminderIn, reminderSound = sound,
            reminderRepeatMin = if (input.has("repeat_min")) rule.repeatMin else t.reminderRepeatMin,
            reminderMaxTries = if (input.has("max_tries")) rule.maxTries else t.reminderMaxTries,
            reminderRingMs = rule.ringMs,
            estimateMin = if (input.has("estimate_min")) input.optInt("estimate_min").takeIf { it > 0 } else t.estimateMin,
            difficulty = difficulty,
            prereq = if (input.has("prereq")) input.optString("prereq").trim() else t.prereq,
            order = if (input.has("order")) input.optInt("order").coerceAtLeast(0) else t.order,
            priority = priority,
            scheduledAt = scheduledAt,
            repeatRule = repeat.encode(),
            blocker = if (input.optString("status") == "blocked") input.optString("blocker").ifBlank { t.blocker } else if (input.has("status")) "" else t.blocker)
        // One completion rule for the whole app: a repeating task also gets its next occurrence, never twice.
        val plan = if (updated.status == "done" && t.status != "done" && repeat != RepeatRule.None)
            planCompletion(updated.copy(status = t.status, updatedAt = t.updatedAt), now, ZoneId.systemDefault())
                .let { it.copy(before = t) }
        else null
        if (plan != null) dao.applyCompletion(plan.done, if (isLinked()) null else plan.next) else dao.updateTask(updated)
        val settled = plan?.done ?: updated
        // A goal is achieved when every one of its tasks is done.
        t.goalId?.let { gid ->
            val all = dao.tasksFor(gid)
            if (all.isNotEmpty() && all.all { it.status == "done" }) dao.goal(gid)?.let { dao.updateGoal(it.copy(status = "achieved")) }
        }
        ctx.activity(if (settled.status == "done") "Done: ${t.title}" else "Task ${t.title} → ${settled.status}", JSONObject().put("tool", "tasks"))
        val next = if (plan != null && !isLinked()) plan.next?.dueAt?.let { ", next ${dueText(it)}" }.orEmpty() else ""
        val quietNow = quiet()
        val notices = buildList {
            if (settled.owner == "user" && settled.status != "done" && settled.reminder != ReminderEscalation.OFF && settled.dueAt != null) {
                quietNow.deferralNotice(settled.urgent, java.time.Instant.ofEpochMilli(settled.dueAt).atZone(ZoneId.systemDefault()), "This reminder")?.let(::add)
            }
            val nextTask = plan?.next?.takeIf { !isLinked() && it.owner == "user" }
            if (nextTask != null && nextTask.reminder != ReminderEscalation.OFF && nextTask.dueAt != null) {
                quietNow.deferralNotice(nextTask.urgent, java.time.Instant.ofEpochMilli(nextTask.dueAt).atZone(ZoneId.systemDefault()), "This reminder")?.let(::add)
            }
        }.distinct()
        return "Task #${t.id} is ${settled.status}" + (settled.dueAt?.let { ", due ${dueText(it)}" } ?: "") + next +
            notices.joinToString("") { "\n$it" }
    }

    companion object { val STATUSES = listOf("todo", "doing", "done", "blocked") }
}

class TaskDeleteTool(private val dao: TaskDao) : Tool {
    override val spec = ToolSpec("task_delete", "Remove a task for good: it no longer applies, it's a duplicate, or the user asked. A finished task is marked done with task_update instead.",
        schema(listOf("id"), "id" to int("Task id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val t = dao.task(input.getLong("id")) ?: return "No such task"
        dao.deleteTask(t.id)
        // Its goal may now have only done tasks left: that's achieved.
        t.goalId?.let { gid ->
            val rest = dao.tasksFor(gid)
            if (rest.isNotEmpty() && rest.all { it.status == "done" }) dao.goal(gid)?.let { dao.updateGoal(it.copy(status = "achieved")) }
        }
        ctx.activity("Removed from your to-dos: ${t.title}", JSONObject().put("tool", "tasks"))
        return "Task #${t.id} deleted"
    }
}

class GoalUpdateTool(private val dao: TaskDao) : Tool {
    override val spec = ToolSpec("goal_update", "Change a goal's title or why, or its status: 'achieved' when the outcome is reached, 'open' to reopen it. A goal that no longer applies is removed with goal_delete.",
        schema(listOf("id"), "id" to int("Goal id"), "title" to str("New title"), "why" to str("New why"), "status" to enumOf("New status", "open", "achieved")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val g = dao.goal(input.getLong("id")) ?: return "No such goal"
        val status = input.optString("status")
        if (status.isNotBlank() && status !in listOf("open", "achieved")) return "Not changed: status is open or achieved. To remove the goal, use goal_delete."
        val updated = g.copy(title = input.optString("title").ifBlank { g.title }, why = input.optString("why").ifBlank { g.why }, status = status.ifBlank { g.status })
        dao.updateGoal(updated)
        ctx.activity("Goal ${updated.title} → ${updated.status}", JSONObject().put("tool", "tasks"))
        return "Goal #${g.id} is ${updated.status}"
    }
}

class GoalDeleteTool(private val dao: TaskDao) : Tool {
    override val spec = ToolSpec("goal_delete", "Remove a goal and all its tasks for good: it no longer applies, or the user asked.", schema(listOf("id"), "id" to int("Goal id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val g = dao.goal(input.getLong("id")) ?: return "No such goal"
        val tasks = dao.tasksFor(g.id)
        tasks.forEach { dao.deleteTask(it.id) }
        dao.deleteGoal(g.id)
        ctx.activity("Removed goal: ${g.title}", JSONObject().put("tool", "tasks"))
        return "Goal #${g.id} deleted with its ${tasks.size} task(s)"
    }
}

/** A due date the way the agent reads and writes it: 2026-10-16, or 2026-10-16T14:00 when it has a time. */
private fun dueText(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDateTime().let {
    if (it.hour == 9 && it.minute == 0) it.toLocalDate().toString() else it.toString().take(16)
}

class TaskListTool(private val dao: TaskDao) : Tool {
    override val spec = ToolSpec("task_list",
        "List goals and tasks. By default only open ones, in screen order; status done or all lists finished work newest first. query filters by task title/notes or goal title/why; limit caps the total lines (default 50, max 200).",
        schema(emptyList(), "status" to str("open (default), done or all"),
            "query" to str("Only tasks/goals containing this text"), "limit" to int("Total entities listed, 1-200, default 50")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val status = if (input.has("status")) input.optString("status").trim().lowercase() else "open"
        if (status !in setOf("open", "done", "all")) return JSONObject().put("error", "status must be open, done or all").toString()
        val limit = if (input.has("limit") && !input.isNull("limit")) {
            val raw = input.opt("limit")
            val n = when (raw) {
                is Int -> raw
                is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
                else -> null
            } ?: return JSONObject().put("error", "limit must be an integer").toString()
            n.coerceIn(1, 200)
        } else 50
        val query = input.optString("query").trim().lowercase()
        val allGoals: List<GoalRow>
        val allTasks: List<TaskRow>
        when (status) {
            "open" -> { allGoals = dao.openGoals(); allTasks = dao.openTasks() }
            "done" -> {
                allGoals = dao.allGoalsOnce().filter { it.status == "achieved" }.sortedWith(compareByDescending<GoalRow> { it.createdAt }.thenByDescending { it.id })
                allTasks = dao.allTasksOnce().filter { it.status == "done" }.sortedWith(compareByDescending<TaskRow> { it.createdAt }.thenByDescending { it.id })
            }
            else -> {
                allGoals = dao.allGoalsOnce().sortedWith(compareByDescending<GoalRow> { it.createdAt }.thenByDescending { it.id })
                allTasks = dao.allTasksOnce().sortedWith(compareByDescending<TaskRow> { it.createdAt }.thenByDescending { it.id })
            }
        }
        val tasks = if (query.isEmpty()) allTasks else allTasks.filter { it.title.lowercase().contains(query) || it.notes.lowercase().contains(query) }
        val goals = if (query.isEmpty()) allGoals else allGoals.filter { g ->
            g.title.lowercase().contains(query) || g.why.lowercase().contains(query) ||
                tasks.any { it.goalId == g.id }
        }
        if (goals.isEmpty() && tasks.isEmpty()) {
            return if (status == "open" && query.isEmpty()) "No open goals or tasks." else "No goals or tasks match."
        }
        val now = System.currentTimeMillis()
        fun line(t: TaskRow): String = if (t.status == "done") {
            "#${t.id} [done] ${t.title}" +
                (t.dueAt?.let { " (due ${dueText(it)}${if (it < now) ", overdue" else ""})" } ?: "") +
                (if (t.blocker.isNotBlank()) " (blocked: ${t.blocker})" else "")
        } else {
            "#${t.id} [${t.status}${if (t.owner == "user") ", user's" else ""}] ${t.title}" +
                (t.dueAt?.let { " (due ${dueText(it)}${if (it < now) ", overdue" else ""})" } ?: "") +
                (if (t.blocker.isNotBlank()) " (blocked: ${t.blocker})" else "")
        }
        val lines = mutableListOf<String>()
        var remaining = limit
        for (g in goals) {
            if (remaining <= 0) break
            lines += "Goal #${g.id}: ${g.title}"
            remaining--
            for (t in tasks.filter { it.goalId == g.id }) {
                if (remaining <= 0) break
                lines += "  " + line(t)
                remaining--
            }
        }
        if (remaining > 0) {
            for (t in tasks.filter { t -> t.goalId == null || goals.none { it.id == t.goalId } }) {
                if (remaining <= 0) break
                lines += line(t)
                remaining--
            }
        }
        return lines.joinToString("\n", postfix = "\n")
    }
}
