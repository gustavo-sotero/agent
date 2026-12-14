package com.past9.phoneaos.focus

import com.past9.phoneaos.data.FocusSessionRow

/** What the screen and the notification need to draw a session, computed from the row alone. */
data class FocusState(val remainingMs: Long, val elapsedMin: Int, val phase: String)

/**
 * The focus session machine (B11): running until the end alarm, paused while paused, done at the end
 * or on a stop with an outcome, abandoned on reboot or a stop without one. No break phase: the
 * presets keep the 25/5 and 50/10 sizes, but a break alarm would be a second alarm type (V15).
 */
object FocusPlan {
    const val MIN_MINUTES = 5
    const val MAX_MINUTES = 120

    /** One tap on +5; the engine's own step, so a block can land on any minute size (H3). */
    const val EXTEND_STEP = 5

    /** Preset sizes as (focus min, break min); the break is shown, never scheduled. */
    val presets = listOf(25 to 5, 50 to 10)

    fun clamp(minutes: Int): Int = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES)

    /** When this block ends, from the row alone: the one time the screen, the notification and the alarm share. */
    fun endAt(s: FocusSessionRow): Long = s.startedAt + s.plannedMin * 60_000L

    /**
     * A block still marked running past its end, from a lost alarm or a force-stop. Paused blocks are never stale: their
     * remaining time is frozen until the user resumes them (B11).
     */
    fun isStale(s: FocusSessionRow, now: Long): Boolean = s.state == "running" && endAt(s) <= now

    /** At 120 there is no room left: the screen and the notification say so instead of stopping silently. */
    fun canExtend(s: FocusSessionRow, step: Int = EXTEND_STEP): Boolean =
        s.state != "done" && s.state != "abandoned" && s.plannedMin + step <= MAX_MINUTES

    /** A longer block; paused time still does not count, because the resume shifts [startedAt] (B11). */
    fun extend(s: FocusSessionRow, step: Int = EXTEND_STEP): FocusSessionRow =
        if (!canExtend(s, step)) s else s.copy(plannedMin = clamp(s.plannedMin + step))

    fun start(label: String, minutes: Int, at: Long, taskId: Long? = null): FocusSessionRow =
        FocusSessionRow(
            label = label.trim(),
            taskId = taskId,
            plannedMin = clamp(minutes),
            startedAt = at,
            state = "running",
        )

    fun pause(s: FocusSessionRow, at: Long): FocusSessionRow =
        if (s.state != "running") s else s.copy(state = "paused", pausedAt = at)

    /**
     * Resuming shifts [FocusSessionRow.startedAt] forward by the paused span, so elapsed time keeps
     * excluding every pause without a second timestamp column.
     */
    fun resume(s: FocusSessionRow, at: Long): FocusSessionRow {
        val pausedAt = s.pausedAt ?: return s
        if (s.state != "paused") return s
        return s.copy(
            state = "running",
            startedAt = s.startedAt + (at - pausedAt).coerceAtLeast(0),
            pausedAt = null,
        )
    }

    fun stop(s: FocusSessionRow, at: Long, outcome: String?, note: String = ""): FocusSessionRow {
        if (s.state == "done" || s.state == "abandoned") return s
        val done = outcome != null
        return s.copy(
            state = if (done) "done" else "abandoned",
            endedAt = at,
            pausedAt = null,
            completedMin = elapsedMin(s, at),
            outcome = outcome,
            note = note,
        )
    }

    /**
     * The end alarm fires: the session is done. A running block counts its planned minutes; one that
     * was left paused counts only what it worked, because paused time never counts (B11).
     */
    fun expire(s: FocusSessionRow, at: Long): FocusSessionRow {
        if (s.state == "done" || s.state == "abandoned") return s
        return s.copy(
            state = "done",
            endedAt = at,
            pausedAt = null,
            completedMin = if (s.state == "paused") elapsedMin(s, at) else s.plannedMin,
        )
    }

    fun elapsedMin(s: FocusSessionRow, now: Long): Int {
        if (s.state == "done" || s.state == "abandoned") return s.completedMin
        val end = if (s.state == "paused") s.pausedAt ?: now else now
        return ((end - s.startedAt) / 60_000L).coerceIn(0, s.plannedMin.toLong()).toInt()
    }

    fun remainingMs(s: FocusSessionRow, now: Long): Long {
        if (s.state == "done" || s.state == "abandoned") return 0
        val end = if (s.state == "paused") s.pausedAt ?: now else now
        val planned = s.plannedMin * 60_000L
        return (planned - (end - s.startedAt)).coerceAtLeast(0)
    }

    fun state(s: FocusSessionRow, now: Long): FocusState =
        FocusState(remainingMs(s, now), elapsedMin(s, now), s.state)
}
