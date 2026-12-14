package com.past9.phoneaos.tasks

import com.past9.phoneaos.data.TaskRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One factual line of a task's explanation. The sheet words these; nothing here is generated prose, so a task that
 * changes never leaves a stale paragraph behind (D10).
 */
sealed interface ExplainFact {
    data class State(val status: String) : ExplainFact
    data class Due(val dueAt: Long, val late: Boolean) : ExplainFact
    data class Reminder(val mode: String, val repeatMin: Int) : ExplainFact
    data class Repeat(val rule: RepeatRule) : ExplainFact
    data class Blocked(val reason: String) : ExplainFact
    data class Origin(val source: String, val sourceRef: String) : ExplainFact
    data object OriginUnknown : ExplainFact
}

/** The sources a task may record, in the order the sheet words them. */
val TASK_SOURCE_LABELS = listOf("you", "agent", "routine", "capture", "geofence", "inbox")

/**
 * Every fact the row itself proves, in a fixed order: what it is, when it is due, how it will remind, whether it
 * repeats, what it waits on, and where it came from. A blank source is said to be unrecorded — never guessed.
 */
fun explain(task: TaskRow, now: Long, zone: ZoneId): List<ExplainFact> = buildList {
    add(ExplainFact.State(task.status))
    val due = task.dueAt
    if (due != null) add(ExplainFact.Due(due, dayOf(due, zone).isBefore(dayOf(now, zone))))
    // A reminder without a date never rings, so the sheet must not claim one exists.
    if (task.reminder != "none" && task.dueAt != null) {
        add(ExplainFact.Reminder(task.reminder, task.reminderRepeatMin ?: 0))
    }
    val rule = RepeatRule.parse(task.repeatRule)
    if (rule != RepeatRule.None) add(ExplainFact.Repeat(rule))
    if (task.blocker.isNotBlank()) add(ExplainFact.Blocked(task.blocker.trim()))
    if (task.source in TASK_SOURCE_LABELS) add(ExplainFact.Origin(task.source, task.sourceRef)) else add(ExplainFact.OriginUnknown)
}

private fun dayOf(ms: Long, zone: ZoneId): LocalDate = LocalDate.ofInstant(Instant.ofEpochMilli(ms), zone)
