package com.past9.phoneaos

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.past9.phoneaos.ui.AppDrawerContent
import com.past9.phoneaos.ui.AppShell
import com.past9.phoneaos.ui.ChatRoute
import com.past9.phoneaos.ui.NavCounts
import com.past9.phoneaos.ui.goShell
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The shell's contract, exercised over a real nav graph built from the same routes: the chat opens the app, the back
 * key from a screen lands on the chat, a screen switch keeps what it leaves intact, and the notice host is mounted
 * once, outside the graph.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ShellTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var nav: NavHostController
    private lateinit var drawer: androidx.compose.material3.DrawerState

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    /** A three-route graph that mirrors the app's: the chat underneath, the home screen holding saveable state. */
    private fun showShell() {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    nav = rememberNavController()
                    val route = nav.currentBackStackEntryAsState().value?.destination?.route
                    drawer = rememberDrawerState(DrawerValue.Closed)
                    AppShell(
                        agentName = "Agent", counts = NavCounts(), current = route,
                        onGo = { r -> nav.goShell(r, route) },
                        drawer = drawer,
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            Row {
                                TextButton(onClick = { nav.goShell("home", route) }) { Text("to home") }
                                TextButton(onClick = { nav.goShell("tasks", route) }) { Text("to tasks") }
                            }
                            NavHost(nav, startDestination = ChatRoute, modifier = Modifier.weight(1f)) {
                                composable(ChatRoute) { Text("CHAT") }
                                composable("home") {
                                    var count by rememberSaveable { mutableIntStateOf(0) }
                                    Column {
                                        Text("HOME")
                                        TextButton(onClick = { count++ }) { Text("inc") }
                                        Text("count $count")
                                    }
                                }
                                composable("tasks") { Text("TASKS") }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun chatRouteIsStillTheStringChat() {
        // system/ChatOnScreen.kt compares this literal, and four features read it: renaming it silently buzzes the phone.
        assertEquals("chat", ChatRoute)
    }

    @Test
    fun drawerMarksTheCurrentRoute() {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent("Agent", NavCounts(), current = "tasks", onGo = {})
                }
            }
        }
        val app = RuntimeEnvironment.getApplication()
        rule.onNodeWithText(app.getString(R.string.ui_nav_tasks)).assertIsSelected()
        rule.onNodeWithText(app.getString(R.string.ui_nav_memory)).assertIsNotSelected()
    }

    @Test
    fun theDrawerReachesEveryTopLevelPlace() {
        // No tab bar: the sidebar is the only way around, so the chat and the home have to be rows of it.
        var tapped: String? = null
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent("Agent", NavCounts(), current = ChatRoute, onGo = { tapped = it })
                }
            }
        }
        val app = RuntimeEnvironment.getApplication()
        rule.onNodeWithText(app.getString(R.string.ui_nav_chat)).assertIsSelected()
        rule.onNodeWithText(app.getString(R.string.home_tab_home)).performClick()
        rule.runOnUiThread { assertEquals("home", tapped) }
    }

    /** The destination's text, but only once it is really on screen: a screen change animates the old one out. */
    private fun awaitShown(text: String) {
        rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().any { it.boundsInRoot.height > 0f } }
    }

    @Test
    fun chatIsTheStartDestination() {
        showShell()
        awaitShown("CHAT")
        rule.onNodeWithText("CHAT").assertIsDisplayed()
        rule.onNodeWithText("HOME").assertDoesNotExist()
    }

    @Test
    fun backFromAScreenLandsOnChat() {
        showShell()
        rule.onNodeWithText("to tasks").performClick()
        awaitShown("TASKS")
        // The system back button, the way the user presses it.
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        awaitShown("CHAT")
        rule.onNodeWithText("CHAT").assertIsDisplayed()
    }

    @Test
    fun switchingScreensKeepsTheOtherScreenState() {
        showShell()
        rule.onNodeWithText("to home").performClick()
        awaitShown("HOME")
        rule.onNodeWithText("inc").performClick()
        rule.onNodeWithText("inc").performClick()
        rule.onNodeWithText("count 2").assertIsDisplayed()
        rule.onNodeWithText("to tasks").performClick()
        awaitShown("TASKS")
        rule.onNodeWithText("to home").performClick()
        awaitShown("HOME")
        // Not re-created from scratch: the screen came back where it was left.
        rule.onNodeWithText("count 2").assertIsDisplayed()
    }

    @Test
    fun theSidebarReturnsToTheChat() {
        // The chat is the one destination the drawer's first row and every "back to the chat" button reach; going back
        // to it must leave the screen it was on and land there (this is the path that did nothing on the phone).
        showShell()
        rule.onNodeWithText("to tasks").performClick()
        awaitShown("TASKS")
        rule.runOnUiThread { nav.goShell(ChatRoute, nav.currentBackStackEntry?.destination?.route) }
        awaitShown("CHAT")
        rule.onNodeWithText("CHAT").assertIsDisplayed()
        // The chat is the top of the stack, not a second copy of it: back from here leaves the app.
        rule.runOnUiThread { assertEquals(ChatRoute, nav.currentBackStackEntry?.destination?.route) }
    }

    @Test
    fun backClosesTheDrawerInsteadOfNavigating() {
        // On the phone, back with the sidebar open navigated the page underneath and left the sheet over the chat.
        showShell()
        rule.onNodeWithText("to tasks").performClick()
        awaitShown("TASKS")
        rule.runOnUiThread { kotlinx.coroutines.runBlocking { drawer.snapTo(DrawerValue.Open) } }
        rule.waitForIdle()
        rule.runOnUiThread { assertEquals(DrawerValue.Open, drawer.currentValue) }
        // The drawer is really composed before the key arrives: the sheet's own row is on screen.
        rule.onNodeWithText("Agent").assertIsDisplayed()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitUntil(5_000) { drawer.currentValue == DrawerValue.Closed }
        // The page underneath did not move: the drawer took the key.
        rule.runOnUiThread { assertEquals("tasks", nav.currentBackStackEntry?.destination?.route) }
    }

    @Test
    fun theNoticeClearsTheFabBand() {
        // On the phone the notice shared its band with the Tasks FAB and a tap on "Undo" opened "New to-do" instead.
        assertEquals(99.dp, com.past9.phoneaos.ui.noticeClearance("tasks", 3.dp))
        assertEquals(99.dp, com.past9.phoneaos.ui.noticeClearance("memory", 3.dp))
        assertEquals(99.dp, com.past9.phoneaos.ui.noticeClearance("routines", 3.dp))
        // A screen without a FAB keeps the notice right above the gesture inset; a three-button bar makes it taller.
        assertEquals(15.dp, com.past9.phoneaos.ui.noticeClearance("home", 3.dp))
        assertEquals(60.dp, com.past9.phoneaos.ui.noticeClearance("home", 48.dp))
        // The button's band wins wherever it is taller than the inset, and the inset adds to it: the FAB's own
        // position depends on the scaffold, so the notice never trusts it to be above the navigation bar.
        assertEquals(144.dp, com.past9.phoneaos.ui.noticeClearance("tasks", 48.dp))
        // The chat is the one screen with an input at its bottom edge: a notice must not sit on the composer.
        assertEquals(87.dp, com.past9.phoneaos.ui.noticeClearance("chat", 3.dp))
        assertEquals(132.dp, com.past9.phoneaos.ui.noticeClearance("chat", 48.dp))
    }
}
