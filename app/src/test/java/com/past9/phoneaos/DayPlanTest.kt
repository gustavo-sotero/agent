package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.plan.DayPlan
import com.past9.phoneaos.triggers.EventInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The greedy day packer: commitments, buffers, order and what does not fit. */
class DayPlanTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private val day = LocalDate.of(2026, 11, 24)
    private val minute = 60_000L

    private fun at(hour: Int, min: Int = 0): Long =
        day.atTime(hour, min).atZone(zone).toInstant().toEpochMilli()

    private fun task(
        id: Long,
        title: String,
        minutes: Int? = 25,
        priority: String = "normal",
        due: Long? = null,
        order: Int = 0,
        status: String = "todo",
    ) = TaskRow(
        id = id, title = title, owner = "user", status = status,
        priority = priority, estimateMin = minutes, dueAt = due, order = order,
        createdAt = 0, updatedAt = 0,
    )

    private fun propose(tasks: List<TaskRow>, events: List<EventInfo> = emptyList(), now: Long = 0L, buffer: Int = 10) =
        DayPlan.propose(tasks, events, day, LocalTime.of(9, 0), LocalTime.of(18, 0), buffer, 25, zone, now)

    private fun meeting(id: Long, title: String, from: Int, to: Int) =
        EventInfo(id = id, title = title, begin = at(from), end = at(to))

    @Test fun fillsFreeWindowsAroundTwoMeetings() {
        val p = propose(
            listOf(task(1, "A", 30), task(2, "B", 60), task(3, "C", 45)),
            listOf(meeting(10, "Standup", 10, 11), meeting(11, "Review", 14, 15)),
        )
        assertEquals(3, p.blocks.size)
        assertTrue(p.blocks.zipWithNext().all { (a, b) -> a.end + 10 * minute <= b.start })
        for (block in p.blocks) {
            assertTrue(block.start >= at(9))
            assertTrue(block.end <= at(18))
            assertTrue(block.end <= at(10) || block.start >= at(11))
            assertTrue(block.end <= at(14) || block.start >= at(15))
        }
    }

    @Test fun deterministicForTheSameInput() {
        val tasks = listOf(task(1, "A", 30), task(2, "B", 60), task(3, "C", 45))
        val events = listOf(meeting(10, "Standup", 10, 11), meeting(11, "Review", 14, 15))
        assertEquals(propose(tasks, events), propose(tasks, events))
    }

    @Test fun highPriorityWithADueDateComesFirst() {
        val p = propose(
            listOf(task(1, "Later", 30), task(2, "Now", 30, priority = "high", due = at(12))),
        )
        assertEquals(2L, p.blocks.first().taskId)
    }

    @Test fun oversizedTaskGoesToNaoCabeWithAReason() {
        val p = DayPlan.propose(
            listOf(task(9, "Whole book", 480)),
            emptyList(), day, LocalTime.of(10, 0), LocalTime.of(12, 0), 10, 25, zone, 0,
        )
        assertTrue(p.blocks.isEmpty())
        assertEquals(1, p.naoCabe.size)
        assertEquals(480, p.naoCabe.single().neededMin)
        assertEquals(120, p.naoCabe.single().windowMin)
    }

    @Test fun bufferSitsBetweenTwoBlocks() {
        val p = propose(listOf(task(1, "A", 30), task(2, "B", 30)))
        assertEquals(p.blocks[0].end + 10 * minute, p.blocks[1].start)
    }

    @Test fun thePastIsNotScheduled() {
        val p = propose(listOf(task(1, "A", 30)), now = at(13))
        assertTrue(p.blocks.single().start >= at(13))
    }

    @Test fun aLaterFreeWindowDoesNotHideAnEarlierOne() {
        // 9:00-9:30 is free, then a meeting until 10:00, then the big window. A long task takes the
        // big window, and the short one must still come back to the 30-minute gap instead of "not fit".
        val p = DayPlan.propose(
            listOf(task(1, "Long", 60), task(2, "Huge", 400), task(3, "Quick", 20)),
            listOf(meeting(10, "Morning", 9, 10).copy(begin = at(9, 30))),
            day, LocalTime.of(9, 0), LocalTime.of(18, 0), 10, 25, zone, 0,
        )
        assertEquals(listOf("Quick", "Long", "Huge"), p.blocks.sortedBy { it.start }.map { it.title })
        assertEquals(at(9), p.blocks.first { it.title == "Quick" }.start)
        assertTrue(p.naoCabe.isEmpty())
    }

    @Test fun anOversizedTaskDoesNotStarveTheSmallerOnes() {
        // One free window of 30 minutes (9:00-9:30) because the meeting takes the rest of the day.
        val meeting = EventInfo(id = 10, title = "Long", begin = at(9, 30), end = at(18))
        val p = DayPlan.propose(
            listOf(task(1, "Whole morning", 60), task(2, "Quick", 10)),
            listOf(meeting), day, LocalTime.of(9, 0), LocalTime.of(18, 0), 10, 25, zone, 0,
        )
        assertEquals(listOf("Quick"), p.blocks.map { it.title })
        assertEquals(listOf("Whole morning"), p.naoCabe.map { it.task.title })
    }

    @Test fun doneAndBlockedTasksAreLeftOut() {
        val p = propose(listOf(task(1, "Done", 30, status = "done"), task(2, "Blocked", 30, status = "blocked")))
        assertTrue(p.blocks.isEmpty())
        assertTrue(p.naoCabe.isEmpty())
    }
}
