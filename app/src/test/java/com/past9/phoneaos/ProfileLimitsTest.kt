package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.ui.screens.HomeState
import com.past9.phoneaos.ui.screens.ProfileActions
import com.past9.phoneaos.ui.screens.ProfileRange
import com.past9.phoneaos.ui.screens.ProfileScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Profile's silent cuts are said out loud: three goals plus See all, and six About pages of the whole. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class ProfileLimitsTest {
    @get:Rule val rule = createComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val now = 1_800_000_000_000L
    private val goals = (1L..8L).map { GoalRow(it, "Goal $it") }
    private val home = HomeState("Nova", "Sam", AgentStatus(false, "", 0), emptyList(), goals, emptyList(), emptyList(), now = now)
    private val about = (1L..6L).map { MemoryRow(it, "Memory $it", "Body $it", pinned = it == 1L) }

    private fun screen(actions: ProfileActions, onRange: (ProfileRange) -> Unit = {}) {
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ProfileScreen(home, about, actions, memoryTotal = 12, memoryInRange = 4, range = ProfileRange.MONTH, onRange = onRange)
                }
            }
        }
    }

    @Test fun sixGoalCutIsDisclosedAndExpandable() {
        var seeAll = false
        var allMemory = false
        screen(ProfileActions(onGoals = { seeAll = true }, onMemory = { allMemory = true }))
        // Three of eight open goals are shown, and the cut is said with a way to see the rest.
        rule.onNodeWithText(ctx.getString(R.string.profile_goals_shown, 3, 8)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.profile_goals_see_all)).performClick()
        assertTrue(seeAll)
        // About shows six of the twelve pages and opens the full list.
        rule.onNodeWithText(ctx.getString(R.string.profile_about_of, 6, 12)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.profile_all)).performClick()
        assertTrue(allMemory)
    }

    @Test fun aMemoryRowOpensItsPage() {
        var opened: Long? = null
        screen(ProfileActions(onOpenMemory = { opened = it }))
        rule.onNodeWithText("Memory 2").performClick()
        assertEquals(2L, opened)
    }

    @Test fun statsOfferOneSevenThirtyAndAllWithTheirExplanation() {
        var picked: ProfileRange? = null
        screen(ProfileActions(), onRange = { picked = it })
        rule.onNodeWithText(ctx.getString(R.string.profile_range_1d)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.profile_range_7d)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.profile_range_30d)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.profile_stats_range, ctx.getString(R.string.profile_range_month))).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.profile_range_1d)).performClick()
        assertEquals(ProfileRange.DAY, picked)
    }

    @Test fun theRangedMemoryCountIsTheOneShown() {
        screen(ProfileActions())
        // 4 in the last 30 days of 12 all time: the memories tile says 4, not the all-time total.
        rule.onNodeWithText("4").assertIsDisplayed()
    }
}
