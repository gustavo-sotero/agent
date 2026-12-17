package com.past9.phoneaos

import com.past9.phoneaos.agent.NeedsYouAudit
import com.past9.phoneaos.agent.NeedsYouCandidate
import com.past9.phoneaos.agent.NeedsYouEmail
import com.past9.phoneaos.agent.NeedsYouEngine
import com.past9.phoneaos.triggers.EventInfo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure rules for the proactive "Precisa de você" audit: overdue tasks, calendar conflicts, unanswered email. */
class NeedsYouEngineTest {
    private val now = 1_800_000_000_000L

    @Test fun rulesFindEachKind() {
        val tasks = listOf(
            NeedsYouEngine.OverdueTask(1, "Pay rent", now - 7_200_000L),
            NeedsYouEngine.OverdueTask(2, "Future task", now + 60_000L),
        )
        val events = listOf(
            NeedsYouEngine.CalendarEvent("a", "Standup", now, now + 1_800_000L),
            NeedsYouEngine.CalendarEvent("b", "Interview", now + 900_000L, now + 3_600_000L),
            NeedsYouEngine.CalendarEvent("c", "Lunch", now + 7_200_000L, now + 9_000_000L),
        )
        val mail = listOf("m1" to "Can you confirm Friday?")
        val out = NeedsYouEngine.candidates(tasks, events, mail, now)
        assertEquals(1, out.count { it.kind == "overdue_task" })
        assertEquals(1, out.count { it.kind == "calendar_conflict" })
        assertEquals(1, out.count { it.kind == "unanswered_email" })
        assertTrue(out.any { it.key == "task:1" && it.title.contains("Pay rent") })
        assertTrue(out.any { it.key == "cal:a:b" })
        assertTrue(out.any { it.key == "mail:m1" })
    }

    @Test fun calendarConflictRespectsTravelTime() {
        val ev = listOf(
            NeedsYouEngine.CalendarEvent("a", "A", now, now + 3_600_000L),
            NeedsYouEngine.CalendarEvent("b", "B", now + 3_600_000L, now + 7_200_000L, travelMs = 1_800_000L),
        )
        assertTrue(NeedsYouEngine.calendarConflicts(ev).isNotEmpty())
        val enough = ev.map { it.copy(travelMs = 0) }
        assertTrue(NeedsYouEngine.calendarConflicts(enough).isEmpty())
    }

    @Test fun maxThreePerDayAndDedupe() {
        val many = (1..8).map { NeedsYouCandidate("task:$it", "overdue_task", "T$it") }
        val picked = NeedsYouEngine.forDay(many + many.first(), emptySet(), "2026-12-17")
        assertEquals(3, picked.size)
        assertEquals(3, picked.map { it.key }.toSet().size)
        assertEquals(1, NeedsYouEngine.forDay(many, setOf("task:1", "task:2"), "2026-12-17").size)
        assertTrue(NeedsYouEngine.forDay(many, setOf("task:1", "task:2", "task:3"), "2026-12-17").isEmpty())
        assertTrue(NeedsYouEngine.forDay(many.slice(0..0), emptySet(), "2026-12-17", mapOf("2026-12-17:task:1" to "resolved")).isEmpty())
    }

    @Test fun quietHoursDeferAndSnoozeResolvedKeysStayOut() {
        val c = (1..5).map { NeedsYouCandidate("task:$it", "overdue_task", "T$it") }
        assertTrue(NeedsYouEngine.forDay(c, emptySet(), "2026-12-17", quiet = true).isEmpty())
        assertTrue(NeedsYouEngine.forDay(c.slice(0..0), emptySet(), "2026-12-17", mapOf("2026-12-17:task:1" to "snoozed")).isEmpty())
        assertTrue(NeedsYouEngine.forDay(c.slice(0..0), emptySet(), "2026-12-17", mapOf("2026-12-17:task:1" to "dropped")).isEmpty())
        assertTrue(NeedsYouEngine.forDay(c.slice(0..0), emptySet(), "2026-12-17", mapOf("2026-12-17:task:1" to "resolved")).isEmpty())
    }

    @Test fun modelMayOnlyRankOrRewordExistingCandidates() {
        val c = listOf(NeedsYouCandidate("task:1", "overdue_task", "Old"), NeedsYouCandidate("task:2", "overdue_task", "Two"))
        val out = NeedsYouEngine.applyModel(c, """{"items":[{"key":"invented","title":"X"},{"key":"task:2","title":"Better title","why":"Because"}]}""")
        assertEquals(1, out.size); assertEquals("task:2", out[0].key); assertEquals("Better title", out[0].title)
        assertEquals(c.take(3), NeedsYouEngine.applyModel(c, "not json"))
        assertEquals(c.take(3), NeedsYouEngine.applyModel(c, null))
        assertEquals(c.take(3), NeedsYouEngine.applyModel(c, """{"items":[{"key":"invented","title":"X"}]}"""))
        assertTrue(NeedsYouEngine.rankPrompt(c).contains("task:1"))
        assertTrue(NeedsYouEngine.rankPrompt(c).contains("ONLY keys"))
    }

    @Test fun emailParserYieldsNoneWhenDisabledAndParsesThreads() {
        val parsed = NeedsYouEmail.parse(JSONObject().put("data", JSONObject().put("messages", org.json.JSONArray(listOf(
            JSONObject().put("threadId", "t1").put("subject", "Can you confirm?"),
            JSONObject().put("threadId", "t1").put("subject", "duplicate"),
            JSONObject().put("id", "t2").put("snippet", "Quick question"),
        )))))
        assertEquals(listOf("t1" to "Can you confirm?", "t2" to "Quick question"), parsed)
        assertTrue(NeedsYouEmail.parse(null).isEmpty())
        assertTrue(NeedsYouEmail.parse(JSONObject().put("error", "offline")).isEmpty())
    }

    @Test fun calendarTravelAndPrepComeFromSettingsAndOnlineEventsNeedNoTravel() {
        val raw = listOf(
            EventInfo(1, "On site", now + 3_600_000L, now + 7_200_000L),
            EventInfo(2, "Online", now + 9_000_000L, now + 10_800_000L, online = true),
            EventInfo(3, "All day", now, now + 86_400_000L, allDay = true),
            EventInfo(4, "Declined", now, now + 3_600_000L, declined = true),
        )
        val mapped = NeedsYouAudit.calendarEventsFrom(raw, travelMinutes = { if (it == 1L) 25 else 10 }, prepMinutes = { 20 })
        assertEquals(2, mapped.size)
        val site = mapped.first { it.id == "1" }
        assertEquals(25 * 60_000L, site.travelMs)
        assertEquals(20 * 60_000L, site.prepMs)
        val online = mapped.first { it.id == "2" }
        assertEquals(0L, online.travelMs)
        assertEquals(20 * 60_000L, online.prepMs)
        // Prep buffer alone can make two events conflict even when travel is zero.
        val withPrep = listOf(
            NeedsYouEngine.CalendarEvent("a", "A", now, now + 3_600_000L),
            NeedsYouEngine.CalendarEvent("b", "B", now + 3_600_000L, now + 7_200_000L, prepMs = 20 * 60_000L),
        )
        assertTrue(NeedsYouEngine.calendarConflicts(withPrep).isNotEmpty())
    }
}
