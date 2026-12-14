package com.past9.phoneaos

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.past9.phoneaos.cards.Card
import com.past9.phoneaos.ui.CardSheet
import com.past9.phoneaos.ui.CardSheetActions
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A card button tapped inside the sheet answers in place: the sheet stays open and the button latches (audit B.6). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CardSheetTapTest {
    @get:Rule val rule = createComposeRule()

    private val card = Card("monitor-prices", "Monitor prices", "tag", "", headline = "R3,299 cheapest", source = "example.com",
        openui = "root = Stack([c1])\n" +
            "c1 = Card([head, facts, next])\n" +
            "head = CardHeader(\"{{store}}\", \"Cheapest today\")\n" +
            "facts = EntityList([{left: \"Price\", right: \"R{{price}}\", rightVariant: \"number\"}])\n" +
            "next = Buttons([Button(\"Open the page\", @OpenUrl(\"https://example.com/p/1\")), Button(\"Keep watching\", @ToAssistant(\"Keep watching this price\"), \"secondary\")])",
        data = """{"store":"Example Store","price":"3,299"}""")

    @Test fun aTapKeepsTheSheetOpenAndLatchesTheButton() {
        val sent = mutableListOf<String>()
        var dismissed = 0
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        CardSheet(card, false, "iris", CardSheetActions(onAct = { _, text -> sent += text }), { dismissed++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Keep watching").performClick()
        rule.waitForIdle()
        // The sheet is still there, the label the user read is still there, and the button cannot fire twice.
        rule.onNodeWithText("Monitor prices").assertIsDisplayed()
        rule.onNodeWithText("Keep watching").assertIsDisplayed()
        rule.onNodeWithText("Keep watching").assertIsNotEnabled()
        // The tap is settled at once (`sent`, not a `sending` that would age into failed and re-enable it).
        rule.onNodeWithText("Sent", substring = true).assertIsDisplayed()
        // The agent receives the instruction the button stands for (with the card's context, as before), not the label alone.
        assertEquals(1, sent.size)
        org.junit.Assert.assertTrue(sent[0].startsWith("Keep watching this price"))
        rule.onNodeWithText("Open the page").assertIsEnabled()
        assertEquals("a tap inside the sheet does not close it (step 7)", 0, dismissed)
    }

    @Test fun closingAndReopeningTheSheetResetsTheTap() {
        var open by mutableStateOf(true)
        val sent = mutableListOf<String>()
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        if (open) CardSheet(card, false, "iris", CardSheetActions(onAct = { _, text -> sent += text }), {})
                    }
                }
            }
        }
        rule.onNodeWithText("Keep watching").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Keep watching").assertIsNotEnabled()
        rule.runOnUiThread { open = false }
        rule.waitForIdle()
        rule.onNodeWithText("Keep watching").assertDoesNotExist()
        rule.runOnUiThread { open = true }
        rule.waitForIdle()
        rule.onNodeWithText("Keep watching").assertIsEnabled()
        assertEquals(1, sent.size)
    }

    @Test fun aSheetWithoutAnAgentPathStillSends() {
        // onAct is null on a card that only asks: the tap goes to onAsk and nothing latches.
        val asked = mutableListOf<String>()
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        CardSheet(card, false, "iris", CardSheetActions(onAsk = { _, text -> asked += text }), {})
                    }
                }
            }
        }
        rule.onNodeWithText("Keep watching").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Keep watching").assertIsEnabled()
        rule.onNodeWithText("Keep watching").performClick()
        rule.waitForIdle()
        assertEquals(2, asked.size)
    }
}
