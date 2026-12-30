package com.past9.phoneaos.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ResumePlannerTest {
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 29)
    private val now = today.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private fun hoursAgo(h: Long) = now - h * 3_600_000L

    private fun input(
        lastAt: Long = hoursAgo(9), seen: Long? = null,
        tasks: List<ResumeTask> = listOf(ResumeTask(1, "Pay rent", true), ResumeTask(2, "Call Sam", false)),
        habits: List<ResumeHabit> = listOf(ResumeHabit(5, "Water")),
        ideas: List<String> = listOf("Plan the week"),
        plan: ResumePlan? = ResumePlan("2026-12-29"), lists: Boolean = true,
    ) = ResumeInput(1, lastAt, today, now, zone, tasks, habits, ideas, plan, lists, seen)

    @Test fun underEightHoursSameDayIsNull() {
        assertNull(ResumePlanner.plan(input(lastAt = hoursAgo(7))))
    }

    @Test fun eightHoursOrDayChangeProducesStripWithPriorityOrderAndCapFour() {
        val strip = ResumePlanner.plan(input())!!
        assertEquals(1L, strip.lastUserId)
        assertEquals(2, strip.line.taskCount)
        assertEquals(1, strip.line.habitCount)
        assertEquals(9L, strip.line.agoHours)
        assertEquals(4, strip.chips.size)
        assertEquals(ResumeChip.Task(1, "Pay rent"), strip.chips[0])
        assertEquals(ResumeChip.Task(2, "Call Sam"), strip.chips[1])
        assertEquals(ResumeChip.Habit(5, "Water"), strip.chips[2])
        assertEquals(ResumeChip.Idea("Plan the week"), strip.chips[3])
        // day changed even under 8h counts
        val yesterday = today.minusDays(1).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue(ResumePlanner.plan(input(lastAt = yesterday)) != null)
    }

    @Test fun seenSameWindowNoSourcesAndConditionalPlanLists() {
        assertNull(ResumePlanner.plan(input(seen = 1)))
        assertNull(ResumePlanner.plan(input(tasks = emptyList(), habits = emptyList(), ideas = emptyList(), plan = null, lists = false)))
        val noPlan = ResumePlanner.plan(input(plan = null, lists = false, tasks = listOf(ResumeTask(1, "T", false)), habits = emptyList(), ideas = emptyList()))!!
        assertEquals(listOf(ResumeChip.Task(1, "T")), noPlan.chips)
        val onlyLists = ResumePlanner.plan(input(tasks = emptyList(), habits = emptyList(), ideas = emptyList(), plan = null, lists = true))!!
        assertEquals(listOf(ResumeChip.Lists), onlyLists.chips)
        val withPlan = ResumePlanner.plan(input(tasks = emptyList(), habits = emptyList(), ideas = emptyList(), plan = ResumePlan("2026-12-29"), lists = true))!!
        assertEquals(listOf(ResumeChip.Plan("2026-12-29"), ResumeChip.Lists), withPlan.chips)
    }
}
