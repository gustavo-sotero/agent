package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.Block
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.ui.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * C.1 of the audit: a card could show an answer the agent never received. `pending` is the only proof the agent is
 * still waiting, and it lives in memory, so the question card has exactly one answer and a tap that arrives after
 * the question settled writes nothing at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuestionDoubleTapTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val phone = FakePhone()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        AppNotice.clear()
        db = AppDb.inMemory(app); settings = SettingsStore(app)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test"); settings.setUserName("Sam")
    }

    private fun runtime(p: ScriptedProvider) =
        AgentRuntime(app, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })

    /** A turn that asks, so the question is really pending, then answers it on the next step. */
    private fun asking() = ScriptedProvider(
        call("ask_user", JSONObject().put("question", "Which one?").put("options", JSONArray(listOf("First", "Second")))),
        say("Done."))

    private suspend fun awaitQuestion(): ChatItem {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            db.chat().items().firstOrNull { it.kind == "question" }?.let { return it }
            delay(20)
        }
        fail("the question card never appeared")
        error("unreachable")
    }

    @Test fun twoTapsInARowAnswerOnce() = runBlocking {
        val p = asking()
        val rt = runtime(p)
        rt.send("pick one")
        val q = awaitQuestion()

        rt.answer(q.id, "First")
        delay(50)
        rt.answer(q.id, "Second")
        withTimeout(15_000) { rt.awaitIdle() }

        // The chip and what the agent received are the same answer: the second tap changed neither.
        val meta = JSONObject(db.chat().get(q.id)!!.meta)
        assertEquals("the card shows the answer the agent got", "First", meta.optString("answer"))
        val answered = p.seen.flatMap { (_, msgs) -> msgs.flatMap { it.blocks } }
            .filterIsInstance<Block.ToolResult>().count { it.content.contains("The user answered") }
        assertEquals("the agent was told once", 1, answered)
    }

    @Test fun aTapAfterTheQuestionSettledWritesNothingAndSaysSo() = runBlocking {
        val p = asking()
        val rt = runtime(p)
        rt.send("pick one")
        val q = awaitQuestion()

        // The question stopped waiting: the turn was stopped, the app was killed, or the shade replayed an old answer.
        rt.stop()
        rt.answer(q.id, "First")

        val want = app.getString(R.string.question_no_longer_waiting)
        withTimeout(5_000) { while (AppNotice.top?.text != want) delay(20) }
        val meta = JSONObject(db.chat().get(q.id)!!.meta)
        assertFalse("nothing is recorded without the agent hearing it", meta.has("answer"))
        assertEquals("one notice, not a queue of them", 1, AppNotice.current.value.count { it.text == want })
        val answered = p.seen.flatMap { (_, msgs) -> msgs.flatMap { it.blocks } }
            .filterIsInstance<Block.ToolResult>().count { it.content.contains("The user answered") }
        assertEquals("the agent was not told", 0, answered)
    }

    @Test fun aSecondDeadTapSaysSoOnceOnly() = runBlocking {
        val p = asking()
        val rt = runtime(p)
        rt.send("pick one")
        val q = awaitQuestion()
        rt.stop()

        rt.answer(q.id, "First")
        rt.answer(q.id, "Second")

        val want = app.getString(R.string.question_no_longer_waiting)
        withTimeout(5_000) { while (AppNotice.top?.text != want) delay(20) }
        assertEquals("the same sentence is not stacked twice", 1, AppNotice.current.value.count { it.text == want })
        assertFalse("still nothing recorded", JSONObject(db.chat().get(q.id)!!.meta).has("answer"))
    }
}
