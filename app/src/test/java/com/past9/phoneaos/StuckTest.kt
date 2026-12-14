package com.past9.phoneaos

import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.Stuck
import com.past9.phoneaos.system.StuckHelper
import com.past9.phoneaos.system.StuckKind
import com.past9.phoneaos.triggers.RunEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StuckTest {
    private val now = 1_800_000_000_000L

    private fun focus(state: String, startedAt: Long, pausedAt: Long? = null) = FocusSessionRow(
        id = 1, label = "Deep work", plannedMin = 25, startedAt = startedAt, state = state, pausedAt = pausedAt,
    )

    private fun snoozed(until: Long) = InboxItemRow(
        id = 2, source = "notification", sourceRef = "x", title = "Message", receivedAt = now - 86_400_000,
        state = "snoozed", snoozedUntil = until, createdAt = now - 86_400_000,
    )

    private fun routine(id: Long = 3) = TriggerRow(
        id = id, name = "Morning", kind = "daily", spec = "09:00", prompt = "brief me", createdAt = now - 3 * 86_400_000,
    )

    private fun scan(
        focus: FocusSessionRow? = null,
        inbox: List<InboxItemRow> = emptyList(),
        routines: List<TriggerRow> = emptyList(),
        ledger: (Long) -> RunEntry? = { null },
        lastDue: (TriggerRow, Long) -> Long? = { _, _ -> null },
        helpers: List<StuckHelper> = emptyList(),
        live: Set<Long> = emptySet(),
        move: (Long) -> Long = { 0L },
    ) = Stuck.scan(now, focus, inbox, routines, ledger, lastDue, helpers, live, move)

    @Test fun aRunningFocusPastItsEndIsStuck() {
        val start = now - 40 * 60_000L
        val found = scan(focus = focus("running", start))
        assertEquals(listOf(StuckKind.FOCUS), found.map { it.kind })
        assertEquals(start + 25 * 60_000L, found.single().at)
    }

    @Test fun aPausedFocusIsStuckOnlyAfterTwelveHours() {
        assertTrue(scan(focus = focus("paused", now - 20 * 3_600_000L, pausedAt = now - 11 * 3_600_000L)).isEmpty())
        assertEquals(StuckKind.FOCUS,
            scan(focus = focus("paused", now - 20 * 3_600_000L, pausedAt = now - 13 * 3_600_000L)).single().kind)
    }

    @Test fun aSnoozePastItsGraceIsStuck() {
        assertTrue(scan(inbox = listOf(snoozed(now - 5 * 60_000L))).isEmpty())
        assertEquals(StuckKind.SNOOZE, scan(inbox = listOf(snoozed(now - 11 * 60_000L))).single().kind)
    }

    @Test fun aRoutineParkedAfterItsLastTryIsStuck() {
        val entry = RunEntry(0L, "running", now - 11 * 60_000L, 2)
        val found = scan(routines = listOf(routine()), ledger = { entry })
        assertEquals(StuckKind.ROUTINE, found.single().kind)
        assertEquals(3L, found.single().id)
    }

    @Test fun aRoutineStillOwedIsNotStuck() {
        val entry = RunEntry(0L, "done", now - 11 * 60_000L, 1)
        val due = now - 3 * 3_600_000L
        assertTrue(scan(routines = listOf(routine()), ledger = { entry }, lastDue = { _, _ -> due }).isEmpty())
    }

    @Test fun aDisabledRoutineIsNeverStuck() {
        val off = routine().copy(enabled = false)
        val entry = RunEntry(0L, "running", now - 11 * 60_000L, 2)
        assertTrue(scan(routines = listOf(off), ledger = { entry }).isEmpty())
    }

    @Test fun aHelperWithoutALiveJobForThirtyMinutesIsStuck() {
        val h = StuckHelper(4, "Browser helper", "working", now - 3_600_000L, now - 20 * 60_000L)
        assertTrue(scan(helpers = listOf(h)).isEmpty())
        assertEquals(StuckKind.HELPER,
            scan(helpers = listOf(h), move = { now - 31 * 60_000L }).single().kind)
        assertTrue(scan(helpers = listOf(h), live = setOf(4L), move = { now - 31 * 60_000L }).isEmpty())
    }

    @Test fun aRunningFocusBeforeItsEndIsNotStuck() {
        assertTrue(scan(focus = focus("running", now - 24 * 60_000L)).isEmpty())
    }

    @Test fun aParkedRoutineIsNotStuckBeforeItsLastTryOrWhileTheClaimIsFresh() {
        val firstTry = RunEntry(0L, "running", now - 60 * 60_000L, 1)
        assertTrue(scan(routines = listOf(routine()), ledger = { firstTry }).isEmpty())
        val fresh = RunEntry(0L, "running", now - 5 * 60_000L, 2)
        assertTrue(scan(routines = listOf(routine()), ledger = { fresh }).isEmpty())
    }

    @Test fun aTimedRoutineWhoseSlotWasMissedForHoursIsStuck() {
        val due = now - 3 * 3_600_000L
        val done = RunEntry(due, "done", now - 4 * 3_600_000L, 1)
        val found = scan(routines = listOf(routine()), ledger = { done }, lastDue = { _, _ -> due })
        assertEquals(listOf(StuckKind.ROUTINE), found.map { it.kind })
        assertEquals(due, found.single().at)
        val recent = now - 30 * 60_000L
        assertTrue(scan(routines = listOf(routine()), ledger = { RunEntry(recent, "done", now - 4 * 3_600_000L, 1) },
            lastDue = { _, _ -> recent }).isEmpty())
    }

    @Test fun aHealthySetOfInputsHasNothingToRepair() {
        assertTrue(scan(
            focus = focus("running", now - 5 * 60_000L),
            inbox = listOf(snoozed(now + 3_600_000L)),
            routines = listOf(routine().copy(lastRunAt = now - 60_000L)),
            lastDue = { _, _ -> now - 3_600_000L },
            helpers = listOf(StuckHelper(4, "Browser helper", "working", now - 3_600_000L, now - 60_000L)),
            live = setOf(4L),
        ).isEmpty())
    }

    @Test fun theOldestProblemComesFirst() {
        val found = scan(
            focus = focus("running", now - 40 * 60_000L),
            inbox = listOf(snoozed(now - 20 * 60_000L)),
        )
        assertEquals(listOf(StuckKind.SNOOZE, StuckKind.FOCUS), found.map { it.kind })
    }
}
