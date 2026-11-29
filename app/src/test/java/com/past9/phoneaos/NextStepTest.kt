package com.past9.phoneaos

import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.NextStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which step a goal shows next, and that a deleted step never renumbers the rest. */
class NextStepTest {

    @Test fun blockedStepIsNotNext() {
        val tasks = listOf(
            TaskRow(id = 1, title = "a", status = "todo", prereq = "comprar caixas", order = 0),
            TaskRow(id = 2, title = "b", status = "todo", prereq = "", order = 1),
        )
        assertEquals("b", NextStep.pick(tasks)!!.title)
    }

    @Test fun deletingAStepKeepsTheOthersInOrder() {
        val a = TaskRow(id = 1, title = "a", status = "done", order = 0)
        val c = TaskRow(id = 3, title = "c", status = "todo", order = 2)
        // "b" (order 1) was deleted; the gap must not hide "c".
        assertEquals("c", NextStep.pick(listOf(a, c))!!.title)
        assertEquals(listOf(0, 2), listOf(a.order, c.order))
    }

    @Test fun theDonePrerequisiteUnlocksTheNextStep() {
        val pack = TaskRow(id = 2, title = "Pack", status = "done", order = 1)
        val move = TaskRow(id = 3, title = "Move", status = "todo", prereq = "pack", order = 2)
        assertEquals("Move", NextStep.pick(listOf(move, pack))!!.title)
    }

    @Test fun blockedAndDoneStepsAreSkipped() {
        val blocked = TaskRow(id = 1, title = "blocked", status = "blocked", order = 0)
        val done = TaskRow(id = 2, title = "done", status = "done", order = 1)
        assertNull(NextStep.pick(listOf(blocked, done)))
    }

    @Test fun aRowWithAnUnmetPrerequisiteReadsBlocked() {
        val a = TaskRow(id = 1, title = "a", status = "todo", prereq = "comprar caixas", order = 0)
        val shown = NextStep.shown(a, listOf(a))
        assertEquals("blocked", shown.status)
        assertEquals("comprar caixas", shown.blocker)
        assertEquals("todo", a.status)
    }

    @Test fun aFinishedRowIsNeverRereadAsBlocked() {
        val a = TaskRow(id = 1, title = "a", status = "done", prereq = "comprar caixas", order = 0)
        assertTrue(NextStep.shown(a, listOf(a)) === a)
    }
}
