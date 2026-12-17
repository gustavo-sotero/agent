package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.past9.phoneaos.ui.AppDrawerContent
import com.past9.phoneaos.ui.NavCounts
import com.past9.phoneaos.ui.TopLevelRoutes
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every route the shell knows has a drawer row, and every one of them is reachable on a 360 dp phone: the list is
 * longer than the viewport on purpose, so the column scrolls (audit C.8, C.16).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
class DrawerReachTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()

    private fun s(id: Int) = app.getString(id)

    /** The label each row draws for a route; nothing here needs the navigation graph. */
    private val labels = mapOf(
        "chat" to s(R.string.ui_nav_chat),
        "home" to s(R.string.date_today),
        "inbox" to s(R.string.inbox_title),
        "focus" to s(R.string.focus_title),
        "places" to s(R.string.places_title),
        "people" to s(R.string.people_title),
        "notifications" to s(R.string.notif_title),
        "approvals" to s(R.string.approvals_title),
        "tasks" to s(R.string.ui_nav_tasks),
        "calendar" to s(R.string.calendar_title),
        "lists" to s(R.string.lists_title),
        "habits" to s(R.string.ui_nav_habits),
        "memory" to s(R.string.ui_nav_memory),
        "routines" to s(R.string.ui_nav_routines),
        "agents" to s(R.string.agents_title),
        "activity" to s(R.string.ui_nav_activity),
        "browser" to s(R.string.ui_nav_browser),
        "connections" to s(R.string.ui_nav_connections),
        "settings" to s(R.string.ui_nav_settings),
    )

    private fun show(current: String? = "home", name: String = "Your agent", counts: NavCounts = NavCounts()) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent(name, counts, current) { }
                }
            }
        }
    }

    @Test fun everyRouteHasALabelToLookFor() {
        // A route with no label here would silently escape the reach test below.
        assertEquals(TopLevelRoutes.sorted(), labels.keys.sorted())
    }

    @Test fun primaryRowsAndSettingsAreVisibleWithoutScrolling() {
        show()
        listOf("chat", "home", "inbox", "tasks", "settings").forEach { route ->
            rule.onNodeWithTag("drawer-row-$route").assertIsDisplayed()
        }
    }

    @Test fun bothGroupsAreIndependentAndEveryRowIsReachable() {
        show()
        rule.onNodeWithTag("drawer-group-day").performClick()
        rule.waitForIdle()
        listOf("calendar", "lists", "habits", "focus", "places", "people", "notifications", "approvals").forEach { route ->
            rule.onNodeWithTag("drawer-row-$route").performScrollTo().assertIsDisplayed()
        }
        rule.onNodeWithTag("drawer-group-agent").performScrollTo().performClick()
        rule.waitForIdle()
        listOf("memory", "routines", "agents", "activity", "browser", "connections").forEach { route ->
            rule.onNodeWithTag("drawer-row-$route").performScrollTo().assertIsDisplayed()
        }
        // Opening the agent group left the day group open.
        rule.onNodeWithTag("drawer-row-calendar").performScrollTo().assertIsDisplayed()
    }

    @Test fun currentRouteGroupOpensAutomatically() {
        show(current = "calendar")
        rule.waitForIdle()
        rule.onNodeWithTag("drawer-row-habits").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(s(R.string.ui_drawer_agent)).assertExists()
        rule.onNodeWithTag("drawer-row-memory").assertDoesNotExist()
    }

    @Test fun collapsedDayHeaderShowsApprovalsCountOnlyWhenPositive() {
        show(counts = NavCounts(approvals = 3))
        rule.onNodeWithTag("drawer-group-day").assertIsDisplayed()
        rule.onNodeWithText("3").assertIsDisplayed()
        rule.onAllNodesWithText("3").assertCountEquals(1)
    }

    @Test fun collapsedDayHeaderHidesZeroApprovalsAndAgentHasNoAggregate() {
        show(counts = NavCounts(approvals = 0))
        rule.onNodeWithTag("drawer-group-day").assertIsDisplayed()
        rule.onNodeWithTag("drawer-group-agent").assertExists()
        rule.onAllNodesWithText("0").assertCountEquals(0)
    }

    @Test fun routeChangeOpensCurrentGroupWithoutClosingTheOther() {
        val current = androidx.compose.runtime.mutableStateOf("home")
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent("Your agent", NavCounts(), current.value) { }
                }
            }
        }
        rule.onNodeWithTag("drawer-group-agent").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("drawer-row-memory").performScrollTo().assertIsDisplayed()
        rule.runOnUiThread { current.value = "habits" }
        rule.waitForIdle()
        rule.onNodeWithTag("drawer-row-habits").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("drawer-row-memory").performScrollTo().assertIsDisplayed()
    }

    private fun assertEquals(expected: Any?, actual: Any?) = org.junit.Assert.assertEquals(expected, actual)
}
