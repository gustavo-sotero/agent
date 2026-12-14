package com.past9.phoneaos

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen
import com.past9.phoneaos.ui.screens.messageTimeText
import com.past9.phoneaos.ui.screens.shareFileChooser
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The chat's recoverable actions, 25 Nov 2026: a suggestion writes into the box and never sends, every message says
 * when it was said, an answer offers Copy / Share / Regenerate, a failed turn offers Retry and a Dismiss that hides
 * only that row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ChatActionsTest {
    @get:Rule val compose = createComposeRule()
    private val ctx: Application get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun start(items: List<ChatItem>, actions: ChatActions, draft: androidx.compose.runtime.MutableState<String> = mutableStateOf("")) {
        compose.setContent {
            var text by draft
            AppTheme(dark = false) {
                ChatScreen(items, AgentStatus(), "Hina", "Ayanda", false, text, { text = it }, actions)
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aChoiceLineReadsAsWhatTheUserChose() {
        val now = System.currentTimeMillis()
        start(listOf(ChatItem(id = 1, kind = "choice", text = "Book a viewing",
            meta = """{"of":7,"key":"0/1:Book a viewing"}""", createdAt = now)), ChatActions(onCopyResponse = {}))
        compose.onNodeWithText(s(R.string.chat_choice_line, "Book a viewing")).assertIsDisplayed()
        compose.onNodeWithTag("choice-1").assertIsDisplayed()
    }

    @Test
    fun theUsersOwnMessageOffersCopyEditResendQuoteAndDelete() {
        var copied: String? = null
        var edited: String? = null
        var resent: Long? = null
        var quoted: Long? = null
        var deleted: Long? = null
        val user = ChatItem(id = 1, kind = "user", text = "hello there\n\n[Attached document: brief]\nsecret", meta = "{}")
        start(listOf(user), ChatActions(
            onCopyMessage = { copied = com.past9.phoneaos.ui.screens.visibleText(it) },
            onEditUser = { _, text -> edited = text; true },
            onResendUser = { resent = it.id }, onQuoteUser = { quoted = it.id }, onDeleteTurn = { deleted = it.id },
        ))

        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).assertExists()
        compose.onNodeWithText(s(R.string.chat_resend)).assertExists()
        compose.onNodeWithText(s(R.string.chat_quote)).assertExists()
        compose.onNodeWithText(s(R.string.chat_delete)).assertExists()

        compose.onNodeWithText(s(R.string.settings_copy)).performClick()
        compose.waitForIdle()
        assertEquals("hello there", copied)

        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello there"))
            .performTextReplacement("hello again")
        compose.onNodeWithText(s(R.string.chat_save)).performClick()
        compose.waitForIdle()
        assertEquals("hello again", edited)

        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_resend)).performClick()
        compose.waitForIdle()
        assertEquals(1L, resent)

        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_quote)).performClick()
        compose.waitForIdle()
        assertEquals(1L, quoted)

        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_delete)).performClick()
        compose.waitForIdle()
        assertEquals(1L, deleted)
    }

    @Test
    fun aSuggestionPrefillsTheBoxAndNeverSends() {        var suggested = ""
        var sent = 0
        val draft = mutableStateOf("")
        start(emptyList(), ChatActions(onSend = { sent++ }, onSuggest = { suggested = it; draft.value = it }), draft)

        val idea = s(R.string.chat_idea_week)
        compose.onNodeWithText(idea).performClick()
        compose.waitForIdle()

        assertEquals("the chip writes its own words into the box", idea, suggested)
        assertEquals("a suggestion is a start, not a send", 0, sent)
        assertEquals(idea, draft.value)
    }

    @Test
    fun aRemoteSessionOffersNoEdit() {
        // Same rule as resend: with no edit callback the choice is absent, not disabled and hidden behind an error.
        val user = ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}")
        start(listOf(user), ChatActions(onCopyMessage = {}))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.settings_copy)).assertExists()
        compose.onNodeWithText(s(R.string.chat_edit)).assertDoesNotExist()
    }

    @Test
    fun aBlankEditCannotBeSaved() {
        var edited: String? = null
        val user = ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}")
        start(listOf(user), ChatActions(onEditUser = { _, text -> edited = text; true }))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello there"))
            .performTextReplacement("   ")
        compose.onNodeWithText(s(R.string.chat_save)).assertIsNotEnabled()
        compose.onNodeWithText(s(R.string.chat_save)).performClick()
        compose.waitForIdle()
        assertEquals(null, edited)
    }

    @Test
    fun aBusyEditKeepsTheSheetOpenWithItsText() {
        var calls = 0
        val user = ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}")
        start(listOf(user), ChatActions(onEditUser = { _, _ -> calls++; false }))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello there"))
            .performTextReplacement("hello again")
        compose.onNodeWithText(s(R.string.chat_save)).performClick()
        compose.waitForIdle()
        assertEquals(1, calls)
        compose.onNodeWithText(s(R.string.chat_turn_busy)).assertExists()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello again")).assertExists()
    }

    @Test
    fun editingAsksBeforeDeletingTheRepliesBelow() {
        var edited: String? = null
        val items = listOf(
            ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}"),
            ChatItem(id = 2, kind = "agent", text = "hello back", meta = "{}"),
        )
        start(items, ChatActions(onEditUser = { _, text -> edited = text; true }))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello there")).performTextReplacement("hello again")
        compose.onNodeWithText(s(R.string.chat_save)).performClick()
        compose.waitForIdle()
        // Nothing is deleted until the question is answered.
        compose.onNodeWithText(s(R.string.chat_replace_turn)).assertExists()
        // The line names the number it is about to lose, then the consequence (step 10).
        compose.onNode(androidx.compose.ui.test.hasText(s(R.string.chat_replace_turn_line), substring = true)).assertExists()
        compose.onNode(androidx.compose.ui.test.hasText("1 reply", substring = true)).assertExists()
        assertEquals(null, edited)
        compose.onNodeWithText(s(R.string.chat_replace_confirm)).performClick()
        compose.waitForIdle()
        assertEquals("hello again", edited)
    }

    @Test
    fun cancellingTheReplaceQuestionLeavesEveryRowAndTurnAlone() {
        var calls = 0
        val items = listOf(
            ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}"),
            ChatItem(id = 2, kind = "agent", text = "hello back", meta = "{}"),
        )
        start(items, ChatActions(onEditUser = { _, _ -> calls++; true }))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello there")).performTextReplacement("hello again")
        compose.onNodeWithText(s(R.string.chat_save)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.onb_not_now)).performClick()
        compose.waitForIdle()
        assertEquals(0, calls)
        compose.onNodeWithText(s(R.string.chat_replace_turn)).assertDoesNotExist()
        // Both rows are still there, untouched, and the draft came back with the words that were typed.
        compose.onNodeWithText("hello there").assertExists()
        compose.onNodeWithText("hello back").assertExists()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello again")).assertExists()
    }

    @Test
    fun anEmptyEditNeverReachesTheReplaceQuestion() {
        // Save is disabled while the field is empty, so the confirm sheet — which counts the replies it would delete —
        // has nothing to ask about (step 10's empty-edit branch).
        var calls = 0
        val items = listOf(
            ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}"),
            ChatItem(id = 2, kind = "agent", text = "hello back", meta = "{}"),
        )
        start(items, ChatActions(onEditUser = { _, _ -> calls++; true }))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("hello there")).performTextReplacement("   ")
        compose.onNodeWithText(s(R.string.chat_save)).assertIsNotEnabled()
        compose.onNodeWithText(s(R.string.chat_replace_turn)).assertDoesNotExist()
        assertEquals(0, calls)
        // And no change at all: the row still says what it said.
        compose.onNodeWithText("hello there").assertExists()
    }

    @Test
    fun resendingAsksBeforeDeletingTheRepliesBelow() {
        var resent: Long? = null
        val items = listOf(
            ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}"),
            ChatItem(id = 2, kind = "agent", text = "hello back", meta = "{}"),
        )
        start(items, ChatActions(onResendUser = { resent = it.id }))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_resend)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_replace_turn)).assertExists()
        assertEquals(null, resent)
        compose.onNodeWithText(s(R.string.onb_not_now)).performClick()
        compose.waitForIdle()
        assertEquals(null, resent)
        compose.onNodeWithText("hello back").assertExists()
    }

    @Test
    fun everyMessageSaysWhenItWasSaid() {
        val now = System.currentTimeMillis()
        val time = messageTimeText(ctx, now)
        assertTrue(time.isNotEmpty())
        start(listOf(ChatItem(id = 1, kind = "user", text = "hello there", createdAt = now),
            ChatItem(id = 2, kind = "agent", text = "hello back", createdAt = now)), ChatActions())

        compose.onAllNodesWithText(time).assertCountEquals(2)
        compose.onAllNodesWithContentDescription(s(R.string.ui_message_time, time)).assertCountEquals(2)
    }

    @Test
    fun anAnswerOffersCopyShareAndRegenerate() {
        var copied: Long? = null
        var shared: Long? = null
        var regenerated: Long? = null
        val items = listOf(ChatItem(id = 1, kind = "user", text = "plan the trip"), ChatItem(id = 2, kind = "agent", text = "here is a plan"))
        start(items, ChatActions(onCopyResponse = { copied = it.id }, onShareResponse = { shared = it.id }, onRegenerateResponse = { regenerated = it.id }))

        compose.onNodeWithTag("response-2").performClick()
        compose.waitForIdle()

        compose.onNodeWithText(s(R.string.settings_copy)).performClick()
        compose.waitForIdle()
        assertEquals(2L, copied)

        compose.onNodeWithTag("response-2").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.report_share)).performClick()
        compose.waitForIdle()
        assertEquals(2L, shared)

        compose.onNodeWithTag("response-2").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_regenerate)).performClick()
        compose.waitForIdle()
        // The old answer is itself one of the replies the rewrite deletes, so regenerating asks first (step 10).
        assertEquals("regenerating waits for the confirmation", null, regenerated)
        compose.onNode(androidx.compose.ui.test.hasText(s(R.string.chat_replace_turn_line), substring = true)).assertExists()
        compose.onNodeWithText(s(R.string.chat_replace_confirm)).performClick()
        compose.waitForIdle()
        assertEquals("regenerate sends the words before the answer", 2L, regenerated)
    }

    /**
     * Step 10 (pass 8): saving an edit that changes nothing is not a destructive action — no sheet, no callback.
     */
    @Test
    fun anEditThatChangesNothingAsksForNothing() {
        var calls = 0
        val items = listOf(ChatItem(id = 1, kind = "user", text = "hello there", meta = "{}"))
        start(items, ChatActions(onEditUser = { _, _ -> calls++; true }))
        compose.onNodeWithTag("own-actions-1").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_edit)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_save)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_replace_turn)).assertDoesNotExist()
        assertEquals("an unchanged edit never deletes the replies below", 0, calls)
    }

    @Test
    fun anAutomaticAnswerDoesNotOfferRegenerate() {
        var regenerated: Long? = null
        // A routine report (or the focus helper) is not the main line's answer: replacing it would re-ask the wrong turn.
        val items = listOf(
            ChatItem(id = 1, kind = "user", text = "plan the trip"),
            ChatItem(id = 2, kind = "agent", text = "Morning routine ran", meta = """{"routine":"Morning"}"""),
        )
        start(items, ChatActions(onRegenerateResponse = { regenerated = it.id }))
        compose.onNodeWithTag("response-2").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_regenerate)).assertDoesNotExist()
    }

    @Test
    fun aFailedTurnOffersRetryAndADismissThatHidesOnlyThatRow() {
        var retried: Long? = null
        val failed = ChatItem(id = 7, kind = "notice", text = "Couldn't reach the model", meta = """{"error":true,"detail":"socket closed"}""")
        start(listOf(ChatItem(id = 1, kind = "user", text = "hello"), failed),
            ChatActions(onRetryTurn = { retried = it.id }))

        compose.onNodeWithText(s(R.string.chat_turn_failed)).assertExists()
        compose.onNodeWithText(s(R.string.ui_retry)).performClick()
        compose.waitForIdle()
        assertEquals(7L, retried)

        compose.onNodeWithText(s(R.string.camera_dismiss)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_turn_failed)).assertDoesNotExist()
        // The conversation itself is untouched: only the error row is hidden.
        compose.onNodeWithText("hello").assertExists()
    }

    @Test
    fun anAttachedFileOffersAShareBesideOpen() {
        val file = java.io.File.createTempFile("brief", ".txt")
        file.writeText("hello")
        start(listOf(ChatItem(id = 3, kind = "activity", text = "brief.txt", meta = """{"file":"${file.absolutePath.replace("\\", "\\\\")}"}""")),
            ChatActions())

        compose.onNodeWithTag("file-share").assertExists()
    }

    /**
     * A file can be sent on, a tall screenshot opens full-screen, and a failed turn is recoverable without losing the
     * conversation (B5). Share builds the chooser another app receives (with the read grant), View full opens the
     * zoom pane, and Details shows the technical reason behind Retry and Dismiss.
     */
    @Test
    fun fileShareAndFullScreenshotAndErrorRecovery() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val file = java.io.File(app.cacheDir, "brief.txt").apply { writeText("quarterly numbers") }
        val png = java.io.File(app.cacheDir, "tall.png")
        android.graphics.Bitmap.createBitmap(60, 900, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
            png.outputStream().use { compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        var retried: Long? = null
        val failed = ChatItem(id = 7, kind = "notice", text = "Couldn't reach the model", meta = """{"error":true,"detail":"socket closed"}""")
        val fileRow = ChatItem(id = 3, kind = "activity", text = "brief.txt", meta = """{"file":"${file.absolutePath.replace("\\", "\\\\")}"}""")
        val shotRow = ChatItem(id = 4, kind = "activity", text = "A long page", meta = """{"image":"${png.absolutePath.replace("\\", "\\\\")}"}""")
        val phase = mutableStateOf(0)
        val draft = mutableStateOf("")

        compose.setContent {
            var text by draft
            AppTheme(dark = false) {
                ChatScreen(
                    when (phase.value) {
                        0 -> listOf(fileRow)
                        1 -> listOf(shotRow)
                        else -> listOf(ChatItem(id = 1, kind = "user", text = "hello"), failed)
                    },
                    AgentStatus(), "Hina", "Ayanda", false, text, { text = it },
                    ChatActions(onRetryTurn = { retried = it.id }),
                )
            }
        }
        compose.waitForIdle()

        // Share is a named 48dp control, and the intent it starts is a chooser around an ACTION_SEND with the file
        // attached and the read grant. (The provider itself cannot resolve a path under Robolectric's Windows data
        // directory, so the intent both halves agree on is checked here instead of the platform hand-off.)
        compose.onNodeWithTag("file-share").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithContentDescription(s(R.string.report_share)).assertExists()
        val uri = android.net.Uri.parse("content://com.past9.phoneaos.files/cache/brief.txt")
        val share = shareFileChooser(uri, "text/plain", file.name)
        assertEquals(android.content.Intent.ACTION_CHOOSER, share.action)
        @Suppress("DEPRECATION")
        val send = share.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals(android.content.Intent.ACTION_SEND, send.action)
        @Suppress("DEPRECATION")
        assertEquals(uri, send.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM))
        assertTrue("the receiver may read the file", send.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

        // A tall screenshot is readable: View full opens the full-screen viewer with a way out.
        phase.value = 1
        compose.waitForIdle()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(s(R.string.chat_view_full)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(s(R.string.chat_view_full)).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(s(R.string.ui_close)).assertExists()

        // A failed turn: Retry, the reason on request, and Dismiss hides only that row.
        phase.value = 2
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_turn_failed)).assertExists()
        compose.onNodeWithText(s(R.string.sub_details)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("socket closed").assertIsDisplayed()
        compose.onNodeWithText(s(R.string.ui_retry)).performClick()
        compose.waitForIdle()
        assertEquals(7L, retried)
        compose.onNodeWithText(s(R.string.camera_dismiss)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.chat_turn_failed)).assertDoesNotExist()
        compose.onNodeWithText("hello").assertExists()
    }
}
