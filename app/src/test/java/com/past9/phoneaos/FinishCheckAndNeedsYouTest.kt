package com.past9.phoneaos

import com.past9.phoneaos.agent.FinishCheck
import com.past9.phoneaos.agent.NeedsYouCandidate
import com.past9.phoneaos.agent.NeedsYouEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinishCheckAndNeedsYouTest {
    @Test fun finishCheckGatesAndParsesConservatively() {
        assertFalse(FinishCheck.enabled(true, routine = false, toolCalls = 6))
        assertTrue(FinishCheck.enabled(true, routine = false, toolCalls = 7))
        assertTrue(FinishCheck.enabled(true, routine = true, toolCalls = 0))
        assertFalse(FinishCheck.enabled(false, routine = true, toolCalls = 99))
        assertEquals("continue", FinishCheck.verdict("Continue.\nbecause"))
        assertEquals("blocked", FinishCheck.verdict("BLOCKED"))
        assertEquals("done", FinishCheck.verdict("garbage"))
        assertEquals("done", FinishCheck.verdict(null))
        assertNotNull(FinishCheck.continuePrompt("continue", 2))
        assertNull(FinishCheck.continuePrompt("continue", 0))
        assertNull(FinishCheck.continuePrompt("done", 5))
        assertTrue(FinishCheck.instruction((1..10).map { "step $it" }).contains("step 10"))
        assertFalse(FinishCheck.instruction((1..10).map { "step $it" }).contains("step 1\n"))
    }

    @Test fun needsYouCandidatesRulesAndCap() {
        val now = 1_000_000_000L
        val tasks = listOf(NeedsYouEngine.OverdueTask(1, "Pay rent", now - 7_200_000L), NeedsYouEngine.OverdueTask(2, "Later", now + 10_000))
        val events = listOf(NeedsYouEngine.CalendarEvent("a", "Standup", now, now + 1_800_000L), NeedsYouEngine.CalendarEvent("b", "Interview", now + 900_000L, now + 3_600_000L), NeedsYouEngine.CalendarEvent("c", "Lunch", now + 7_200_000L, now + 9_000_000L))
        val mail = listOf("m1" to "Can you confirm Friday?")
        val c = NeedsYouEngine.candidates(tasks, events, mail, now)
        assertEquals(1, c.count { it.kind == "overdue_task" })
        assertEquals(1, c.count { it.kind == "calendar_conflict" })
        assertEquals(1, c.count { it.kind == "unanswered_email" })
        assertEquals(3, NeedsYouEngine.candidates((1..8).map { NeedsYouEngine.OverdueTask(it.toLong(), "T$it", now - it) }, emptyList(), emptyList(), now).size.coerceAtMost(3))
    }

    @Test fun modelOnlyRewritesExistingCandidatesAndNeverInvents() {
        val c = listOf(NeedsYouCandidate("task:1", "overdue_task", "Old"), NeedsYouCandidate("task:2", "overdue_task", "Two"))
        val out = NeedsYouEngine.applyModel(c, """{"items":[{"key":"invented","title":"X"},{"key":"task:2","title":"Better title","why":"Because"}]}""")
        assertEquals(1, out.size); assertEquals("task:2", out[0].key); assertEquals("Better title", out[0].title)
        assertEquals(c.take(3), NeedsYouEngine.applyModel(c, "not json"))
        assertEquals(c.take(3), NeedsYouEngine.applyModel(c, null))
    }

    @Test fun dayCapQuietHoursAndSnoozeRespected() {
        val c = (1..5).map { NeedsYouCandidate("task:$it", "overdue_task", "T$it") }
        assertEquals(3, NeedsYouEngine.forDay(c, emptySet(), "2026-12-17").size)
        assertTrue(NeedsYouEngine.forDay(c, emptySet(), "2026-12-17", quiet = true).isEmpty())
        assertEquals(1, NeedsYouEngine.forDay(c, setOf("task:1", "task:2"), "2026-12-17").size)
        assertTrue(NeedsYouEngine.forDay(c, setOf("task:1", "task:2", "task:3"), "2026-12-17").isEmpty())
        assertEquals(listOf("task:2", "task:3"), NeedsYouEngine.forDay(c, emptySet(), "2026-12-17", mapOf("2026-12-17:task:1" to "resolved")).map { it.key }.take(2))
        assertTrue(NeedsYouEngine.forDay(c.take(1), emptySet(), "2026-12-17", mapOf("2026-12-17:task:1" to "snoozed")).isEmpty())
    }
}
