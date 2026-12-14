package com.past9.phoneaos.tasks

import com.past9.phoneaos.data.TaskRow
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sheet's sentences come from fields only: what the row proves, and an honest unknown for what it does not. */
class TaskExplainTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private fun at(day: Int, hour: Int = 9): Long = LocalDateTime.of(2026, 1, day, hour, 0).atZone(zone).toInstant().toEpochMilli()

    @Test fun aPlainTaskSaysItsStateAndThatTheOriginWasNotRecorded() {
        val facts = explain(TaskRow(id = 1, title = "Water the plants"), at(10), zone)
        assertEquals(listOf(ExplainFact.State("todo"), ExplainFact.OriginUnknown), facts)
    }

    @Test fun theOrderIsStateDueReminderRepeatBlockerOrigin() {
        val task = TaskRow(
            id = 2, title = "Pills", status = "doing", dueAt = at(10), blocker = "Waiting for the prescription",
            reminder = "insistent", reminderRepeatMin = 7, repeatRule = "daily", source = "routine",
        )
        val kinds = explain(task, at(10, 12), zone).map { it::class.simpleName }
        assertEquals(listOf("State", "Due", "Reminder", "Repeat", "Blocked", "Origin"), kinds)
    }

    @Test fun aDueDateInAPastDayIsLateButOneLaterTodayIsNot() {
        val due = at(10)
        val late = explain(TaskRow(dueAt = due, title = "x"), at(11), zone).filterIsInstance<ExplainFact.Due>().single()
        assertEquals(ExplainFact.Due(due, true), late)
        val today = explain(TaskRow(dueAt = due, title = "x"), at(10, 20), zone).filterIsInstance<ExplainFact.Due>().single()
        assertEquals(ExplainFact.Due(due, false), today)
    }

    @Test fun aSilentTaskHasNoReminderFactAndANonRepeatingOneHasNoRepeatFact() {
        val facts = explain(TaskRow(title = "x", reminder = "none", repeatRule = "none"), at(10), zone)
        assertTrue(facts.none { it is ExplainFact.Reminder })
        assertTrue(facts.none { it is ExplainFact.Repeat })
    }

    @Test fun aReminderWithoutAGapReportsZero() {
        val fact = explain(TaskRow(title = "x", reminder = "gentle", dueAt = at(10)), at(10), zone).filterIsInstance<ExplainFact.Reminder>().single()
        assertEquals(ExplainFact.Reminder("gentle", 0), fact)
    }

    @Test fun anUnknownRuleIsNotAFactAndAnUnrecognisedSourceIsNotAnOrigin() {
        val facts = explain(TaskRow(title = "x", repeatRule = "fortnightly", source = "carrier-pigeon"), at(10), zone)
        assertTrue(facts.none { it is ExplainFact.Repeat })
        assertEquals(ExplainFact.OriginUnknown, facts.last())
    }

    @Test fun theOriginCarriesItsOpaqueReference() {
        val fact = explain(TaskRow(title = "x", source = "inbox", sourceRef = "42"), at(10), zone).last()
        assertEquals(ExplainFact.Origin("inbox", "42"), fact)
    }
}
