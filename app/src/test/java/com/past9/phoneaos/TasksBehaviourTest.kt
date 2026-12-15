package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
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
import org.junit.Assert.assertNull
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

    /** A draft now outlives the sheet on purpose, so each test starts from an empty store rather than the last one. */
    @org.junit.Before fun freshDrafts() {
        com.past9.phoneaos.data.DraftStore.openAt(java.io.File(RuntimeEnvironment.getApplication().cacheDir, "tasks-behaviour-${System.nanoTime()}"))
    }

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
    fun deletingTakesOneTapFromTheSheet() {
        var deleted = 0
        show(actions = TaskActions(onDelete = { deleted++ }))
        rule.onNodeWithText("Buy stamps").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).assertIsDisplayed()
        // Decision 7: a task can be put back by its Undo, so the sheet's own delete goes straight through.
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

    /** Decision 15: finished work is behind one filter, so the Open list answers "what is still waiting". */
    @Test
    fun aCompletedTaskIsOnlyUnderTheDoneFilter() {
        val finished = TaskRow(id = 9, title = "Send the invoice", status = "done", owner = "user", updatedAt = 1)
        show(more = listOf(finished))
        rule.onNodeWithText("Send the invoice").assertDoesNotExist()
        rule.onAllNodesWithText(str(R.string.tasks_done)).onFirst().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Send the invoice").assertExists()
    }

    /** The goal card lists the steps still open; the ones it counts as done stay behind the Done filter. */
    @Test
    fun aGoalCardShowsOnlyTheStepsStillOpen() {
        val goal = GoalRow(id = 1, title = "Move house")
        val open = TaskRow(id = 30, title = "Book the van", owner = "agent", goalId = 1)
        val done = TaskRow(id = 31, title = "Sign the lease", owner = "agent", goalId = 1, status = "done", updatedAt = 1)
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        TasksScreen(listOf(goal), tasks + open + done, TaskActions())
                    }
                }
            }
        }
        rule.onNodeWithText(str(R.string.tasks_tab_agent)).performClick()
        rule.onNodeWithText("Book the van").assertIsDisplayed()
        rule.onNodeWithText("Sign the lease").assertDoesNotExist()
        // The count on the card still reads the whole goal, so the progress does not shrink with the list.
        rule.onNodeWithText(str(R.string.tasks_goal_eyebrow, 1, 2)).assertIsDisplayed()
    }

    @Test
    fun searchFiltersToList() {
        show()
        rule.onNode(hasSetTextAction()).performTextInput("plumber")
        rule.onNodeWithText("Call the plumber").assertIsDisplayed()
        rule.onNodeWithText("Buy stamps").assertDoesNotExist()
    }

    /** D8: the reminder's snooze asks how long, through the app's one snooze sheet. */
    @Test
    fun snoozeInTheTaskSheetUsesTheSharedSheet() {
        var picked: Long? = null
        show(
            more = listOf(TaskRow(id = 3, title = "Water plants", owner = "user", reminder = "normal")),
            actions = TaskActions(onReminder = { _, _, minutes -> picked = minutes }),
        )
        rule.onNodeWithText("Water plants").performClick()
        rule.onAllNodesWithText(str(R.string.inbox_snooze)).onLast().performClick()
        rule.onNodeWithText(str(R.string.snooze_ten)).performClick()
        rule.onAllNodesWithText(str(R.string.snooze_save)).onLast().performClick()
        assertEquals(10L, picked)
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

    /** The estimate control can only write what the engine holds: five minutes to eight hours, in fives. */
    @Test
    fun estimateRejectsOutOfRange() {
        assertEquals(com.past9.phoneaos.ui.ESTIMATE_MIN, com.past9.phoneaos.ui.estimateStep(null, up = true))
        assertNull("down from no estimate stays none", com.past9.phoneaos.ui.estimateStep(null, up = false))
        assertNull("down from zero stays none", com.past9.phoneaos.ui.estimateStep(0, up = false))
        assertEquals(com.past9.phoneaos.ui.ESTIMATE_MAX, com.past9.phoneaos.ui.estimateStep(com.past9.phoneaos.ui.ESTIMATE_MAX, up = true))
        assertEquals(com.past9.phoneaos.ui.ESTIMATE_MAX, com.past9.phoneaos.ui.estimateStep(9_999, up = true))
        assertEquals(10, com.past9.phoneaos.ui.estimateStep(7, up = true))
        assertEquals(com.past9.phoneaos.ui.ESTIMATE_MIN, com.past9.phoneaos.ui.estimateStep(7, up = false))
        assertNull("the last step removes the estimate", com.past9.phoneaos.ui.estimateStep(com.past9.phoneaos.ui.ESTIMATE_MIN, up = false))
    }

    /** The prerequisite picker offers open steps only, never itself, and narrows as he types. */
    @Test
    fun prerequisitePickerStoresTaskId() {
        val tasks = listOf(
            com.past9.phoneaos.data.TaskRow(id = 1, title = "Fill the form", status = "todo", order = 1),
            com.past9.phoneaos.data.TaskRow(id = 2, title = "Send the form", status = "todo", order = 2),
            com.past9.phoneaos.data.TaskRow(id = 3, title = "Old form", status = "done", order = 3),
            com.past9.phoneaos.data.TaskRow(id = 4, title = "Buy stamps", status = "todo", order = 4),
        )
        val all = com.past9.phoneaos.ui.prereqChoices(tasks, selfId = 2, query = "")
        assertEquals(listOf(1L, 4L), all.map { it.id })
        val narrowed = com.past9.phoneaos.ui.prereqChoices(tasks, selfId = 2, query = "form")
        assertEquals(listOf(1L), narrowed.map { it.id })
        // Nothing matches: the sheet shows its empty state instead of every task.
        assertEquals(emptyList<Long>(), com.past9.phoneaos.ui.prereqChoices(tasks, selfId = 2, query = "zzz").map { it.id })
    }

    /** E3: notes the task already has arrive open; an empty note stays behind its row. */
    @Test
    fun notesArriveOpenOnlyWhenTheTaskHasOne() {
        sheet(TaskRow(id = 11, title = "Dentist", owner = "user", notes = "Bring the card"))
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNode(hasText("Bring the card") and hasSetTextAction()).performScrollTo().assertIsDisplayed()
    }

    /** E3: planning numbers are optional, so the sheet states them in one row and hides their controls by default. */
    @Test
    fun moreOptionsStayClosedWithDefaults() {
        sheet(TaskRow(id = 12, title = "Dentist", owner = "user"))
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithText(str(R.string.tasks_more_options)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.tasks_estimate)).assertDoesNotExist()
        rule.onNodeWithText(str(R.string.tasks_more_options)).performClick()
        rule.onNodeWithText(str(R.string.tasks_estimate)).performScrollTo().assertIsDisplayed()
    }

    /** E3: the reminder row states the contract that will really run, not a generic word. */
    @Test
    fun reminderRowStatesTheRealContract() {
        val row = TaskRow(id = 13, title = "Dentist", owner = "user", dueAt = dueSoon, reminder = "insistent")
        sheet(row)
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().assertIsDisplayed()
        // The row says something specific, never the "no reminder" line.
        rule.onNodeWithText(str(R.string.tasks_reminder_none)).assertDoesNotExist()
    }

    private val dueSoon = System.currentTimeMillis() + 3_600_000

    private fun sheet(task: TaskRow, actions: TaskActions = TaskActions()) {
        show(listOf(task), actions)
        rule.onNodeWithText(task.title).performClick()
    }

    /** A6: no due time means no reminder, with the reason and the action that fixes it, and Save refuses. */
    @Test
    fun reminderRequiresADueTime() {
        var saved: TaskRow? = null
        sheet(TaskRow(id = 7, title = "Ring the bank", owner = "user", reminder = "insistent"), TaskActions(onSave = { saved = it }))
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithText(str(R.string.tasks_reminder_needs_time)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.chat_save)).assertIsNotEnabled()
        assertEquals("nothing was written", null, saved)
    }

    /** A6/A7: the same sheet gates on the date, and a task that already has one is savable at once. */
    @Test
    fun reminderControlsStayUnavailableUntilATimeIsChosen() {
        sheet(TaskRow(id = 8, title = "Dentist", owner = "user"))
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithText(str(R.string.tasks_reminder_needs_time)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(str(R.string.chat_save)).assertIsNotEnabled()
    }

    @Test
    fun aTaskWithATimeIsSavableAndSaysNothingAboutNeedingOne() {
        sheet(TaskRow(id = 9, title = "Dentist", owner = "user", dueAt = System.currentTimeMillis() + 3_600_000))
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithText(str(R.string.tasks_reminder_needs_time)).assertDoesNotExist()
        rule.onNodeWithText(str(R.string.chat_save)).assertIsEnabled()
    }

    /** A6: the urgent switch is a field of the row, saved with everything else. */
    @Test
    fun urgentSwitchWritesTaskRow() {
        var saved: TaskRow? = null
        sheet(
            TaskRow(id = 9, title = "Dentist", owner = "user", dueAt = dueSoon, reminder = "insistent"),
            TaskActions(onSave = { saved = it }),
        )
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.svc_reminder_dnd_label_quiet)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.chat_save)).performClick()
        assertTrue("urgent is on the row", saved?.urgent == true)
        assertEquals("insistent", saved?.reminder)
    }

    /** A2/A7: one Save writes once, and no reminder is written behind it. */
    @Test
    fun taskSheetHasOneCommit() {
        var saves = 0
        var reminders = 0
        sheet(
            TaskRow(id = 10, title = "Dentist", owner = "user", dueAt = dueSoon),
            TaskActions(onSave = { saves++ }, onReminder = { _, _, _ -> reminders++ }),
        )
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-when").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.tasks_tomorrow)).performClick()
        rule.onNodeWithText(str(R.string.chat_save)).performClick()
        assertEquals(1, saves)
        assertEquals("no reminder written behind Save", 0, reminders)
    }

    /** A7: a new task is a whole row: every planning field leaves the draft with it. */
    @Test
    fun manualTaskRowPersistsEveryDraftField() {
        val at = System.currentTimeMillis() + 7_200_000
        val draft = com.past9.phoneaos.ui.TaskDraft(
            title = "  Renew licence  ", notes = " online ", dueAt = at, reminder = "insistent",
            reminderSound = "alarm", reminderMaxTries = 4, reminderRepeatMin = 10, reminderRingMs = 20_000,
            urgent = true, estimateMin = 45, difficulty = "hard", prereq = " papers ",
        )
        val row = draft.toNewRow()
        assertEquals("Renew licence", row.title)
        assertEquals("online", row.notes)
        assertEquals(at, row.dueAt)
        assertEquals("user", row.owner)
        assertEquals("todo", row.status)
        assertEquals("insistent", row.reminder)
        assertEquals("alarm", row.reminderSound)
        assertEquals(4, row.reminderMaxTries)
        assertEquals(10, row.reminderRepeatMin)
        assertEquals(20_000, row.reminderRingMs)
        assertTrue(row.urgent)
        assertEquals(45, row.estimateMin)
        assertEquals("hard", row.difficulty)
        assertEquals("papers", row.prereq)
        // The gate is the same for a new row as for an edit.
        assertTrue(draft.copy(dueAt = null).canCommit.not())
        assertTrue(draft.copy(reminder = "none", dueAt = null).canCommit)
    }

    /** A7: the creation sheet carries the same exact-time and planning controls. */
    @Test
    fun addSheetKeepsTheExactChosenTimeAndPlanningFields() {
        var added: TaskRow? = null
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        com.past9.phoneaos.ui.screens.AddTaskSheet({}, {}) { added = it }
                    }
                }
            }
        }
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("Renew licence")
        rule.onNodeWithTag("task-when").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.tasks_tomorrow)).performClick()
        rule.onNodeWithText(str(R.string.tasks_more_options)).performScrollTo().performClick()
        rule.onNodeWithContentDescription(str(R.string.tasks_estimate_more)).performScrollTo().performClick()
        rule.onNode(hasText(str(R.string.tasks_add_for, "").trim(), substring = true)).performClick()
        val at = java.time.Instant.ofEpochMilli(added!!.dueAt!!).atZone(java.time.ZoneId.systemDefault())
        assertEquals(java.time.LocalDate.now().plusDays(1), at.toLocalDate())
        assertEquals(java.time.LocalTime.of(9, 0), at.toLocalTime())
        assertEquals(com.past9.phoneaos.ui.ESTIMATE_MIN, added!!.estimateMin)
        assertEquals("Renew licence", added!!.title)
    }
}
