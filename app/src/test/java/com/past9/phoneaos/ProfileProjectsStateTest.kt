package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.remote.ProjectRow
import com.past9.phoneaos.remote.ProjectsApi
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.NewChatChoice
import com.past9.phoneaos.ui.screens.ProfileActions
import com.past9.phoneaos.ui.screens.ProfileProjectError
import com.past9.phoneaos.ui.screens.ProfileProjectErrorKind
import com.past9.phoneaos.ui.screens.ProfileProjects
import com.past9.phoneaos.ui.screens.ProjectsSection
import com.past9.phoneaos.ui.screens.profileGoals
import com.past9.phoneaos.ui.screens.profileStats
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ranged Profile stats and the computer's projects: Loading is not empty, a failure keeps its rows, and Retry/Details. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class ProfileProjectsStateTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Test fun stepsAndMemoriesUseTheirLastUpdateWhileGoalsAndRoutinesAreCurrent() {
        val tasks = listOf(
            TaskRow(1, 1, "Recent step", status = "done", owner = "agent", updatedAt = now - 2 * day),
            TaskRow(2, 1, "Old step", status = "done", owner = "agent", updatedAt = now - 40 * day),
            TaskRow(3, 2, "A user task", status = "done", owner = "user", updatedAt = now - day),
            TaskRow(4, 1, "Still doing", status = "doing", owner = "agent", updatedAt = now - day),
        )
        val goals = listOf(GoalRow(1, "Open one"), GoalRow(2, "Open two"), GoalRow(3, "Achieved", status = "achieved"))
        val routines = listOf(TriggerRow(1, "On", "daily", "07:00", "Brief", enabled = true), TriggerRow(2, "Off", "daily", "08:00", "Brief", enabled = false))
        val month = profileStats(goals, tasks, routines, memories = 4, from = now - 30 * day)
        assertEquals("open goals are current", 2, month.goals)
        assertEquals("only the agent's done work inside the window", 1, month.steps)
        assertEquals(4, month.memories)
        assertEquals("enabled routines are current", 1, month.routines)
        val all = profileStats(goals, tasks, routines, memories = 12, from = 0)
        assertEquals("all time counts every done step", 2, all.steps)
        assertEquals(12, all.memories)
        val week = profileStats(goals, tasks, routines, memories = 1, from = now - 7 * day)
        assertEquals(1, week.steps)
    }

    @Test fun theGoalHelperShowsThreeBlockedFirst() {
        val goals = (1L..5L).map { GoalRow(it, "Goal $it") }
        val tasks = listOf(TaskRow(1, 5, "Blocked step", status = "blocked", owner = "agent"))
        val shown = profileGoals(goals, tasks)
        assertEquals(3, shown.size)
        assertEquals("the blocked goal comes first", 5L, shown.first().id)
    }

    private fun section(projects: ProfileProjects) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { ProjectsSection(projects, ProfileActions()) }
                }
            }
        }
    }

    @Test fun aFailedListKeepsItsRowsAndOffersRetryAndOptInDetails() {
        val rows = listOf(ProjectRow("a", "Garden plan", chats = listOf("pc1")), ProjectRow("b", "Tax return"))
        val api = ProjectsApi { _, _ -> null }
        section(ProfileProjects(api, rows, loaded = true, error = ProfileProjectError(ProfileProjectErrorKind.RPC, "socket closed")))
        rule.onNodeWithText("Garden plan").assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.proj_error_rpc)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.ui_retry)).assertIsDisplayed()
        rule.onNodeWithText("socket closed").assertDoesNotExist()
        rule.onNodeWithText(ctx.getString(R.string.proj_details)).performClick()
        rule.onNodeWithText("socket closed").assertIsDisplayed()
    }

    @Test fun aStartChatFailureKeepsTheNewChatSheetOpen() {
        var dismissed = false
        val api = ProjectsApi { method, _ -> if (method == "data.upsert") throw com.past9.phoneaos.remote.RpcException("Computer went away") else null }
        val projects = ProfileProjects(api, listOf(ProjectRow("a", "Garden plan", chats = emptyList())), loaded = true)
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        NewChatChoice(projects, ProfileActions(), onDismiss = { dismissed = true })
                    }
                }
            }
        }
        rule.onNodeWithText("Garden plan").performClick()
        rule.waitForIdle()
        assertFalse("the sheet stays open on a failure", dismissed)
        rule.onNodeWithText(ctx.getString(R.string.proj_error_rpc)).assertIsDisplayed()
    }
}
