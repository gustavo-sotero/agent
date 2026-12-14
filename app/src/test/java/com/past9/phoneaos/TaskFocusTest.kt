package com.past9.phoneaos

import com.past9.phoneaos.ui.screens.NeedTarget
import com.past9.phoneaos.ui.screens.TaskFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Home→Tasks hand-off reaches a Tasks screen that is already composed, and is consumed once. */
class TaskFocusTest {
    @Test
    fun openDeliversTheTaskAndConsumesIt() {
        TaskFocus.open(NeedTarget.Task(taskId = 7, agentTab = false))
        assertEquals(7L, TaskFocus.id.value)
        TaskFocus.consume(7)
        assertNull(TaskFocus.id.value)
    }

    @Test
    fun theAgentTabRidesWithTheTask() {
        TaskFocus.open(NeedTarget.Task(taskId = 9, agentTab = true))
        val taken = TaskFocus.take()
        assertEquals(9L, taken?.taskId)
        assertEquals(true, taken?.agentTab)
    }

    @Test
    fun consumingAnotherTaskLeavesThisOneAlone() {
        TaskFocus.open(NeedTarget.Task(taskId = 4, agentTab = false))
        TaskFocus.consume(5)
        assertEquals(4L, TaskFocus.id.value)
        TaskFocus.consume(4)
    }
}
