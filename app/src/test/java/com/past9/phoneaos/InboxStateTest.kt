package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.ui.screens.InboxActions
import com.past9.phoneaos.ui.screens.InboxScreen
import com.past9.phoneaos.ui.theme.AppTheme
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The inbox says what each card is (audit C.10): a merged list could not answer "what is still waiting", and a filter
 * row behind the list made the state a fact about the tab instead of the card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class InboxStateTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun s(id: Int, vararg args: Any) = app.getString(id, *args)

    private val now = LocalDateTime.of(2026, 12, 7, 9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun item(id: Long, title: String, state: String) = InboxItemRow(
        id = id,
        source = "notification",
        sourceRef = "ref$id",
        app = "Banco",
        title = title,
        body = "vencimento hoje",
        receivedAt = now,
        state = state,
        createdAt = now,
    )

    private fun show(items: List<InboxItemRow>) {
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    InboxScreen(items, InboxActions())
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun everyCardCarriesItsOwnState() {
        show(listOf(item(1, "Fatura do cartão", "new"), item(2, "Boleto", "snoozed"), item(3, "Entrega", "seen")))
        // New is the default, so its word appears twice: the chip and the card.
        rule.onNodeWithText("Fatura do cartão").assertIsDisplayed()
        rule.onAllNodesWithText(s(R.string.inbox_filter_new)).assertCountEquals(2)
        // The marker is spoken, not only coloured: a card announces its own state.
        rule.onNodeWithContentDescription(s(R.string.inbox_state_is, s(R.string.inbox_filter_new))).assertExists()
        // The other two cards carry their own word once they are the ones on screen.
        rule.onAllNodesWithText(s(R.string.inbox_filter_snoozed))[0].performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Boleto").assertIsDisplayed()
        rule.onAllNodesWithText(s(R.string.inbox_filter_snoozed)).assertCountEquals(2)
        rule.onNodeWithContentDescription(s(R.string.inbox_state_is, s(R.string.inbox_filter_snoozed))).assertExists()
        rule.onAllNodesWithText(s(R.string.inbox_filter_done))[0].performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Entrega").assertIsDisplayed()
        rule.onAllNodesWithText(s(R.string.inbox_filter_done)).assertCountEquals(2)
        rule.onNodeWithContentDescription(s(R.string.inbox_state_is, s(R.string.inbox_filter_done))).assertExists()
    }

    @Test fun newIsTheDefaultAndThereIsNoMergedList() {
        show(listOf(item(1, "Fatura do cartão", "new"), item(2, "Entrega", "seen")))
        // New is what the screen opens on: the settled card is not in front of him.
        rule.onNodeWithText("Fatura do cartão").assertIsDisplayed()
        rule.onAllNodesWithText("Entrega").assertCountEquals(0)
        // There is no "all" chip any more: its word (the shared "Tudo") is gone from the row.
        rule.onAllNodesWithText(s(R.string.memory_all)).assertCountEquals(0)
        // ...and the row itself has exactly three choices, so a fourth state cannot slip back in unnamed.
        rule.onAllNodes(androidx.compose.ui.test.isSelectable()).assertCountEquals(3)
    }

    @Test fun theDoneChipShowsOnlySettledCards() {
        show(listOf(item(1, "Fatura do cartão", "new"), item(2, "Entrega", "seen")))
        rule.onNodeWithText(s(R.string.inbox_filter_done)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Entrega").assertIsDisplayed()
        rule.onAllNodesWithText("Fatura do cartão").assertCountEquals(0)
    }

    @Test fun theSnoozedChipShowsOnlySnoozedCards() {
        show(listOf(item(1, "Fatura do cartão", "new"), item(2, "Boleto", "snoozed")))
        rule.onNodeWithText(s(R.string.inbox_filter_snoozed)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Boleto").assertIsDisplayed()
        rule.onAllNodesWithText("Fatura do cartão").assertCountEquals(0)
    }

}
