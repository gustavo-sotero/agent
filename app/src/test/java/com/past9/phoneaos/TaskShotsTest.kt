package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.ReminderStateRow
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.tools.breakdown.ProposedStep
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.cards.StepProposalCard
import com.past9.phoneaos.ui.screens.AddTaskSheet
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TaskSheet
import com.past9.phoneaos.ui.screens.TasksScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The reminder block in both task sheets, light and dark, so a clipped chip is visible before a phone sees it. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class TaskShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) = shotAfter(name, {}, content)

    /** A scene that only shows its point after an interaction: run [then] once the sheet has settled, then capture. */
    private fun shotAfter(name: String, then: () -> Unit, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1200)
        then()
        rule.mainClock.advanceTimeBy(1200)
        rule.onRoot().captureRoboImage(File("build/design/task-$name-${if (dark) "dark" else "light"}.png").path)
    }

    private fun str(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

    /** A design shot the plan names exactly: build/design/<name>-<theme>.png. */
    private fun designShot(name: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1200)
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    private val task = TaskRow(id = 12, title = "Take the pills", owner = "user",
        dueAt = System.currentTimeMillis() + 3_600_000, reminder = ReminderEscalation.INSISTENT, urgent = true)

    @Test fun taskSheetWhileEscalating() = shot("sheet") {
        TaskSheet(task, TaskActions(), ReminderStateRow(taskId = 12, dueAt = task.dueAt!!, tries = 2,
            nextAt = System.currentTimeMillis() + 120_000)) {}
    }

    @Test fun tasksListWithSearchFiltersAndALateTask() = shot("list") {
        val late = TaskRow(id = 1, title = "Send the deposit", owner = "user", dueAt = System.currentTimeMillis() - 86_400_000)
        val open = TaskRow(id = 2, title = "Call the plumber", owner = "user", dueAt = System.currentTimeMillis())
        val done = TaskRow(id = 3, title = "Book the van", owner = "user", status = "done", updatedAt = System.currentTimeMillis())
        TasksScreen(goals = emptyList(), tasks = listOf(late, open, done), actions = TaskActions())
    }

    @Test fun addTaskSheetWithReminderChoice() = shot("add") {
        AddTaskSheet({}, {}) { _ -> }
    }

    /** The sheet's second face: the fields that make a task editable from the list. */
    @Test fun taskSheetInEditMode() = shotAfter("edit", then = {
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
    }) {
        TaskSheet(task, TaskActions()) {}
    }

    /** Deleting asks first, and the question says the deletion cannot be taken back. */
    @Test fun taskSheetDeleteConfirmation() = shotAfter("delete", then = {
        rule.onNodeWithText(task.title).performClick()
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText(str(R.string.routines_delete)).performClick()
    }) {
        TasksScreen(goals = emptyList(), tasks = listOf(task), actions = TaskActions())
    }

    /** Writing then clearing the title is what makes the hint appear: a primary button that is off says why. */
    @Test fun addTaskSheetWithAnEmptyTitle() = shotAfter("add-invalid", then = {
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("a")
        rule.onAllNodes(hasSetTextAction())[0].performTextClearance()
    }) {
        AddTaskSheet({}, {}) { _ -> }
    }

    /** The done list never renders the whole history: it says how many of the total it is showing. */
    @Test fun tasksDoneSectionShowsTheTotal() = shotAfter("done", then = {
        rule.onNodeWithText(str(R.string.tasks_done)).performClick()
    }) {
        val done = (1L..35L).map { TaskRow(id = it, title = "Finished $it", owner = "user", status = "done", updatedAt = it) }
        TasksScreen(goals = emptyList(), tasks = done, actions = TaskActions())
    }

    /** The step proposal: every step with its estimate and difficulty, and the three answers. */
    @Test fun breakdownCardProposal() = designShot("breakdown-card") {
        StepProposalCard("Move house", listOf(
            ProposedStep("Book the van", 10, "easy", ""),
            ProposedStep("Pack the kitchen", 45, "medium", "Book the van"),
            ProposedStep("Move the boxes", 30, "hard", "Pack the kitchen"),
        ), {})
    }

    /** One step at a time: only the next eligible step, with the way to see the rest. */
    @Test fun tasksNextOnlyMode() = designShot("tasks-next-only") {
        val goal = GoalRow(id = 7, title = "Move house", why = "New place by December")
        val steps = listOf(
            TaskRow(id = 71, goalId = 7, title = "Book the van", owner = "user", order = 0, estimateMin = 10, difficulty = "easy"),
            TaskRow(id = 72, goalId = 7, title = "Pack the kitchen", owner = "user", order = 1, estimateMin = 45, difficulty = "medium", prereq = "Book the van"),
            TaskRow(id = 73, goalId = 7, title = "Move the boxes", owner = "user", order = 2, estimateMin = 30, difficulty = "hard", prereq = "Pack the kitchen"),
        )
        TasksScreen(goals = listOf(goal), tasks = steps, actions = TaskActions(), nextOnly = true)
    }
}
