package com.past9.phoneaos

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.screens.HomeActions
import com.past9.phoneaos.ui.screens.HomeScreen
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.junit.Assert.assertTrue

/** Home is four blocks and nothing else: needs, next commitment, three to-dos, last answer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class HomeBlocksTest {
    @get:Rule val composeRule = createComposeRule()

    @Before fun tallPhone() { RuntimeEnvironment.setQualifiers("w390dp-h1400dp-xxhdpi") }

    private val now = System.currentTimeMillis()

    /** A day with one of everything, including the notifications and people the old Home used to draw. */
    private fun sample(notifApps: Int = 0) = HomeState(
        agentName = "Your agent",
        userName = "Sam",
        status = AgentStatus(),
        items = listOf(
            ChatItem(1, "question", "Which colour for the cover?", JSONObject().put("options", org.json.JSONArray(listOf("Blue", "Green"))).toString(), now),
            ChatItem(2, "agent", "The quote is ready to send.", "{}", now + 1),
        ),
        tasks = listOf(TaskRow(id = 11, title = "Renew the car licence", dueAt = now + 3_600_000L, createdAt = now)),
        notifications24h = 1,
        notifApps = notifApps,
        now = now,
    )

    @Test fun homeRendersExactlyFourBlocks() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        composeRule.setContent { AppTheme { HomeScreen(sample(notifApps = 1), HomeActions()) } }
        listOf(R.string.home_needs_you, R.string.home_next_commitment, R.string.home_todos, R.string.home_latest)
            .forEach { composeRule.onNodeWithText(ctx.getString(it).uppercase()).assertExists() }
        // The five sections that left: goals/coming by text, People by its header, the mini-apps row and the notifications row by tag/key.
        listOf(R.string.home_goals, R.string.home_coming).forEach { composeRule.onNodeWithText(ctx.getString(it).uppercase()).assertDoesNotExist() }
        composeRule.onNodeWithText("People").assertDoesNotExist()
        composeRule.onNodeWithTag("miniapps").assertDoesNotExist()
        composeRule.onNodeWithText(ctx.resources.getQuantityString(R.plurals.home_notifs_today, 1, 1)).assertDoesNotExist()
    }

    @Test fun todosHeaderSaysTheCountAndKeepsOneMenu() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        composeRule.setContent { AppTheme { HomeScreen(sample(), HomeActions()) } }
        val said = ctx.resources.getQuantityString(R.plurals.home_todos_open, 1, 1)
        composeRule.onNodeWithContentDescription(said).assertExists()
        // One control, not two text buttons: both destinations wait in its menu.
        composeRule.onNodeWithText(ctx.getString(R.string.home_open_focus)).assertDoesNotExist()
        composeRule.onNodeWithTag("home-todos-menu").performClick()
        composeRule.onNodeWithText(ctx.getString(R.string.home_open_focus)).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_all)).assertExists()
    }

    // Home is a row of the sidebar now: it opens the drawer and carries no Back arrow. The header rule is covered by
    // ChatHeaderAndComposerTest (homeNeedsNoArrowOfItsOwn, aTopLevelScreenOpensTheDrawer).

    @Test fun focusSwitchShowsOnlyTheFirstEligibleStep() {
        val tasks = listOf(
            TaskRow(id = 21, title = "Open the boxes", owner = "user", status = "todo", order = 1, createdAt = 0, updatedAt = 0),
            TaskRow(id = 22, title = "Fill the shelves", owner = "user", status = "todo", order = 2, createdAt = 0, updatedAt = 0),
        )
        composeRule.setContent { AppTheme { HomeScreen(HomeState(now = now, tasks = tasks, focusNextOnly = true), HomeActions()) } }
        composeRule.onNodeWithText("Open the boxes").assertExists()
        composeRule.onNodeWithText("Fill the shelves").assertDoesNotExist()
    }

    @Test fun anEmptyDayOffersThePlannerAndKeepsTheOtherBlocks() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        composeRule.setContent { AppTheme { HomeScreen(HomeState(now = now), HomeActions()) } }
        composeRule.onNodeWithText(ctx.getString(R.string.home_commitment_none)).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_plan_my_day)).assertExists()
        listOf(R.string.home_next_commitment, R.string.home_todos)
            .forEach { composeRule.onNodeWithText(ctx.getString(it).uppercase()).assertExists() }
        composeRule.onNodeWithText(ctx.getString(R.string.home_need_nothing)).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_latest).uppercase()).assertDoesNotExist()
    }

    /** D6: a tap target, not a hidden gesture, is the way into every card's sheet. */
    @Test fun everyHomeCardHasVisibleMore() {
        val tasks = listOf(
            TaskRow(id = 31, title = "Renew the car licence", owner = "user", createdAt = now),
            TaskRow(id = 32, title = "Book the venue", owner = "agent", status = "blocked", blocker = "The site wants your ID", createdAt = now),
        )
        val items = listOf(ChatItem(41, "question", "Which colour for the cover?", JSONObject().put("options", org.json.JSONArray(listOf("Blue", "Green"))).toString(), now))
        composeRule.setContent { AppTheme { HomeScreen(HomeState(items = items, tasks = tasks, now = now), HomeActions()) } }
        // The question card, the blocked step and the to-do each keep a visible More.
        assertTrue(composeRule.onAllNodesWithContentDescription("More").fetchSemanticsNodes().size >= 3)
    }

    /** D6: the checkbox says what it does and to which task. */
    @Test fun taskCheckboxHasAccessibleName() {
        val tasks = listOf(TaskRow(id = 51, title = "Renew the car licence", owner = "user", createdAt = now))
        composeRule.setContent { AppTheme { HomeScreen(HomeState(tasks = tasks, now = now), HomeActions()) } }
        composeRule.onNodeWithContentDescription("Mark Renew the car licence done").assertExists()
    }

    /** A.5: the page ends with the day in numbers and a quick way to add a task. */
    @Test fun digestAndQuickCaptureCloseThePage() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        composeRule.setContent { AppTheme { HomeScreen(sample(), HomeActions()) } }
        composeRule.onNodeWithText(ctx.getString(R.string.home_digest).uppercase()).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_capture)).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_digest_tasks)).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_digest_overdue)).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_digest_habits)).assertExists()
        composeRule.onNodeWithText(ctx.getString(R.string.home_digest_next)).assertExists()
    }

    /** Step 24: the way to add a task is above the page's numbers, not below them. */
    @Test fun theAddTaskButtonSitsAboveTheDay() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        composeRule.setContent { AppTheme { HomeScreen(sample(), HomeActions()) } }
        val addTop = composeRule.onNodeWithText(ctx.getString(R.string.home_capture)).fetchSemanticsNode().boundsInRoot.top
        val digestTop = composeRule.onNodeWithText(ctx.getString(R.string.home_digest).uppercase()).fetchSemanticsNode().boundsInRoot.top
        assertTrue("the add-task button is below the digest", addTop < digestTop)
    }

    /** Step 24 at a real phone height: the add control is above the numbers and on screen without scrolling. */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xxhdpi")
    fun theAddTaskButtonIsOnScreenAtPhoneHeight() {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        val ctx: Context = ApplicationProvider.getApplicationContext()
        composeRule.setContent { AppTheme { HomeScreen(sample(), HomeActions()) } }
        composeRule.onNodeWithText(ctx.getString(R.string.home_capture)).assertIsDisplayed()
    }

    /** D6: two of N is said out loud, and Show all widens it. */
    @Test fun needsShowTheExactCountAndShowAll() {
        val items = (1..7).map { ChatItem(it.toLong(), "question", "Question $it?", "{}", now + it) }
        composeRule.setContent { AppTheme { HomeScreen(HomeState(items = items, now = now), HomeActions()) } }
        composeRule.onNodeWithText("Showing 2 of 7").assertExists()
        composeRule.onNodeWithText(ctx().getString(R.string.home_show_all)).performClick()
        composeRule.onNodeWithText("Showing 7 of 7").assertExists()
        composeRule.onNodeWithText(ctx().getString(R.string.home_show_fewer)).assertExists()
    }

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()
}
