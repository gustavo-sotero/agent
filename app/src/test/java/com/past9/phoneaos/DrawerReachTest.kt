package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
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
        "home" to s(R.string.home_tab_home),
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
        "activity" to s(R.string.ui_nav_activity),
        "browser" to s(R.string.ui_nav_browser),
        "connections" to s(R.string.ui_nav_connections),
        "settings" to s(R.string.ui_nav_settings),
    )

    private fun show(current: String? = "home", name: String = "Your agent") {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent(name, NavCounts(), current) { }
                }
            }
        }
    }

    @Test fun everyRouteHasALabelToLookFor() {
        // A route with no label here would silently escape the reach test below.
        assertEquals(TopLevelRoutes.sorted(), labels.keys.sorted())
    }

    @Test fun everyDrawerRowIsReachableOnAShortPhone() {
        show()
        labels.values.forEach { label ->
            rule.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
    }

    private fun assertEquals(expected: Any?, actual: Any?) = org.junit.Assert.assertEquals(expected, actual)
}
