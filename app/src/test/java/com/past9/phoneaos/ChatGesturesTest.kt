package com.past9.phoneaos

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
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

/**
 * The three gestures a chat owes the user (plan step 33, decisions 11 and 12): a long press on a message opens what
 * can be done with it, "Select text" is one item away instead of being the gesture itself, and a new conversation is
 * two taps with the project chat right beside it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatGesturesTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private val conversation = listOf(
        ChatItem(id = 1, kind = "user", text = "what is on today"),
        ChatItem(id = 2, kind = "agent", text = "Two things: the dentist, and the invoice."),
        ChatItem(id = 3, kind = "user", text = "and tomorrow"),
        ChatItem(id = 4, kind = "agent", text = "Tomorrow is clear."),
    )

    private fun start(actions: ChatActions = ChatActions(onCopyMessage = {}, onCopyResponse = {}, onRegenerateResponse = {})) {
        compose.setContent {
            AppTheme(dark = false) {
                val draft = mutableStateOf("")
                ChatScreen(conversation, AgentStatus(), "Hina", "Ayanda", false, draft.value, { draft.value = it }, actions)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aLongPressOnAMessageOpensItsActions() {
        start()
        compose.onAllNodesWithTag("own-message-bubble").onFirst().performTouchInput { longClick() }
        compose.waitForIdle()
        // Copy first, and the way into text selection is an item, not the gesture.
        compose.onNodeWithText(s(R.string.settings_copy)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.chat_select_text)).assertIsDisplayed()
        val copyTop = compose.onNodeWithText(s(R.string.settings_copy)).fetchSemanticsNode().boundsInRoot.top
        val selectTop = compose.onNodeWithText(s(R.string.chat_select_text)).fetchSemanticsNode().boundsInRoot.top
        assertTrue("Copy is the sheet's first row", copyTop < selectTop)
    }

    @Test
    fun selectTextIsOneItemAwayAndMakesTheMessageSelectable() {
        start()
        compose.onAllNodesWithTag("own-message-bubble").onFirst().assertIsNotSelected()
        compose.onAllNodesWithTag("own-message-bubble").onFirst().performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_select_text)).performClick()
        compose.waitForIdle()
        // Selection mode is on: the sheet is gone and the bubble is a selection surface, marked selected for
        // TalkBack. Robolectric cannot press it in this mode (the selection magnifier's popup window NPEs in its
        // shadow), so that half of "the long press stays free" is read from `longPressModifier`, which drops the
        // gesture while `selecting`.
        compose.onNodeWithText(s(R.string.chat_select_text)).assertDoesNotExist()
        compose.onNodeWithText("what is on today").assertIsDisplayed()
        compose.onAllNodesWithTag("own-message-bubble").onFirst().assertIsSelected()
    }

    @Test
    fun aLongPressOnAnAnswerOpensTheAnswerActions() {
        // The agent's bubble is the other half of decision 11: it used to have no gesture at all, so its copy and
        // regenerate were two taps behind the ⋯ button.
        start()
        compose.onNodeWithTag("agent-message-2").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.settings_copy)).assertIsDisplayed()
        val copyTop = compose.onNodeWithText(s(R.string.settings_copy)).fetchSemanticsNode().boundsInRoot.top
        val regenTop = compose.onNodeWithText(s(R.string.chat_regenerate)).fetchSemanticsNode().boundsInRoot.top
        assertTrue("Copy is the sheet's first row", copyTop < regenTop)
    }

    @Test
    fun aNewConversationStartsTheMainChatInTwoTaps() {
        var main = 0
        var project = 0
        start(ChatActions(onNewConversation = { main++ }, onNewProjectConversation = { project++ }))
        compose.onNodeWithContentDescription(s(R.string.home_more_label)).performClick()
        compose.waitForIdle()
        // The project sheet is no longer in front of every new conversation (decision 12).
        compose.onNodeWithText(s(R.string.chat_new_project)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.chat_new_conversation)).performClick()
        compose.waitForIdle()
        assertEquals(1, main)
        assertEquals(0, project)
        compose.onNodeWithText(s(R.string.chat_new_project)).assertDoesNotExist()
    }

    @Test
    fun regeneratingSaysWhyItCannotWhenItCannot() {
        // This answer is not the last one, so there is nothing to regenerate here; the row is still there and says why.
        start()
        compose.onNodeWithTag("response-2").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_regenerate)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.chat_regen_only_last)).assertIsDisplayed()
        compose.onNodeWithText(s(R.string.chat_regenerate)).assertIsNotEnabled()
    }
}
