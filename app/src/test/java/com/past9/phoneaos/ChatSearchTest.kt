package com.past9.phoneaos

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Search over the loaded history: opened from the top bar, stopped by a short pause, capped at 50 matches with the
 * cap said out loud, and a tapped result lands on the page that holds it - never on an unbounded list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatSearchTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun chat(items: List<ChatItem>) {
        compose.setContent {
            AppTheme(dark = false) {
                val draft = mutableStateOf("")
                ChatScreen(items, AgentStatus(), "Hina", "Ayanda", false, draft.value, { draft.value = it }, ChatActions())
            }
        }
        compose.waitForIdle()
    }

    private fun openSearch() {
        compose.onNodeWithContentDescription(s(R.string.home_more_label)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_search_history)).performClick()
        compose.waitForIdle()
    }

    private fun item(id: Long, text: String) = ChatItem(id = id, kind = "agent", text = text)

    @Test
    fun searchIsStoppedByAPauseAndSaysWhenItHasMore() {
        val many = (1..300L).map { item(it, "note-%03d".format(it)) } + (301..309L).map { item(it, "needle-%03d".format(it)) }
        chat(many)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("note")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("note-001", substring = true).fetchSemanticsNodes().isNotEmpty() }

        // Fifty matches are the most offered, and the screen says the rest were not drawn.
        compose.onNodeWithTag("search-result-1").assertExists()
        compose.onNodeWithTag("chat-search-results").performScrollToNode(hasText(s(R.string.chat_search_more)))
        compose.onNodeWithText(s(R.string.chat_search_more)).assertExists()
        // The fifty-first match is not in the list.
        compose.onAllNodesWithText("note-060", substring = true).assertCountEquals(0)
    }

    @Test
    fun anEmptyQuerySaysThereIsNothingToShow() {
        chat((1..3L).map { item(it, "hello $it") })
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("nothing like this")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(s(R.string.chat_search_empty)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun tappingAResultLandsOnThePageThatHoldsIt() {
        // Three pages of history: only the last is drawn at first, so a hit far above has to move the window.
        val many = (1..300L).map { item(it, "note-%03d".format(it)) }
        chat(many)
        compose.onNodeWithTag("history-position").assertExists()

        openSearch()
        compose.onNodeWithTag("chat-search-field").performTextInput("note-005")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-result-5").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search-result-5").performClick()
        compose.waitForIdle()

        // The search closed and the window moved to the page around the tapped message.
        compose.onNodeWithTag("chat-search-field").assertDoesNotExist()
        compose.onNodeWithTag("history-position").assertExists()
        compose.onNodeWithText("note-005", substring = true).assertExists()
    }
}
