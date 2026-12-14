package com.past9.phoneaos.tasks

import com.past9.phoneaos.data.TaskRow
import java.time.ZoneId
import java.util.UUID

/**
 * The two rows one completion of a repeating task produces: the occurrence that was finished and the next open one.
 * [before] is the exact pre-completion row, so undo can restore it.
 */
data class CompletionPlan(
    val before: TaskRow,
    val done: TaskRow,
    val next: TaskRow?,
)

/**
 * Turns a completed task into `(done occurrence, next occurrence)`. A non-recurring task keeps today's behaviour:
 * only its row changes. A repeating one leaves the finished occurrence as a normal done row and adds exactly one open
 * occurrence, so the history stays readable and no completion log is needed.
 *
 * Both rows must land atomically; the caller writes [CompletionPlan.done] and [CompletionPlan.next] in one transaction
 * ([com.past9.phoneaos.data.TaskDao.applyCompletion]).
 */
fun planCompletion(
    task: TaskRow,
    now: Long,
    zone: ZoneId,
    newSeriesId: () -> String = { UUID.randomUUID().toString() },
): CompletionPlan {
    // Completing an already-done row is a no-op, so a double tap or a tool retry cannot repeat the task.
    if (task.status == "done") return CompletionPlan(before = task, done = task, next = null)

    val rule = RepeatRule.parse(task.repeatRule)
    val series = if (rule == RepeatRule.None) task.seriesId else task.seriesId.ifBlank { newSeriesId() }
    val done = task.copy(status = "done", seriesId = series, updatedAt = now)
    if (rule == RepeatRule.None || task.dueAt == null) return CompletionPlan(before = task, done = done, next = null)

    val nextDue = TaskRepeat.nextDue(rule, task.dueAt, now, zone)
        ?: return CompletionPlan(before = task, done = done, next = null)

    val next = task.copy(
        id = 0,
        status = "todo",
        dueAt = nextDue,
        blocker = "",
        prereq = "",
        scheduledAt = null,
        seriesId = series,
        createdAt = now,
        updatedAt = now,
    )
    return CompletionPlan(before = task, done = done, next = next)
}

/** The open row this plan inserted, or null when the insert has not landed (yet). */
fun findInserted(plan: CompletionPlan, rows: List<TaskRow>): TaskRow? {
    val next = plan.next ?: return null
    return rows.firstOrNull { it.seriesId == next.seriesId && it.status != "done" && it.dueAt == next.dueAt }
}
