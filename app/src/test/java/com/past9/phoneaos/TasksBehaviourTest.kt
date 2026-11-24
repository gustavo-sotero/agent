package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TasksScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The list's behaviour: a tap opens, only the box ticks, deleting asks, search and the done window work. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class TasksBehaviourTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    private val tasks = listOf(
        TaskRow(id = 1, title = "Buy stamps", notes = "At the post office", owner = "user"),
        TaskRow(id = 2, title = "Call the plumber", owner = "user"),
    )

    private fun show(more: List<TaskRow> = emptyList(), actions: TaskActions = TaskActions()) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        TasksScreen(listOf(GoalRow(id = 1, title = "Move house")), tasks + more, actions)
                    }
                }
            }
        }
    }

    @Test
    fun tappingTheRowOpensTheSheetAndOnlyTheBoxTicks() {
        var toggled = 0
        show(actions = TaskActions(onToggle = { toggled++ }))
        rule.onNodeWithText("Buy stamps").performClick()
        // The sheet shows the notes, and nothing was ticked.
        rule.onNodeWithText(str(R.string.tasks_mark_done)).assertIsDisplayed()
        assertEquals(0, toggled)
    }

    @Test
    fun deletingAsksFirst() {
        var deleted = 0
        show(actions = TaskActions(onDelete = { deleted++ }))
        rule.onNodeWithText("Buy stamps").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.routines_delete)).performClick()
        rule.onNodeWithText(str(R.string.tasks_delete_line)).assertIsDisplayed()
        assertEquals(0, deleted)
        rule.onNodeWithText(str(R.string.routines_delete)).performClick()
        assertEquals(1, deleted)
    }

    @Test
    fun tappingTheBoxCompletes() {
        var toggled = 0
        show(actions = TaskActions(onToggle = { toggled++ }))
        // Only the box ticks a task (the tab buttons are toggleable too, but they are outside the list).
        rule.onAllNodes(isToggleable() and hasAnyAncestor(hasScrollToNodeAction())).onFirst().performClick()
        assertEquals(1, toggled)
    }

    @Test
    fun searchFiltersToList() {
        show()
        rule.onNode(hasSetTextAction()).performTextInput("plumber")
        rule.onNodeWithText("Call the plumber").assertIsDisplayed()
        rule.onNodeWithText("Buy stamps").assertDoesNotExist()
    }

    @Test
    fun searchKeepsTheDueOrder() {
        val now = System.currentTimeMillis()
        show(more = listOf(
            TaskRow(id = 20, title = "Alpha report", owner = "user", dueAt = now + 86_400_000L),
            TaskRow(id = 21, title = "Beta report", owner = "user", dueAt = now),
        ))
        rule.onNode(hasSetTextAction()).performTextInput("report")
        // Soonest first, no matter what was typed.
        val alpha = rule.onNodeWithText("Alpha report").fetchSemanticsNode().boundsInRoot.top
        val beta = rule.onNodeWithText("Beta report").fetchSemanticsNode().boundsInRoot.top
        assertTrue("the sooner task is above the later one", beta < alpha)
    }

    @Test
    fun showMoreKeepsTheTotal() {
        val done = (10L..44L).map { TaskRow(id = it, title = "Done $it", status = "done", owner = "user", updatedAt = it) }
        show(more = done)
        rule.onNodeWithText(str(R.string.tasks_done)).performClick()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(str(R.string.home_more, 5)))
        // The window and its total are both on screen; the growth itself is pinned by nextWindowStopsAtTotal.
        rule.onNodeWithText(str(R.string.home_more, 5)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_done_count, 30, 35)).assertIsDisplayed()
        val rows = rule.onNode(hasScrollToNodeAction()).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.CollectionInfo].rowCount
        // 30 rows, the section header and the "more" row: the history is not rendered all at once.
        assertEquals(32, rows)
    }

    @Test
    fun showMoreAddsThirty() {
        val done = (10L..79L).map { TaskRow(id = it, title = "Done $it", status = "done", owner = "user", updatedAt = it) }
        show(more = done)
        rule.onNodeWithText(str(R.string.tasks_done)).performClick()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(str(R.string.home_more, 40)))
        // The floating add button covers the bottom-right corner of the list, so a touch tap can land on it:
        // invoke the button's own action instead of injecting a finger at its centre.
        rule.onNode(hasClickAction() and hasText(str(R.string.home_more, 40))).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        // One tap rendered the next thirty: 60 of 70, ten still behind the button. The tail is composed only once
        // the list is scrolled there, so jump to the last row before reading it.
        rule.onNodeWithText(str(R.string.home_more, 40)).assertDoesNotExist()
        rule.onNode(hasScrollToNodeAction()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollToIndex) { it(61) }
        rule.onNodeWithText(str(R.string.tasks_done_count, 60, 70)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.home_more, 10)).assertIsDisplayed()
    }
}
