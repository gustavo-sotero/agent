package com.past9.phoneaos.plan

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class ResumeTask(val id: Long, val title: String, val overdue: Boolean, val dueAt: Long = 0L)
data class ResumeHabit(val id: Long, val title: String)
data class ResumePlan(val key: String)
data class ResumeLine(val agoHours: Long, val taskCount: Int, val habitCount: Int, val agoMinutes: Long = agoHours * 60) {
    fun agoText(): String = if (agoHours >= 24) "${agoHours / 24}d" else "${agoHours}h"
}
sealed class ResumeChip {
    data class Task(val id: Long, val title: String) : ResumeChip()
    data class Habit(val id: Long, val title: String) : ResumeChip()
    data class Idea(val text: String) : ResumeChip()
    data class Plan(val key: String) : ResumeChip()
    data object Lists : ResumeChip()
}

data class ResumeInput(
    val lastUserId: Long,
    val lastUserAt: Long,
    val today: LocalDate,
    val now: Long,
    val zone: ZoneId = ZoneId.systemDefault(),
    val tasks: List<ResumeTask> = emptyList(),
    val habits: List<ResumeHabit> = emptyList(),
    val morningIdeas: List<String> = emptyList(),
    val dayPlan: ResumePlan? = null,
    val hasLists: Boolean = false,
    val seenUserId: Long? = null,
)

data class ResumeStrip(val lastUserId: Long, val line: ResumeLine, val chips: List<ResumeChip>)

/** Pure deterministic resume rules (B5/B-G5): no Android, no model call. */
object ResumePlanner {
    const val MAX_CHIPS = 4
    const val INACTIVE_HOURS = 8L

    fun plan(input: ResumeInput): ResumeStrip? {
        if (input.lastUserId <= 0L) return null
        if (input.seenUserId == input.lastUserId) return null
        val inactiveMs = (input.now - input.lastUserAt).coerceAtLeast(0L)
        val hours = inactiveMs / 3_600_000L
        val minutes = (inactiveMs / 60_000L).coerceAtLeast(1L)
        val lastDate = Instant.ofEpochMilli(input.lastUserAt).atZone(input.zone).toLocalDate()
        if (hours < INACTIVE_HOURS && lastDate == input.today) return null
        val orderedTasks = input.tasks.sortedWith(
            compareBy<ResumeTask> { if (it.overdue) 0 else 1 }.thenBy { it.dueAt },
        )
        val chips = mutableListOf<ResumeChip>()
        for (t in orderedTasks) { if (chips.size >= MAX_CHIPS) break; chips += ResumeChip.Task(t.id, t.title) }
        for (h in input.habits) { if (chips.size >= MAX_CHIPS) break; chips += ResumeChip.Habit(h.id, h.title) }
        for (i in input.morningIdeas) { if (chips.size >= MAX_CHIPS) break; chips += ResumeChip.Idea(i) }
        if (input.dayPlan != null && chips.size < MAX_CHIPS) chips += ResumeChip.Plan(input.dayPlan.key)
        if (input.hasLists && chips.size < MAX_CHIPS) chips += ResumeChip.Lists
        if (chips.isEmpty()) return null
        return ResumeStrip(input.lastUserId, ResumeLine(hours, orderedTasks.size, input.habits.size, minutes), chips)
    }
}
