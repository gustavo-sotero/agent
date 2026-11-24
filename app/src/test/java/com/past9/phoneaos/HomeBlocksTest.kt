package com.past9.phoneaos

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
}
