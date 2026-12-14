package com.past9.phoneaos

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The bounded chat says when older messages exist, and one tap widens the window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatWindowTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun theShowOlderButtonAppearsOnlyWhenSomethingIsHiddenAndCallsBack() {
        var taps = 0
        compose.setContent {
            AppTheme(dark = false) {
                var draft by mutableStateOf("")
                ChatScreen(listOf(com.past9.phoneaos.data.ChatItem(id = 1, kind = "agent", text = "hello")), AgentStatus(), "Hina", "Ayanda", false, draft, { draft = it }, ChatActions(),
                    olderHidden = true, onShowOlder = { taps++ })
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(ctx.getString(R.string.chat_show_older)).performClick()
        compose.waitForIdle()
        assertEquals(1, taps)
    }

    @Test
    fun nothingIsShownWhenTheWindowCoversEveryRow() {
        compose.setContent {
            AppTheme(dark = false) {
                var draft by mutableStateOf("")
                ChatScreen(listOf(com.past9.phoneaos.data.ChatItem(id = 1, kind = "agent", text = "hello")), AgentStatus(), "Hina", "Ayanda", false, draft, { draft = it }, ChatActions())
            }
        }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText(ctx.getString(R.string.chat_show_older)).fetchSemanticsNodes().size)
    }

    /**
     * Step 25 of the audit plan: the tap used to raise the database limit and redraw the same 120 rows, so nothing
     * appeared. Loading older rows now also widens the slice that is drawn.
     */
    @Test
    fun showOlderBringsTheNewlyLoadedMessageOnScreen() {
        val older = com.past9.phoneaos.data.ChatItem(id = 1, kind = "user", text = "the oldest question")
        val recent = (2L..200L).map {
            com.past9.phoneaos.data.ChatItem(id = it, kind = if (it % 2 == 0L) "user" else "agent", text = "recent $it")
        }
        var items by mutableStateOf(recent)
        compose.setContent {
            AppTheme(dark = false) {
                var draft by mutableStateOf("")
                ChatScreen(items, AgentStatus(), "Hina", "Ayanda", false, draft, { draft = it }, ChatActions(),
                    olderHidden = items.size == recent.size, onShowOlder = { items = listOf(older) + recent })
            }
        }
        compose.waitForIdle()
        assertEquals("the older message is not loaded yet", 0, compose.onAllNodesWithText("the oldest question").fetchSemanticsNodes().size)
        compose.onNodeWithText(ctx.getString(R.string.chat_show_older)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("the oldest question").assertExists()
    }

    /** The other half of step 25: "Earlier" grows the slice and keeps the reader on the message they were reading. */
    @Test
    fun earlierKeepsTheMessageThatWasOnTopOnScreen() {
        val all = (1L..300L).map {
            com.past9.phoneaos.data.ChatItem(id = it, kind = if (it % 2 == 0L) "user" else "agent", text = "row $it")
        }
        compose.setContent {
            AppTheme(dark = false) {
                var draft by mutableStateOf("")
                ChatScreen(all, AgentStatus(), "Hina", "Ayanda", false, draft, { draft = it }, ChatActions())
            }
        }
        compose.waitForIdle()
        // The newest page is rows 181..300; the history row is above them.
        compose.onNodeWithTag("chat-list").performScrollToIndex(0)
        compose.waitForIdle()
        compose.onNodeWithTag("history-earlier").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("row 181").assertIsDisplayed()
        // And the slice really grew: after coming back to the top, the position line starts before row 181.
        compose.onNodeWithTag("chat-list").performScrollToIndex(0)
        compose.waitForIdle()
        val after = compose.onNodeWithTag("history-position").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
        val first = Regex("\\d+").find(after)?.value?.toIntOrNull()
        assertTrue("the slice did not grow above row 181 (position line: $after)", first != null && first < 181)
    }

    /** Step 25's second step hits SQL `LIKE`: a typed wildcard is a character, not a pattern. */
    @Test
    fun aWildcardInTheTermStaysATerm() {
        assertEquals("100\\%", com.past9.phoneaos.ui.chatSearchTerm(" 100% "))
        assertEquals("a\\_b", com.past9.phoneaos.ui.chatSearchTerm("a_b"))
        assertEquals("c:\\\\x", com.past9.phoneaos.ui.chatSearchTerm("c:\\x"))
        assertEquals("plain", com.past9.phoneaos.ui.chatSearchTerm("plain"))
    }
}
