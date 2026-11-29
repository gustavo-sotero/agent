package com.past9.phoneaos.plan

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.EventInfo
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** One planned stretch of work; [taskId] is null only for a block the planner did not create. */
data class Block(val taskId: Long?, val title: String, val start: Long, val end: Long)

/** A task that fits no remaining window, with both sides of the comparison for the screen to word. */
data class NotFit(val task: TaskRow, val neededMin: Int, val windowMin: Int)

data class Proposal(val blocks: List<Block>, val naoCabe: List<NotFit>)

/**
 * A deterministic greedy packer (B13): priority, then due date, then the step order; work only
 * inside the work window, around timed commitments, with the buffer between two blocks.
 */
object DayPlan {
    private const val MINUTE = 60_000L

    fun propose(
        tasks: List<TaskRow>,
        events: List<EventInfo>,
        day: LocalDate,
        workStart: LocalTime,
        workEnd: LocalTime,
        bufferMin: Int,
        defaultTaskMin: Int,
        zone: ZoneId,
        now: Long,
    ): Proposal {
        val dayStart = day.atTime(workStart).atZone(zone).toInstant().toEpochMilli()
        val dayEnd = day.atTime(workEnd).atZone(zone).toInstant().toEpochMilli()
        if (dayEnd <= dayStart) return Proposal(emptyList(), open(tasks).map { NotFit(it, need(it, defaultTaskMin), 0) })

        val windows = windows(dayStart, dayEnd, events, now)
        val buffer = bufferMin.coerceAtLeast(0) * MINUTE

        val blocks = mutableListOf<Block>()
        val naoCabe = mutableListOf<NotFit>()
        // One cursor per free window: a task seeks the first window that still fits it, so a small gap left by a
        // larger block stays available to a smaller task instead of being abandoned with the window.
        val cursors = LongArray(windows.size) { windows[it].first }
        for (task in open(tasks).sortedWith(order)) {
            val minutes = need(task, defaultTaskMin)
            val length = minutes * MINUTE
            var placed = false
            for (i in windows.indices) {
                val (from, to) = windows[i]
                val start = maxOf(cursors[i], from)
                if (start + length <= to) {
                    blocks += Block(task.id, task.title, start, start + length)
                    cursors[i] = start + length + buffer
                    placed = true
                    break
                }
            }
            if (!placed) {
                val free = windows.indices.maxOfOrNull { i ->
                    ((windows[i].second - maxOf(cursors[i], windows[i].first)) / MINUTE).toInt().coerceAtLeast(0)
                } ?: 0
                naoCabe += NotFit(task, minutes, free)
            }
        }
        return Proposal(blocks.sortedBy { it.start }, naoCabe)
    }

    /** Timed commitments inside the work window, merged; all-day rows do not block a work day. */
    private fun windows(dayStart: Long, dayEnd: Long, events: List<EventInfo>, now: Long): List<Pair<Long, Long>> {
        val busy = events.filter { !it.allDay && it.end > it.begin }
            .map { maxOf(it.begin, dayStart) to minOf(it.end, dayEnd) }
            .filter { (a, b) -> b > a && b > now }
            .sortedBy { it.first }
        val merged = mutableListOf<Pair<Long, Long>>()
        for (e in busy) {
            val last = merged.lastOrNull()
            if (last != null && e.first <= last.second) merged[merged.lastIndex] = last.first to maxOf(last.second, e.second)
            else merged += e
        }
        val windows = mutableListOf<Pair<Long, Long>>()
        var cursor = maxOf(dayStart, now)
        for ((a, b) in merged) {
            if (a > cursor) windows += cursor to a
            cursor = maxOf(cursor, b)
        }
        if (cursor < dayEnd) windows += cursor to dayEnd
        return windows.filter { it.second > it.first }
    }

    private fun open(tasks: List<TaskRow>) = tasks.filter { it.status != "done" && it.status != "blocked" }

    private fun need(t: TaskRow, defaultTaskMin: Int): Int =
        (t.estimateMin ?: defaultTaskMin).coerceAtLeast(1)

    private fun rank(priority: String) = when (priority) {
        "high" -> 0
        "low" -> 2
        else -> 1
    }

    private val order = compareBy<TaskRow> { rank(it.priority) }
        .thenBy { it.dueAt ?: Long.MAX_VALUE }
        .thenBy { it.order }
        .thenBy { it.id }
}
