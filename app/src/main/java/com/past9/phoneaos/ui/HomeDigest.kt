package com.past9.phoneaos.ui

import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.habits.HabitPlan
import com.past9.phoneaos.habits.HabitSchedule
import com.past9.phoneaos.ui.screens.HabitMarks
import com.past9.phoneaos.ui.screens.HomeState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * One number on Home's digest strip. [key] says which number it is, [target] turns it into "3/5" when the day has a
 * denominator; [value] is minutes since midnight for the next reminder, and -1 when nothing is left to remind.
 */
data class DigestItem(val key: String, val value: Int, val target: Int? = null)

object DigestKeys {
    const val TASKS = "tasks"
    const val OVERDUE = "overdue"
    const val HABITS = "habits"
    const val NEXT = "next"
}

/**
 * The day in four numbers, all from rows the screen already holds: no query, no clock of its own, so Home can draw it
 * during composition. Open tasks count everything not done; overdue only the open ones whose due time has passed.
 * Habits count the ones reached today against the ones that apply today, and the next reminder is the first slot still
 * ahead of now among habits that are not reached yet.
 */
fun digest(state: HomeState, habits: List<HabitRow>, marks: HabitMarks, today: LocalDate): List<DigestItem> {
    val open = state.tasks.filter { it.status != "done" }
    val overdue = open.count { it.dueAt != null && it.dueAt < state.now }
    val due = habits.filter { it.active && HabitPlan.applies(it, today) }
    val done = due.count { HabitPlan.reached(it, marks[it.id]?.get(today)) }
    val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(state.now), ZoneId.systemDefault())
    val next = due.asSequence()
        .filterNot { HabitPlan.reached(it, marks[it.id]?.get(today)) }
        .flatMap { HabitSchedule.slots(it, today, state.quiet).asSequence() }
        .map { it.atZone(now.zone) }
        .filter { it.isAfter(now) }
        .minOrNull()
    val nextValue = next?.let { it.hour * 60 + it.minute } ?: -1
    return listOf(
        DigestItem(DigestKeys.TASKS, open.size),
        DigestItem(DigestKeys.OVERDUE, overdue),
        DigestItem(DigestKeys.HABITS, done, due.size),
        DigestItem(DigestKeys.NEXT, nextValue),
    )
}
