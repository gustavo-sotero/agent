package com.past9.phoneaos

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText




import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject


import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A quote whose message sits outside the page that is drawn: tapping it must move the window and land there. The
 * coroutine used to observe the list value captured at the tap, which never changed, so it always timed out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatJumpTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()

    private fun chat(items: List<ChatItem>, status: AgentStatus = AgentStatus()) {
        compose.setContent {
            AppTheme(dark = false) {
                val draft = mutableStateOf("")
                ChatScreen(items, status, "Hina", "Ayanda", false, draft.value, { draft.value = it }, ChatActions())
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun theJumpPillReallyBringsTheNewestMessageOnScreen() {
        val items = (1L..200L).map {
            ChatItem(id = it, kind = if (it % 2 == 0L) "agent" else "user", text = "message $it", meta = "{}")
        }
        chat(items)

        compose.onNodeWithTag("chat-list").performScrollToIndex(0)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Jump to latest", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Jump to latest", useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("message 200").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("message 200").assertIsDisplayed()
    }

    /**
     * The working line is drawn after the messages, so "jump to latest" used to land on the spinner and leave the
     * message it announced just off screen (plan step 25: the pill goes to `items.last().key`).
     */
    @Test
    fun theJumpPillSkipsTheWorkingLineAndLandsOnTheNewestMessage() {
        val items = (1L..200L).map {
            ChatItem(id = it, kind = if (it % 2 == 0L) "agent" else "user", text = "message $it", meta = "{}")
        }
        chat(items, AgentStatus(working = true, label = "Thinking"))
        compose.onNodeWithTag("chat-list").performScrollToIndex(0)
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Jump to latest", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Jump to latest", useUnmergedTree = true).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("message 200").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("message 200").assertIsDisplayed()
    }

    @Test
    fun quotingAMessageOutsideThePageScrollsToIt() {
        // Three pages of history: only the newest is drawn at first, so the quoted first message is not in `rows`.
        val items = buildList {
            add(ChatItem(id = 1, kind = "user", text = "FIRST MESSAGE", meta = "{}"))
            for (i in 2..259) add(ChatItem(id = i.toLong(), kind = if (i % 2 == 0) "agent" else "user", text = "message $i", meta = "{}"))
            add(ChatItem(id = 260, kind = "agent", text = "late answer", meta = JSONObject().put("replyTo", 1).put("late", true).toString()))
        }
        chat(items)

        // The newest page is drawn at the foot; bring its last row (the late answer that quotes the first message) on screen.
        compose.onNodeWithTag("chat-list").performScrollToIndex(120)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("FIRST MESSAGE").fetchSemanticsNodes().isNotEmpty() }
        // The quote card shows the quoted words; it is the way to the message.
        compose.onNodeWithText("FIRST MESSAGE").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(ctx.getString(R.string.chat_message_not_loaded)).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodesWithText("message 2").fetchSemanticsNodes().isNotEmpty()
        }
        // No false "not loaded": the message exists, and the page that holds it is on screen.
        compose.onAllNodesWithText(ctx.getString(R.string.chat_message_not_loaded)).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }
}
