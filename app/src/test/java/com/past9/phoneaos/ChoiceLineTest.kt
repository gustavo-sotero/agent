package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ActSource
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.ChatAct
import com.past9.phoneaos.agent.Completion
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A tap on a card button is data (agent/ChatAct.kt): it is written on the item it came from, it leaves exactly one
 * "You chose" line when a turn accepted it, and the line dies with the turn it reports.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChoiceLineTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val phone = FakePhone()

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private fun runtime(p: () -> LlmProvider) =
        AgentRuntime(ApplicationProvider.getApplicationContext(), db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p() })

    private suspend fun waitIdle(rt: AgentRuntime) { withTimeout(15_000) { rt.awaitIdle() } }

    private fun source(item: Long, label: String = "Book a viewing") =
        ActSource(itemId = item, key = ChatAct.key("0/1", label), label = label, path = "0/1", text = "Book the flat for Friday at 10:00")

    private suspend fun tapState(item: Long, label: String = "Book a viewing"): String? {
        val meta = JSONObject(db.chat().get(item)!!.meta)
        return meta.optJSONObject("acted")?.optJSONObject(ChatAct.key("0/1", label))?.optString("s")?.ifEmpty { null }
    }

    /** A model that never answers: the turn fails the way a lost network does. */
    private fun unreachable() = object : LlmProvider {
        override val name = "unreachable"
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion =
            throw java.io.IOException("no network")
    }

    @Test fun aTapRecordsTheButtonAndLeavesOneLine() = runBlocking {
        val rt = runtime { ScriptedProvider(say("Here is the flat."), say("Booked it.")) }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }

        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)

        val items = db.chat().items()
        val line = items.single { it.kind == "choice" }
        assertEquals("Book a viewing", line.text)
        assertEquals(card.id, JSONObject(line.meta).optLong("of"))
        assertEquals(ChatAct.key("0/1", "Book a viewing"), JSONObject(line.meta).optString("key"))
        assertEquals(ChatAct.SENT, tapState(card.id))
        // A tap is not a message: the user row count stays at the one they typed.
        assertEquals(1, items.count { it.kind == "user" })
    }

    @Test fun aFailedTurnLeavesNoLineAndATappableButton() = runBlocking {
        var model: LlmProvider = ScriptedProvider(say("Here is the flat."))
        val rt = runtime { model }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }

        model = unreachable()
        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)

        assertTrue("a failure never claims the choice was made", db.chat().choices().isEmpty())
        assertEquals(ChatAct.FAILED, tapState(card.id))
    }

    @Test fun aRetryAfterAFailureLeavesOneLineOnly() = runBlocking {
        var model: LlmProvider = ScriptedProvider(say("Here is the flat."))
        val rt = runtime { model }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }

        model = unreachable()
        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)
        assertTrue(db.chat().choices().isEmpty())

        model = ScriptedProvider(say("Booked it."))
        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)

        assertEquals(1, db.chat().choices().size)
        assertEquals(ChatAct.SENT, tapState(card.id))
    }

    @Test fun aSecondTapOnTheSameButtonLeavesOneLine() = runBlocking {
        val p = ScriptedProvider(say("Here is the flat."), say("Booked it."), say("Booked it again."))
        val rt = runtime { p }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }

        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)
        // The screen refuses a second tap on a sent button; a replay of the same tap (a resumed screen, a notification)
        // still reaches the runtime, and the chat must not end up with two identical lines or a second turn.
        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)

        assertEquals("one button, one line", 1, db.chat().choices().size)
        assertEquals(ChatAct.SENT, tapState(card.id))
        assertEquals("a replay after SENT must not run the agent again", 2, p.seen.size)
    }

    @Test fun aTapWhoseWriteFailsIsNotSentAndSaysSo() = runBlocking {
        val p = ScriptedProvider(say("Here is the flat."), say("Booked it."))
        val rt = runtime { p }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }
        // The tap's durable write cannot land (the row is gone): the button says so, no turn is counted, no line appears.
        db.chat().delete(card.id)
        val items = db.chat().items().size
        val calls = p.seen.size
        com.past9.phoneaos.ui.AppNotice.clear()

        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)

        assertEquals("the tap is not counted as a message", items, db.chat().items().size)
        assertTrue("a failed tap leaves no choice line", db.chat().choices().isEmpty())
        assertEquals("no turn reaches the model", calls, p.seen.size)
        val notice = com.past9.phoneaos.ui.AppNotice.top?.text
        assertEquals(ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.chat_tap_failed), notice)
        assertEquals(card.id, ChatAct.refusals.value?.itemId)
        assertEquals(ChatAct.key("0/1", "Book a viewing"), ChatAct.refusals.value?.key)
    }

    @Test fun theLineNeverReachesTheModel() = runBlocking {
        val p = ScriptedProvider(say("Here is the flat."), say("Booked it."), say("All set."))
        val rt = runtime { p }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }
        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)
        rt.send("what did I choose?")
        waitIdle(rt)

        val prompt = p.seen.last().second.joinToString("\n") { it.text }
        // The line is for the reader: only the bare label is stored, and the "You chose" prefix is built at render time.
        assertTrue(!prompt.contains("Book a viewing"))
        val transcript = db.chat().turns().joinToString("\n") { it.json }
        assertTrue("the reader's line is not model input either", !transcript.contains("Book a viewing"))
    }

    @Test fun aChoiceLineDiesWithItsTurnEvenWhenItLandedLater() = runBlocking {
        val rt = runtime { ScriptedProvider(say("Here is the flat."), say("Booked it."), say("On it."), say("Here are the details."), say("Again.")) }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }
        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)
        // A message of the user's own, then a second tap on the same card: its line lands after that message, so the
        // id range of the deleted exchange is not enough to find it.
        rt.send("something else")
        waitIdle(rt)
        val user2 = db.chat().items().last { it.kind == "user" }
        rt.sendQuiet("Show me the details first", source(card.id, "Details"))
        waitIdle(rt)
        val laterLine = db.chat().choices().maxByOrNull { it.id }
        assertNotNull(laterLine)
        assertTrue("the line landed after the next user row", laterLine!!.id > user2.id)
        assertEquals(2, db.chat().choices().size)

        val user1 = db.chat().items().first { it.kind == "user" }
        assertTrue(rt.editAndResend(user1.id, "show me the flat again"))
        waitIdle(rt)

        assertTrue("every line of that exchange goes with it", db.chat().choices().isEmpty())
    }

    @Test fun deletingATurnTakesItsChoiceLineAndTheUndoPutsItBack() = runBlocking {
        val rt = runtime { ScriptedProvider(say("Here is the flat."), say("Booked it.")) }
        rt.send("show me the flat")
        waitIdle(rt)
        val card = db.chat().items().last { it.kind == "agent" }
        rt.sendQuiet("Book the flat for Friday at 10:00", source(card.id))
        waitIdle(rt)
        assertEquals(1, db.chat().choices().size)
        val user = db.chat().items().first { it.kind == "user" }

        // The menu's Delete is undoable: the line is swept with the turn, and the same snapshot puts it back.
        val gone = rt.deleteTurn(user.id)
        assertNotNull(gone)
        assertTrue("a deleted turn keeps the line in its snapshot", gone!!.items.any { it.kind == "choice" })
        assertTrue("the deleted turn leaves no line behind", db.chat().choices().isEmpty())

        rt.restoreTurn(gone)
        assertEquals("the undo restores the line with its turn", 1, db.chat().choices().size)
    }
}
