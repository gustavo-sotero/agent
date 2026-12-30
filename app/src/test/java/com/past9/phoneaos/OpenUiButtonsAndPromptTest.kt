package com.past9.phoneaos

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.verticalScroll
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.PromptRole
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.ui.AppNotice
import com.past9.phoneaos.ui.MdPart
import com.past9.phoneaos.ui.MdTable
import com.past9.phoneaos.ui.openui.LocalOpenUiSend
import com.past9.phoneaos.ui.openui.LocalOpenUiTarget
import com.past9.phoneaos.ui.openui.OpenUiBlock
import com.past9.phoneaos.ui.openui.OpenUiLang
import com.past9.phoneaos.ui.openui.OpenUiPrompt
import com.past9.phoneaos.ui.openui.OpenUiTarget
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A tap on a button the agent made comes back into the chat as the user's message, naming the item; links open; the agent is taught to use it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-port-night-xxhdpi")
class OpenUiButtonsAndPromptTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun res(name: String) = javaClass.classLoader!!.getResource("openui/$name")!!.readText()
    private fun block(name: String) = MdTable.split(res("$name.md")).filterIsInstance<MdPart.OpenUi>().first().source

    private val sent = mutableListOf<String>(); private val opened = mutableListOf<String>()
    private fun show(name: String) {
        rule.setContent { AppTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.surface) {
            CompositionLocalProvider(LocalOpenUiSend provides { sent += it }, LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } }) {
                // The chat scrolls, so a card gets its natural height (a bounded box lets a loading photo fill it and push the buttons off).
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { OpenUiBlock(block(name)) }
            } } } }
    }

    @Test fun bookViewingAsksTheAgentAboutThatFlat() {
        show("flats")
        rule.onAllNodesWithText("Book viewing")[0].performClick()
        val msg = sent.single()
        assertTrue(msg, msg.startsWith("Book a viewing"))
        assertTrue(msg, msg.contains("RR1000001") && msg.contains("R7,200"))
        assertFalse("not the other flats", msg.contains("RR1000002") || msg.contains("RR1000003"))
    }

    @Test fun openListingOpensTheLinkAndSendsNothing() {
        show("flats")
        rule.onAllNodesWithText("Open listing")[0].performClick()
        assertEquals(listOf("https://flats.example/listing/RR1000001"), opened)
        assertTrue(sent.isEmpty())
    }

    /** A link the phone cannot open is not swallowed: the failure becomes the app's own line (step 16). */
    @Test fun aLinkThatCannotOpenSaysSo() {
        AppNotice.clear()
        rule.setContent { AppTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.surface) {
            CompositionLocalProvider(
                LocalOpenUiSend provides { sent += it },
                LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { error("no browser here") } },
            ) {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { OpenUiBlock(block("flats")) }
            } } } }
        rule.onAllNodesWithText("Open listing")[0].performClick()
        assertEquals(listOf(ctx.getString(com.past9.phoneaos.R.string.open_link_failed)), AppNotice.current.value.map { it.text })
        assertTrue("and the tap still went nowhere", opened.isEmpty())
    }

    @Test fun detailsNamesTheJob() {
        show("helpers")
        rule.onAllNodesWithText("Details")[1].performClick()
        assertTrue(sent.single(), sent.single().contains("Lindiwe"))
    }

    @Test fun sendOnlyAsksTheAgentItNeverSendsByItself() {
        show("approval")
        rule.onAllNodesWithText("Send")[0].performClick()
        val msg = sent.single()
        assertTrue(msg, msg.contains("Send the invoice email to Lerato") && msg.contains("March invoice"))
        assertTrue(opened.isEmpty())
    }

    /** A chat item's record of its own taps: the fake runtime writes it back the way [AgentRuntime] does. */
    private class TapLog(val record: Boolean) {
        var meta by mutableStateOf("{}")
        val taps = mutableListOf<com.past9.phoneaos.agent.ActSource>()
    }

    private fun showAsItem(name: String, log: TapLog, outcome: String = com.past9.phoneaos.agent.ChatAct.SENT) {
        rule.setContent { AppTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.surface) {
            CompositionLocalProvider(
                LocalOpenUiSend provides { sent += it },
                LocalOpenUiTarget provides OpenUiTarget(id = 7L, meta = log.meta, onTap = { src ->
                    log.taps += src
                    if (log.record) log.meta = com.past9.phoneaos.agent.ChatAct.mark(log.meta, src.key, outcome, 1_700_000_000_000L)
                }),
                LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } }
            ) { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) { OpenUiBlock(block(name)) } }
        } } }
    }

    @Test fun aTappedButtonKeepsItsLabelAndCannotFireAgain() {
        val log = TapLog(record = true)
        showAsItem("approval", log)
        rule.onAllNodesWithText("Send")[0].performClick()
        rule.onAllNodesWithText("Send")[0].performClick()
        assertEquals(1, log.taps.size)
        assertTrue(sent.isEmpty())
        rule.onAllNodesWithText("Send")[0].assertExists()
    }

    @Test fun aSecondTapBeforeTheRecordLandsSendsOnce() {
        val log = TapLog(record = false)
        showAsItem("approval", log)
        rule.onAllNodesWithText("Send")[0].performClick()
        rule.onAllNodesWithText("Send")[0].performClick()
        assertEquals(1, log.taps.size)
    }

    /** Error handling row 1: a tap whose write failed clears the local latch, so the enabled button can be tried again. */
    @Test fun aRefusedTapClearsTheLatchAtOnce() {
        val log = TapLog(record = false)
        showAsItem("approval", log)
        rule.onAllNodesWithText("Send")[0].performClick()
        assertEquals(1, log.taps.size)
        rule.runOnIdle { com.past9.phoneaos.agent.ChatAct.refused(7L, log.taps.single().key) }
        rule.waitForIdle()
        rule.onAllNodesWithText("Send")[0].performClick()
        assertEquals("the failed write must not leave the button dead", 2, log.taps.size)
    }

    @Test fun anOpenUrlButtonStaysTappableAfterOneTap() {
        val log = TapLog(record = true)
        showAsItem("flats", log)
        rule.onAllNodesWithText("Open listing")[0].performClick()
        rule.onAllNodesWithText("Open listing")[0].performClick()
        assertEquals(listOf("https://flats.example/listing/RR1000001", "https://flats.example/listing/RR1000001"), opened)
        assertTrue(log.taps.isEmpty())
    }

    /** The same one-shot rule for a follow-up row inside a chat item: the row's record latches it. */
    @Test fun aFollowUpRowIsSentOnceAndThenLatched() {
        val log = TapLog(record = true)
        rule.setContent { AppTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.surface) {
            CompositionLocalProvider(
                LocalOpenUiSend provides { sent += it },
                LocalOpenUiTarget provides OpenUiTarget(id = 7L, meta = log.meta, onTap = { src ->
                    log.taps += src
                    if (log.record) log.meta = com.past9.phoneaos.agent.ChatAct.mark(log.meta, src.key, com.past9.phoneaos.agent.ChatAct.SENT, 1_700_000_000_000L)
                }),
            ) {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    OpenUiBlock("root = Card([f])\nf = FollowUpBlock([u1])\nu1 = FollowUpItem(\"Ask about parking\")")
                }
            }
        } } }
        rule.onAllNodesWithText("Ask about parking")[0].performClick()
        rule.onAllNodesWithText("Ask about parking")[0].performClick()
        assertEquals(1, log.taps.size)
        assertEquals("Ask about parking", log.taps.single().label)
        assertTrue(sent.isEmpty())
    }

    /** That same row is a full target, not a caption: its surface is at least 48 dp tall (step 3, §8). */
    @Test fun aFollowUpRowIsAtLeast48Dp() {
        rule.setContent { AppTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.surface) {
            CompositionLocalProvider(LocalOpenUiSend provides { sent += it }) {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    OpenUiBlock("root = Card([f])\nf = FollowUpBlock([u1])\nu1 = FollowUpItem(\"Ask about parking\")")
                }
            }
        } } }
        rule.onAllNodesWithText("Ask about parking")[0].assertHeightIsAtLeast(com.past9.phoneaos.ui.MinTarget)
    }

    /** A tap whose turn failed reads failed and can be tried again (rule 1, §9). */
    @Test fun aFailedTapSaysSoAndCanBeTappedAgain() {
        val log = TapLog(record = true)
        showAsItem("approval", log, outcome = com.past9.phoneaos.agent.ChatAct.FAILED)
        rule.onAllNodesWithText("Send")[0].performClick()
        rule.onAllNodesWithText(ctx.getString(com.past9.phoneaos.R.string.openui_sent_failed))[0].assertExists()
        rule.onAllNodesWithText("Send")[0].performClick()
        assertEquals(2, log.taps.size)
        assertTrue(sent.isEmpty())
    }

    @Test fun messageNamesCardItemAndContextOnce() {
        val a = OpenUiLang.Action.ToAssistant("Research more", mapOf("listing" to "RR1000001", "item" to "R7,200 1-bed"))
        val m = OpenUiLang.messageFor(a, OpenUiLang.Scope(card = "Flats in Northcliff", item = "R7,200 1-bed"))
        assertEquals("Research more\n↳ R7,200 1-bed · Flats in Northcliff · listing: RR1000001", m)
        assertEquals("Do it", OpenUiLang.messageFor(OpenUiLang.Action.ToAssistant("Do it", null), OpenUiLang.Scope()))
    }

    @Test fun placesWithoutCardsGetTitlesNotCode() {
        val t = OpenUiLang.plainText(res("flats.md"))
        assertFalse(t, t.contains("openui") || t.contains("root ="))
        assertTrue(t, t.contains("R7,200 a month") && t.startsWith("Here are three"))
    }

    @Test fun thePromptSectionTeachesOnlyWhatTheAppDraws() {
        val p = OpenUiPrompt.section(ctx)
        assertTrue(p.startsWith("GENERATIVE UI"))
        assertTrue(p.contains("UI BY DEFAULT") && p.contains("One Card per item") && p.contains("approval flow"))
        assertTrue("a tapped button is described", p.contains("the app records the tap, keeps the label the user read"))
        assertTrue("no fake form fields", p.contains("no text inputs") && p.contains("ask_user: use allow_custom: true") && p.contains("fields (text/secret/date)"))
        assertFalse("no em dashes", p.contains('—') || p.contains('–'))
        val signatures = Regex("""(?m)^([A-Z][A-Za-z]+)\(""").findAll(p).map { it.groupValues[1] }.toSet()
        assertTrue(signatures.size >= 20)
        assertEquals("every component in the prompt is drawn", emptySet<String>(), signatures - OpenUiLang.LIBRARY.keys)
        assertFalse("charts are not pushed", signatures.any { it.endsWith("Chart") })
    }

    /**
     * The asset is generated from `tools/gen-agent-prompt.mjs`: if the generator loses the sentence, the next
     * regeneration silently drops the rule the app now enforces (plan step 31/global constraint).
     */
    @Test fun theGeneratorStillCarriesTheOneTapRule() {
        val gen = listOf(java.io.File("../tools/gen-agent-prompt.mjs"), java.io.File("tools/gen-agent-prompt.mjs"),
            java.io.File("../../tools/gen-agent-prompt.mjs")).firstOrNull { it.isFile }
        assertTrue("tools/gen-agent-prompt.mjs not found from the test's working directory", gen != null)
        val text = gen!!.readText()
        assertTrue("the generator must carry the one-tap rule", text.contains("records the tap, keeps the label the user read"))
    }

    @Test fun thePostProcessorKeepsTheNoInputGuard() {
        val post = listOf(java.io.File("../tools/post-agent-prompt.py"), java.io.File("tools/post-agent-prompt.py"),
            java.io.File("../../tools/post-agent-prompt.py")).firstOrNull { it.isFile }
        assertTrue("tools/post-agent-prompt.py not found from the test's working directory", post != null)
        val text = post!!.readText()
        assertTrue(text.contains("## Text input and questions"))
        assertTrue(text.contains("no text inputs") && text.contains("ask_user: use allow_custom: true") && text.contains("fields (text/secret/date)"))
    }

    @Test fun everyTextRoleGetsLiveQuietStateAndAskFlagGuidance() = runBlocking {
        val db = AppDb.inMemory(ctx); val settings = App.graph(ctx).settings
        val rt = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), { null })
        val night = java.time.ZonedDateTime.of(2026, 12, 15, 23, 30, 0, 0, java.time.ZoneId.of("Africa/Johannesburg"))
        settings.setExtraNow("quiet_hours", "23:00-07:00")
        settings.setExtraNow("quiet_mode", "all")
        try {
            val main = rt.systemPrompt("x", now = night)
            assertTrue(main.contains("Quiet hours: 23:00-07:00 (Silence everything, including urgent). Now is inside quiet hours: all reminders, wakes and habits, including urgent ones, wait until 07:00 tomorrow."))
            assertTrue(main.contains("Set multiple: true when several answers can apply together"))
            assertTrue(main.contains("Set allow_custom: true when the 2-4 buttons cannot cover a likely free-text answer"))
            val helper = rt.systemPrompt("x", role = PromptRole.HELPER, now = night)
            assertTrue(helper.contains("Now is inside quiet hours: all reminders, wakes and habits, including urgent ones, wait until 07:00 tomorrow."))
            assertTrue(helper.contains("leave multiple and allow_custom unset so the main agent gets the first chance to answer"))
            assertFalse(helper.contains("Set multiple: true when several answers can apply together"))
            val routine = rt.systemPrompt("x", background = true, now = night)
            assertTrue(routine.contains("Now is inside quiet hours: all reminders, wakes and habits, including urgent ones, wait until 07:00 tomorrow."))
        } finally {
            settings.setExtraNow("quiet_hours", null)
            settings.setExtraNow("quiet_mode", null)
        }
    }

    @Test fun theMainAgentAndRoutinesGetItHelpersDoNot() = runBlocking {
        val db = AppDb.inMemory(ctx); val settings = SettingsStore(ctx)
        val rt = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), { null })
        assertTrue(rt.systemPrompt("find me a flat").contains("GENERATIVE UI"))
        assertTrue(rt.systemPrompt("brief", role = PromptRole.ROUTINE).contains("GENERATIVE UI"))
        assertFalse(rt.systemPrompt("check prices", role = PromptRole.HELPER).contains("GENERATIVE UI"))
    }
}
