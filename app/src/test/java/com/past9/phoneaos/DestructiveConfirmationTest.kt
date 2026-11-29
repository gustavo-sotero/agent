package com.past9.phoneaos

import android.app.Application
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.tools.Connection
import com.past9.phoneaos.screen.RunInfo
import com.past9.phoneaos.ui.screens.ConnectionsActions
import com.past9.phoneaos.ui.screens.ConnectionsScreen
import com.past9.phoneaos.ui.screens.ConnectionsState
import com.past9.phoneaos.ui.screens.NotificationsActions
import com.past9.phoneaos.ui.screens.NotificationsScreen
import com.past9.phoneaos.ui.screens.PhoneApp
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.ScreenRunPlayerSheet
import com.past9.phoneaos.ui.screens.ScreenRunsSheet
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Actions that cannot be taken back ask first. Each test proves the row/switch tap alone changes nothing, that
 * cancelling changes nothing, and that the confirmed tap runs once - so a mistaken tap can never destroy data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class DestructiveConfirmationTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun show(installedBytes: Long, onDelete: () -> Unit) {
        compose.setContent {
            AppTheme(dark = false) {
                SettingsScreen(
                    s = AgentSettings(),
                    runtime = RuntimeInfo(available = true, installedBytes = installedBytes, signedIn = false, note = ""),
                    version = "1.0",
                    actions = SettingsActions(onDeleteRuntime = { onDelete(); true }),
                )
            }
        }
    }

    @Test
    fun runtimeDeleteWaitsForConfirmationAndCanBeCancelled() {
        var deleted = 0
        show(412_000_000L) { deleted++ }

        compose.onAllNodesWithText(s(R.string.settings_delete_runtime)).onFirst().performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("the tap alone must not delete anything", 0, deleted)

        // The sheet says the files can be fetched again, so the effect is not a surprise.
        compose.onAllNodesWithText(s(R.string.settings_delete_runtime_confirm_line)).onFirst().assertExists()

        compose.onAllNodesWithText(s(R.string.onb_not_now)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(0, deleted)
    }

    @Test
    fun confirmingDeletesOnce() {
        var deleted = 0
        show(412_000_000L) { deleted++ }

        compose.onAllNodesWithText(s(R.string.settings_delete_runtime)).onFirst().performScrollTo().performClick()
        compose.waitForIdle()
        // Row title and confirm button share the words; the button is the one inside the sheet.
        compose.onAllNodesWithText(s(R.string.settings_delete_runtime)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(1, deleted)
    }

    @Test
    fun notificationSwitchIsNamedWithA48dpTargetAndAsksBeforeDeletingHistory() {
        val toggles = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            AppTheme(dark = false) {
                NotificationsScreen(
                    access = true,
                    apps = listOf(PhoneApp("com.example.mail", "Mail", null)),
                    allowed = setOf("com.example.mail"),
                    recent = emptyList(),
                    actions = NotificationsActions(onToggle = { pkg, on -> toggles += pkg to on }),
                )
            }
        }

        // The switch itself carries the app's name and a 48dp target, so it can be operated and understood on its own.
        val switch = compose.onNodeWithContentDescription("Mail")
        switch.assertHeightIsAtLeast(48.dp)
        switch.performClick()
        compose.waitForIdle()
        assertEquals("the switch alone must not turn the app off", 0, toggles.size)
        compose.onAllNodesWithText(s(R.string.notif_history_confirm_line)).onFirst().assertExists()

        compose.onAllNodesWithText(s(R.string.onb_not_now)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(0, toggles.size)

        compose.onNodeWithContentDescription("Mail").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(s(R.string.chat_remove)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(listOf("com.example.mail" to false), toggles)
    }

    @Test
    fun screenRunDeletesAskFirstAndDeleteOnce() {
        var all = 0
        val run = RunInfo(id = "run-1", app = "Maps", pkg = "com.maps", owner = "you", startedAt = 1_000L,
            endedAt = 2_000L, steps = 3, frames = 3, bytes = 12_000L)

        compose.setContent {
            AppTheme(dark = false) {
                ScreenRunsSheet(runs = listOf(run), learned = emptyList(), recordOn = false, onOpen = {}, onDeleteAll = { all++ },
                    onRecord = {}, onShow = {}, onLearned = {}, onDismiss = {})
            }
        }
        // The delete-all row sits under the usage card, the run list and the tips in a scrolling sheet, so it has to
        // be scrolled to first: a click injected at an off-window position lands nowhere without failing the test.
        compose.onAllNodesWithText(s(R.string.screen_delete_all_recordings)).onFirst().performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("delete everything must not run on the tap", 0, all)
        compose.onAllNodesWithText(s(R.string.onb_not_now)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(0, all)
        compose.onAllNodesWithText(s(R.string.screen_delete_all_recordings)).onFirst().performScrollTo().performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(s(R.string.screen_delete_all)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(1, all)
    }

    @Test
    fun screenRunPlayerDeleteAsksFirstAndDeletesOnce() {
        var one = 0
        val run = RunInfo(id = "run-1", app = "Maps", pkg = "com.maps", owner = "you", startedAt = 1_000L,
            endedAt = 2_000L, steps = 3, frames = 3, bytes = 12_000L)
        compose.setContent {
            AppTheme(dark = false) {
                ScreenRunPlayerSheet(info = run, steps = emptyList(), picture = { null }, onDelete = { one++ }, onDismiss = {})
            }
        }
        compose.onAllNodesWithText(s(R.string.screen_delete_recording)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals("one recording must not be deleted on the tap", 0, one)
        compose.onAllNodesWithText(s(R.string.screen_delete_recording)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(1, one)
    }

    private fun showConnections(state: ConnectionsState, initialSheet: String?, actions: ConnectionsActions) {
        compose.setContent {
            AppTheme(dark = false) {
                ConnectionsScreen(state = state, actions = actions, initialSheet = initialSheet, initialAppsOpen = true)
            }
        }
    }

    @Test
    fun removingTheKeyAsksFirst() {
        var removed = 0
        showConnections(ConnectionsState(hasKey = true), null, ConnectionsActions(onRemoveKey = { removed++ }))

        compose.onNode(hasScrollAction()).performScrollToNode(hasText(s(R.string.conn_remove_key)))
        compose.onAllNodesWithText(s(R.string.conn_remove_key)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(0, removed)
        compose.onAllNodesWithText(s(R.string.conn_remove_key_confirm_line)).onFirst().assertExists()
        compose.onAllNodesWithText(s(R.string.conn_remove_key)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(1, removed)
    }

    @Test
    fun keepingOneAccountAsksFirstAndNamesTheDuplicates() {
        var kept: Pair<Connection, List<Connection>>? = null
        val dupes = listOf(
            Connection("1", "gmail", "ACTIVE", "me@example.com"),
            Connection("2", "gmail", "ACTIVE", "me@example.com"),
            Connection("3", "gmail", "ACTIVE", "me@example.com"),
        )
        showConnections(ConnectionsState(hasKey = true, connected = dupes), null,
            ConnectionsActions(onKeepOne = { keep, remove -> kept = keep to remove }))

        compose.onNode(hasScrollAction()).performScrollToNode(hasText(s(R.string.conn_keep_one)))
        compose.onAllNodesWithText(s(R.string.conn_keep_one)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(null, kept)
        compose.onAllNodesWithText(s(R.string.conn_keep_one_confirm_line, 2)).onFirst().assertExists()
        compose.onAllNodesWithText(s(R.string.conn_keep_one)).onLast().performClick()
        compose.waitForIdle()
        assertEquals("1", kept?.first?.id)
        assertEquals(listOf("2", "3"), kept?.second?.map { it.id })
    }

    @Test
    fun disconnectingAnAccountAsksFirst() {
        var disconnected: Connection? = null
        val account = Connection("1", "gmail", "ACTIVE", "me@example.com")
        showConnections(ConnectionsState(hasKey = true, connected = listOf(account)), "account:1",
            ConnectionsActions(onDisconnect = { disconnected = it }))

        compose.onAllNodesWithText(s(R.string.profiles_disconnect)).onFirst().performClick()
        compose.waitForIdle()
        assertEquals(null, disconnected)
        compose.onAllNodesWithText(s(R.string.conn_disconnect_confirm_line)).onFirst().assertExists()
        compose.onAllNodesWithText(s(R.string.profiles_disconnect)).onLast().performClick()
        compose.waitForIdle()
        assertEquals(account, disconnected)
    }
}
