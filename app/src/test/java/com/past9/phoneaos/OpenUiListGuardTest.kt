package com.past9.phoneaos

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.agent.ActSource
import com.past9.phoneaos.agent.ChatAct
import com.past9.phoneaos.ui.openui.LocalOpenUiSend
import com.past9.phoneaos.ui.openui.LocalOpenUiTarget
import com.past9.phoneaos.ui.openui.OpenUiBlock
import com.past9.phoneaos.ui.openui.OpenUiTarget
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A row in a list obeys the same rule as a button: one tap when it asks the agent, and no label for an action it does not have. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-port-night-xxhdpi")
class OpenUiListGuardTest {
    @get:Rule val rule = createComposeRule()

    private val sent = mutableListOf<String>()
    private val opened = mutableListOf<String>()

    private class TapLog(val record: Boolean) {
        var meta by mutableStateOf("{}")
        val taps = mutableListOf<ActSource>()
    }

    private fun show(src: String, log: TapLog) {
        rule.setContent { AppTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.surface) {
            CompositionLocalProvider(
                LocalOpenUiSend provides { sent += it },
                LocalOpenUiTarget provides OpenUiTarget(id = 9L, meta = log.meta, onTap = { s ->
                    log.taps += s
                    if (log.record) log.meta = ChatAct.mark(log.meta, s.key, ChatAct.SENT, 1_700_000_000_000L)
                }),
                LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } }
            ) { OpenUiBlock(src) }
        } } }
    }

    private val twoRows = """
        root = Stack([list])
        list = ListBlock([r1, r2])
        r1 = ListItem("Call the plumber", "Today", "", "Open", @ToAssistant("Open the plumber task"))
        r2 = ListItem("Buy milk", "Tomorrow", "", "Open", @ToAssistant("Open the milk task"))
    """.trimIndent()

    @Test fun aTwoRowListSendsOncePerRow() {
        val log = TapLog(record = true)
        show(twoRows, log)
        rule.onAllNodesWithText("Call the plumber")[0].performClick()
        rule.onAllNodesWithText("Buy milk")[0].performClick()
        assertEquals(listOf("Call the plumber", "Buy milk"), log.taps.map { it.label })
        assertTrue(sent.isEmpty())
    }

    @Test fun aTappedRowIsDisabled() {
        val log = TapLog(record = true)
        show(twoRows, log)
        rule.onAllNodesWithText("Call the plumber")[0].performClick()
        rule.onAllNodesWithText("Call the plumber")[0].performClick()
        assertEquals(1, log.taps.size)
    }

    @Test fun aRowWithoutAnActionDrawsNoActionLabel() {
        show(
            """
            root = Stack([list])
            list = ListBlock([r1, r2])
            r1 = ListItem("Call the plumber", "Today", "", "Open", @ToAssistant("Open the plumber task"))
            r2 = ListItem("Buy milk", "Tomorrow", "", "Open")
            """.trimIndent(),
            TapLog(record = true),
        )
        rule.onAllNodesWithText("Open").assertCountEquals(1)
    }

    @Test fun anOpenUrlRowStillFiresTwice() {
        val log = TapLog(record = true)
        show(
            """
            root = Stack([list])
            list = ListBlock([r1])
            r1 = ListItem("Open the listing", "R7,200", "", "Open", @OpenUrl("https://flats.example/listing/RR1000001"))
            """.trimIndent(),
            log,
        )
        rule.onAllNodesWithText("Open the listing")[0].performClick()
        rule.onAllNodesWithText("Open the listing")[0].performClick()
        assertEquals(2, opened.size)
        assertTrue(log.taps.isEmpty())
    }

    /** Step 29: a title-only row is still a finger target, not a 32 dp line. */
    @Test fun aListRowIsAtLeastFortyEightDpTall() {
        show(
            """
            root = Stack([list])
            list = ListBlock([r1])
            r1 = ListItem("Buy milk", "", "", "Open", @ToAssistant("Open the milk task"))
            """.trimIndent(),
            TapLog(record = true),
        )
        rule.onAllNodesWithText("Buy milk")[0].assertHeightIsAtLeast(48.dp)
    }
}
