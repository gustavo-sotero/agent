package com.past9.phoneaos

import com.past9.phoneaos.data.FocusSessionRow
import com.past9.phoneaos.focus.FocusPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusPlanTest {

    private fun session(minutes: Int = 25, at: Long = 0) =
        FocusSessionRow(label = "estudo", plannedMin = minutes, startedAt = at, state = "running", completedMin = 0)

    @Test fun pausedTimeDoesNotCount() {
        val s = FocusSessionRow(label = "estudo", plannedMin = 25, startedAt = 0, state = "running", completedMin = 0)
        val paused = FocusPlan.pause(s, at = 5 * 60_000)
        val resumed = FocusPlan.resume(paused, at = 10 * 60_000)
        // 5 min before the pause + 10 min from 10 to 20; the 5 paused minutes do not count.
        assertEquals(15, FocusPlan.elapsedMin(resumed, now = 20 * 60_000))
    }

    @Test fun clampKeepsFiveToOneTwenty() {
        assertEquals(5, FocusPlan.clamp(1))
        assertEquals(120, FocusPlan.clamp(999))
    }

    @Test fun pauseFreezesTheRemainingTime() {
        val paused = FocusPlan.pause(session(), at = 10 * 60_000)
        val at20 = FocusPlan.state(paused, now = 20 * 60_000)
        assertEquals("paused", at20.phase)
        assertEquals(15 * 60_000L, at20.remainingMs)
        assertEquals(10, at20.elapsedMin)
    }

    @Test fun expireFinishesWithThePlannedMinutes() {
        val expired = FocusPlan.expire(session(), at = 25 * 60_000)
        assertEquals("done", expired.state)
        assertEquals(25, expired.completedMin)
        assertEquals(25 * 60_000L, expired.endedAt)
        assertNull(expired.pausedAt)
        assertEquals(0L, FocusPlan.state(expired, now = 40 * 60_000).remainingMs)
    }

    @Test fun stopWithoutAnOutcomeIsAbandonedAndKeepsTheElapsedMinutes() {
        val stopped = FocusPlan.stop(session(), at = 8 * 60_000, outcome = null)
        assertEquals("abandoned", stopped.state)
        assertEquals(8, stopped.completedMin)
        assertEquals(8 * 60_000L, stopped.endedAt)
    }

    @Test fun stopWithAnOutcomeIsDone() {
        val stopped = FocusPlan.stop(session(), at = 8 * 60_000, outcome = "advanced", note = "first chapter")
        assertEquals("done", stopped.state)
        assertEquals(8, stopped.completedMin)
        assertEquals("advanced", stopped.outcome)
        assertEquals("first chapter", stopped.note)
    }

    @Test fun startClampsTheSizeAndKeepsTheTask() {
        val row = FocusPlan.start("estudo", minutes = 1, at = 1_000, taskId = 9)
        assertEquals(5, row.plannedMin)
        assertEquals(9L, row.taskId)
        assertEquals("running", row.state)
        assertEquals("", FocusPlan.start("   ", 25, at = 0).label)
    }

    @Test fun presetsKeepTheSizesWithoutABreakAlarm() {
        assertEquals(listOf(25 to 5, 50 to 10), FocusPlan.presets)
    }

    @Test fun aFinishedSessionNeverMovesAgain() {
        val done = FocusPlan.expire(session(), at = 25 * 60_000)
        assertEquals(done, FocusPlan.expire(done, at = 30 * 60_000))
        assertEquals(done, FocusPlan.pause(done, at = 30 * 60_000))
        assertEquals(done, FocusPlan.stop(done, at = 30 * 60_000, outcome = "advanced"))
    }
}
