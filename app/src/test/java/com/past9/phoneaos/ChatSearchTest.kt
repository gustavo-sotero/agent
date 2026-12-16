package com.past9.phoneaos

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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


import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Search over the loaded history: opened from the top bar, stopped by a short pause, capped at 50 matches with the
 * cap said out loud, and a tapped result lands on the page that holds it - never on an unbounded list.
 *
 * Proof boundary: this is a UI-only proof that injects `olderHidden`, items and `ChatActions` directly into
 * `ChatScreen` to pin its edge cases. It does not prove the Room `olderCount` wiring or the app route; that
 * count-to-screen wiring is covered by [ChatSearchOlderTest] against an in-memory Room DB, and end-to-end wiring is
 * device-only (reliability batch 3 manual checks).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatSearchTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun chat(items: List<ChatItem>, actions: ChatActions = ChatActions(), olderHidden: Boolean = false) {
        compose.setContent {
            AppTheme(dark = false) {
                val draft = mutableStateOf("")
                ChatScreen(items, AgentStatus(), "Hina", "Ayanda", false, draft.value, { draft.value = it }, actions,
                    olderHidden = olderHidden)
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

    /** Step 25: "no match" over a partial search was a claim the screen could not make. It says the range first. */
    @Test
    fun theSearchSaysWhichMessagesItCovered() {
        chat((1..5L).map { item(it, "hello $it") }, ChatActions(allSearch = { listOf(item(99, "far away")) to false }), olderHidden = true)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("hello")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-partial").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(s(R.string.chat_search_partial)).assertExists()
        // The second step is offered, and only because the app can actually reach the rest.
        compose.onNodeWithTag("search-whole").assertExists()
    }

    /**
     * The banner is only a warning when it is true: with every message loaded there is no range to warn about, so the
     * "partial" line and its second step must not appear.
     */
    @Test
    fun aWholeChatSearchSaysNothingWasLeftOut() {
        chat((1..5L).map { item(it, "hello $it") }, ChatActions(allSearch = { listOf(item(99, "far away")) to false }), olderHidden = false)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("hello")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-result-1").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("search-partial").assertCountEquals(0)
        compose.onNodeWithText(s(R.string.chat_search_partial)).assertDoesNotExist()
    }

    @Test
    fun searchTheWholeChatAsksTheStoreAndSaysWhatItFound() {
        val farAway = item(999, "an answer from months ago")
        var asked: String? = null
        chat((1..5L).map { item(it, "hello $it") }, ChatActions(allSearch = { term -> asked = term; listOf(farAway) to false }), olderHidden = true)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("months")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-partial").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search-whole").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-whole-line").fetchSemanticsNodes().isNotEmpty() }

        assertEquals("months", asked)
        compose.onNodeWithTag("search-result-999").assertExists()
        // The partial warning is gone: this list is the whole chat.
        compose.onAllNodesWithTag("search-partial").assertCountEquals(0)
    }

    /** Step 25: "there are more matches" is a fact the store returns, never a guess from the number of rows drawn. */
    @Test
    fun theMoreResultsLineFollowsTheStoreNotTheRowCount() {
        val many = (1..51L).map { item(it, "hello $it") }
        chat(many.take(3), ChatActions(allSearch = { many to false }), olderHidden = true)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("hello")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-partial").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search-whole").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-whole-line").fetchSemanticsNodes().isNotEmpty() }
        // 51 rows on screen and no more in the store: the line that admits a gap must not be drawn.
        compose.onAllNodesWithTag("search-more").assertCountEquals(0)
    }

    /** A page that is exactly full is not a page with more: the line must not claim a gap that is not there. */
    @Test
    fun exactlyAFullPageOfMatchesSaysNothingMore() {
        val fifty = (1..50L).map { item(it, "hello $it") }
        chat(fifty, ChatActions(), olderHidden = false)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("hello")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("search-result-1").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithTag("search-more").assertCountEquals(0)
    }

    @Test
    fun oneMatchPastThePageSaysThereIsMore() {
        val many = (1..51L).map { item(it, "hello $it") }
        chat(many, ChatActions(), olderHidden = false)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("hello")
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("search-result-1").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("chat-search-results").performScrollToNode(hasText(s(R.string.chat_search_more)))
        compose.onNodeWithTag("search-more").assertExists()
    }

    @Test
    fun theMoreResultsLineIsDrawnWhenTheStoreHadMore() {        chat((1..3L).map { item(it, "hello $it") }, ChatActions(allSearch = { listOf(item(50, "far away")) to true }), olderHidden = true)
        openSearch()

        compose.onNodeWithTag("chat-search-field").performTextInput("hello")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-partial").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search-whole").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-whole-line").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search-more").assertExists()
    }

    @Test
    fun backClosesTheSearchPanelBeforeLeavingTheChat() {
        chat((1..3L).map { item(it, "hello $it") })
        openSearch()
        compose.onNodeWithTag("chat-search-field").assertExists()
        // The system back key takes the panel away, not the chat underneath it.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("chat-search-field").assertDoesNotExist()
        // The composer is still there: back stopped at the panel.
        compose.onNodeWithText("hello 3").assertExists()
    }

    @Test
    fun tappingAResultLandsOnThePageThatHoldsIt() {
        // Three pages of history: only the last is drawn at first, so a hit far above has to move the window.
        val many = (1..300L).map { item(it, "note-%03d".format(it)) }
        chat(many)
        // The history is paginated: the first message is outside the drawn window. (The position row that says so sits
        // at the top of the page, off-screen once the chat has landed at the newest message, so it is not asserted here;
        // the click below proves the window really has to move.)
        compose.onAllNodesWithText("note-001", substring = true).assertCountEquals(0)

        openSearch()
        compose.onNodeWithTag("chat-search-field").performTextInput("note-005")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("search-result-5").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("search-result-5").performClick()
        compose.waitForIdle()

        // The search closed and the window moved to the page around the tapped message.
        compose.onNodeWithTag("chat-search-field").assertDoesNotExist()
        compose.onNodeWithText("note-005", substring = true).assertExists()
    }
}
