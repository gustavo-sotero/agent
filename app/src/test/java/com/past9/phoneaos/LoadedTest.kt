package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.past9.phoneaos.ui.Loaded


import com.past9.phoneaos.ui.rememberLoad
import com.past9.phoneaos.ui.screens.ConnectionsActions
import com.past9.phoneaos.ui.screens.ConnectionsScreen
import com.past9.phoneaos.ui.screens.ConnectionsState
import com.past9.phoneaos.ui.screens.MemoryListState
import com.past9.phoneaos.ui.screens.MemoryQueryState
import com.past9.phoneaos.ui.screens.MemoryScreen
import com.past9.phoneaos.ui.screens.NotificationsActions
import com.past9.phoneaos.ui.screens.NotificationsScreen
import com.past9.phoneaos.ui.screens.PeopleActions
import com.past9.phoneaos.ui.screens.PeopleScreen
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.CompletableDeferred


import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A screen that is still reading says so; it never claims to be empty. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class LoadedTest {
    @get:Rule val compose = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test
    fun theReadGoesLoadingThenReady() {
        val gate = CompletableDeferred<String?>()
        var seen: Loaded<String> = Loaded.Loading
        compose.setContent {
            AppTheme(dark = false) { seen = rememberLoad(Unit) { gate.await() } }
        }
        compose.waitForIdle()
        assertTrue(seen is Loaded.Loading)
        gate.complete("value")
        compose.waitUntil(5_000) { seen is Loaded.Ready }
        assertTrue((seen as Loaded.Ready).value == "value")
    }

    @Test
    fun aNullResultIsAbsent() {
        var absent: Loaded<String> = Loaded.Loading
        compose.setContent { AppTheme(dark = false) { absent = rememberLoad(Unit) { null } } }
        compose.waitUntil(5_000) { absent is Loaded.Absent }
    }

    @Test
    fun aThrowIsFailed() {
        var failed: Loaded<String> = Loaded.Loading
        compose.setContent { AppTheme(dark = false) { failed = rememberLoad(Unit) { error("nope") } } }
        compose.waitUntil(5_000) { failed is Loaded.Failed }
    }

    @Test
    fun peopleShowLoadingInsteadOfTheEmptyState() {
        compose.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    PeopleScreen(emptyList(), PeopleActions(), loading = true)
                }
            }
        }
        compose.onNodeWithTag("state-loading").assertIsDisplayed()
        compose.onNodeWithText(str(R.string.people_empty_title)).assertDoesNotExist()
    }

    @Test
    fun memoryShowsLoadingInsteadOfTheEmptyState() {
        compose.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize()) {
                        MemoryScreen(MemoryListState(), MemoryQueryState(), {}, com.past9.phoneaos.ui.screens.MemoryActions(), loading = true)
                    }
                }
            }
        }
        compose.onNodeWithTag("state-loading").assertIsDisplayed()
        compose.onNodeWithText(str(R.string.memory_empty)).assertDoesNotExist()
    }

    @Test
    fun notificationsShowLoadingInsteadOfAnEmptyAppList() {
        compose.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    NotificationsScreen(access = true, apps = emptyList(), allowed = emptySet(), recent = emptyList(), actions = NotificationsActions(), loading = true)
                }
            }
        }
        compose.onNodeWithTag("state-loading").assertIsDisplayed()
    }

    @Test
    fun connectionsShowLoadingInsteadOfNoApps() {
        compose.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    ConnectionsScreen(ConnectionsState(hasKey = true, loading = true), ConnectionsActions())
                }
            }
        }
        // The loading item sits below the built-in features, and a LazyColumn only composes what is on screen.
        compose.onNodeWithTag("connections-list").performScrollToNode(hasTestTag("state-loading"))
        compose.onNodeWithTag("state-loading").assertExists()
        compose.onNodeWithText(str(R.string.conn_no_apps)).assertDoesNotExist()
    }
}
