package com.past9.phoneaos

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.screens.CommitmentCard
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The two Home cards that promise a destination (audit C.8): the "working on" strip opens the goal it names, and the
 * commitment opens the calendar it was read from. A calendar read that failed says so instead of "nothing today".
 *
 * Proof boundary: a direct-composable UI proof over injected state and callbacks; it does not exercise the real
 * `MainActivity` route or navigation graph. End-to-end wiring is device-only (reliability batch 3 manual checks).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class HomeDestinationsTest {
    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun state(commitment: CommitmentCard? = null, failed: Boolean = false) = HomeState(
        agentName = "Your agent",
        userName = "Sam",
        status = AgentStatus(),
        goals = listOf(GoalRow(id = 41, title = "Move house")),
        tasks = listOf(TaskRow(id = 42, goalId = 41, title = "Book the van", status = "doing", createdAt = now)),
        nextCommitment = commitment,
        commitmentFailed = failed,
        now = now,
    )

    @Test fun theWorkingOnStripOpensTheGoalItNames() {
        RuntimeEnvironment.setQualifiers("w390dp-h1400dp-xxhdpi")
        var opened: GoalRow? = null
        rule.setContent { AppTheme { HomeScreen(state(), HomeActions(onGoal = { opened = it })) } }
        rule.onNodeWithText("Move house").performClick()
        assertEquals(41L, opened?.id)
    }

    @Test fun theCommitmentCardOpensTheCalendar() {
        RuntimeEnvironment.setQualifiers("w390dp-h1400dp-xxhdpi")
        var opened = 0
        var tasks = 0
        rule.setContent {
            AppTheme {
                HomeScreen(
                    state(commitment = CommitmentCard("Dentist", now + 3_600_000L, "Leave in 20 min", 60)),
                    HomeActions(onNextCommitment = { opened++ }, onTasks = { tasks++ }),
                )
            }
        }
        rule.onNodeWithText("Dentist").performClick()
        assertEquals(1, opened)
        assertEquals(0, tasks)
    }

    @Test fun aFailedCalendarReadIsNotAnEmptyDay() {
        RuntimeEnvironment.setQualifiers("w390dp-h1400dp-xxhdpi")
        var opened = 0
        var reloads = 0
        rule.setContent {
            AppTheme {
                HomeScreen(
                    state(failed = true),
                    HomeActions(onNextCommitment = { opened++ }, onReloadCommitment = { reloads++ }),
                )
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.home_commitment_failed)).assertExists()
        rule.onNodeWithText(ctx.getString(R.string.home_commitment_none)).assertDoesNotExist()
        // The failed card offers the read again, and that is the action the button runs.
        rule.onNodeWithText(ctx.getString(R.string.ui_retry)).performClick()
        assertEquals(1, reloads)
        assertEquals(0, opened)
    }
}
