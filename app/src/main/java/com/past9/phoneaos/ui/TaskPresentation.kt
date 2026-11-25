package com.past9.phoneaos.ui

import com.past9.phoneaos.data.TaskRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How a task reads, in one place. Home, the list, the done list and the sheet all take their
 * sub-line, their lateness colour and their filter from here, so the same task can never be
 * described two different ways on two screens.
 */
enum class Lateness { NONE, TODAY, TOMORROW, LATE }

enum class SubField { BLOCKED, LATE, DUE, SCHEDULED, NOTES, YOURS }

enum class TaskFilter { OPEN, TODAY, LATE, DONE }

private val shortDate: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
private val shortDateTime: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault())

/** The same date line everywhere: a bare day when it falls at 09:00, the time otherwise. */
fun dueLabel(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val at = Instant.ofEpochMilli(ms).atZone(zone)
    return if (at.hour == 9 && at.minute == 0) at.format(shortDate) else at.format(shortDateTime)
}

fun lateness(dueAt: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Lateness {
    if (dueAt == null) return Lateness.NONE
    val today = dayKey(now, zone)
    val due = dayKey(dueAt, zone)
    return when {
        due.isBefore(today) -> Lateness.LATE
        due == today -> Lateness.TODAY
        due == today.plusDays(1) -> Lateness.TOMORROW
        else -> Lateness.NONE
    }
}

/** Which lines a row shows, in the fixed order the reader expects. */
fun subFields(t: TaskRow, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<SubField> {
    val late = lateness(t.dueAt, now, zone)
    return buildList {
        if (t.status == "blocked" && t.blocker.isNotBlank()) add(SubField.BLOCKED)
        // A late task carries its date inside the late label, so the plain date would repeat it.
        if (late == Lateness.LATE) add(SubField.LATE) else if (t.dueAt != null) add(SubField.DUE)
        if (t.scheduledAt != null) add(SubField.SCHEDULED)
        if (t.notes.isNotBlank()) add(SubField.NOTES)
        if (t.owner == "user" && t.goalId != null) add(SubField.YOURS)
    }
}

/** The list under a filter, with the one order each section keeps. */
fun filterTasks(
    tasks: List<TaskRow>,
    filter: TaskFilter,
    query: String,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): List<TaskRow> {
    val today = dayKey(now, zone)
    val needle = query.trim()
    val matched = tasks.filter { t ->
        val due = t.dueAt?.let { dayKey(it, zone) }
        val inFilter = when (filter) {
            TaskFilter.OPEN -> t.status != "done"
            TaskFilter.TODAY -> t.status != "done" && due == today
            TaskFilter.LATE -> t.status != "done" && due != null && due.isBefore(today)
            TaskFilter.DONE -> t.status == "done"
        }
        inFilter && (needle.isEmpty() || t.title.contains(needle, ignoreCase = true) || t.notes.contains(needle, ignoreCase = true))
    }
    return if (filter == TaskFilter.DONE) {
        matched.sortedByDescending { it.updatedAt }
    } else {
        matched.sortedWith(compareBy({ it.dueAt ?: Long.MAX_VALUE }, { it.createdAt }))
    }
}

/** The done list grows by one page per tap and never past the end. */
fun nextWindow(shown: Int, total: Int, step: Int = 30): Int = minOf(total, shown + step)

/**
 * What an "Undo" writes back: the captured row, with the exact status it had (a task that was in progress is not
 * demoted to `todo`), and only while the task is still done - a row the agent changed in between keeps its newer
 * state instead of being silently reverted.
 */
fun undoCompletion(before: TaskRow, current: TaskRow?): TaskRow? = if (current?.status == "done") before else null

/** The calendar day a timestamp falls on, in the reader's zone. */
fun dayKey(ms: Long, zone: ZoneId = ZoneId.systemDefault()): LocalDate =
    Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

/**
 * Which step comes next in a goal: the first one not done, not blocked, and whose prerequisite (the title of an
 * earlier step) is already done, by `order` then id. Order need not be contiguous - deleting a step never renumbers
 * the rest - and a step with no prerequisite is always eligible.
 */
object NextStep {
    fun pick(tasks: List<TaskRow>): TaskRow? = tasks
        .filter { it.status != "done" && it.status != "blocked" && prereqDone(it, tasks) }
        .sortedWith(compareBy({ it.order }, { it.id }))
        .firstOrNull()

    fun prereqDone(t: TaskRow, tasks: List<TaskRow>): Boolean {
        val needs = t.prereq.trim()
        return needs.isEmpty() || tasks.any { it.status == "done" && it.title.trim().equals(needs, ignoreCase = true) }
    }

    /**
     * What a row draws: a step whose prerequisite is unmet reads blocked, with that prerequisite as what it needs.
     * Derived on the way out, never written - the stored row keeps its own status.
     */
    fun shown(t: TaskRow, tasks: List<TaskRow>): TaskRow =
        if (t.status != "done" && t.status != "blocked" && !prereqDone(t, tasks)) {
            t.copy(status = "blocked", blocker = t.prereq.trim())
        } else t
}
