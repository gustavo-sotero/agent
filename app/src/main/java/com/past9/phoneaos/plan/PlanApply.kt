package com.past9.phoneaos.plan

import com.past9.phoneaos.data.DayPlanRow
import com.past9.phoneaos.data.TaskRow
import java.time.LocalTime

/**
 * The day the planner proposes, as the person sees it before a single row is written (D1).
 *
 * [excluded] and [staleClears] are the two things an apply could do silently: tasks the packer left
 * out, and rows of the day's own previous plan that this apply releases because the new plan no
 * longer lists them. Both are named, never implied.
 */
data class PlanPreview(
    val date: String,
    val blocks: List<Block>,
    val notFit: List<NotFit>,
    val workStart: LocalTime,
    val workEnd: LocalTime,
    val bufferMin: Int,
    /** Titles the packer never places: done and blocked steps. */
    val excluded: List<String> = emptyList(),
    /** Rows of the day's previous plan this apply releases, with the time that plan gave them. */
    val staleClears: List<Pair<String, Long>> = emptyList(),
    /** False when the calendar refused or failed: the plan then uses the work hours alone. */
    val calendarRead: Boolean = true,
) {
    val empty: Boolean get() = blocks.isEmpty()
    val firstStart: Long? get() = blocks.minOfOrNull { it.start }
    val lastEnd: Long? get() = blocks.maxOfOrNull { it.end }
}

/** What one apply wrote, and what it could not. */
data class PlanReceipt(
    val date: String,
    val version: Int,
    val scheduled: Int,
    val cleared: Int,
    val skipped: Int,
    val conflicts: List<String> = emptyList(),
)

/** What an undo put back, and how many rows moved on and were left alone. */
data class PlanUndoResult(val restored: Int, val conflicts: Int, val found: Boolean)

/** A proposal the planner refuses to write: the sheet says why instead of applying half of it. */
class PlanInvalid(message: String) : IllegalArgumentException(message)

/**
 * The exact rows the last apply wrote, so its undo never guesses (H1).
 *
 * Held in memory only: the undo lives for the ten seconds of the notice that offers it. A process
 * death drops the offer rather than restoring a schedule from a stale snapshot.
 */
object PlanUndoLog {
    data class Snapshot(
        val date: String,
        val plan: DayPlanRow?,
        val rows: List<Pair<TaskRow, TaskRow>>,
    )

    @Volatile
    private var last: Snapshot? = null

    fun record(snapshot: Snapshot) {
        last = snapshot
    }

    fun peek(): Snapshot? = last

    fun clear() {
        last = null
    }
}
