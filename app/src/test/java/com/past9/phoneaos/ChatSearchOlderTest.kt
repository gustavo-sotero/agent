package com.past9.phoneaos

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Room-backed proof of the older-history wiring: `ChatDao.olderCount(window)` drives `olderHidden` and the tap on
 * "Show older" widens the window, mirroring `MainActivity.Root`'s chat wiring (MainActivity.kt:268-270, 1268).
 * Rows are seeded in a real in-memory Room DB and the test's own composable collects the two Room flows, so a
 * wrong `olderCount(window)` or a broken `olderHidden`/`onShowOlder` path fails here instead of passing an
 * injected flag through.
 *
 * Proof boundary: this is a Robolectric JVM integration of Room + the chat composable, not the real app `NavHost`,
 * MainActivity route or a device. End-to-end wiring stays device-only (reliability batch 3 manual check "show older at
 * 400 lines").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatSearchOlderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    @Test
    fun roomOlderCountShowsTheControlAndTappingItLoadsTheRest() {
        val db = AppDb.inMemory(ctx)
        val window = 400
        val total = 450
        runBlocking {
            for (i in 1..total) {
                db.chat().insert(ChatItem(
                    kind = if (i % 2 == 0) "agent" else "user",
                    text = "message-%03d".format(i),
                ))
            }
            // The seed leaves fifty ordinary rows below the production window, and a doubled window reaches all of them.
            assertEquals(total - window, db.chat().olderCount(window).first())
            assertEquals(0, db.chat().olderCount(window + 400).first())
        }

        var observedWindow = 0
        var observedHidden = 0
        compose.setContent {
            AppTheme(dark = false) {
                // Mirrors MainActivity.Root's chat window wiring.
                var chatWindow by remember(db) { mutableStateOf(window) }
                val items by remember(db, chatWindow) { db.chat().chatWindow(chatWindow) }
                    .collectAsStateWithLifecycle(emptyList())
                val olderHidden by remember(db, chatWindow) { db.chat().olderCount(chatWindow) }
                    .collectAsStateWithLifecycle(0)
                SideEffect { observedWindow = chatWindow; observedHidden = olderHidden }
                val draft = remember { mutableStateOf("") }
                ChatScreen(
                    items, AgentStatus(), "Hina", "Ayanda", false, draft.value, { draft.value = it }, ChatActions(),
                    olderHidden = olderHidden > 0,
                    onShowOlder = { chatWindow += 400 },
                )
            }
        }
        compose.waitForIdle()

        // The newest rows are loaded; the first fifty sit outside the window, so Show older is offered.
        compose.waitUntil(10_000) {
            observedHidden > 0 && compose.onAllNodesWithText("message-450", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("message-001", substring = true).assertCountEquals(0)
        compose.onNodeWithTag("chat-list").performScrollToNode(hasText(s(R.string.chat_show_older)))
        compose.onNodeWithText(s(R.string.chat_show_older)).assertExists().performClick()

        // The tap moves the window to 800: the Room count drops to zero, the control disappears, and the oldest row loads.
        compose.waitForIdle()
        compose.waitUntil(5_000) { observedWindow == window + 400 }
        compose.waitUntil(10_000) { observedHidden == 0 }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("message-001", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText(s(R.string.chat_show_older)).assertCountEquals(0)
        compose.onNodeWithText("message-001", substring = true).assertExists()
    }
}
