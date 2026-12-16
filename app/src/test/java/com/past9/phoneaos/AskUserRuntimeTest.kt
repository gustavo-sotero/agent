package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AnswerOutcome
import com.past9.phoneaos.agent.AskQuestion
import com.past9.phoneaos.agent.Block
import com.past9.phoneaos.agent.QuestionAnswer
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.ui.AppNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AskUserRuntimeTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val phone = FakePhone()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        AppNotice.clear()
        db = AppDb.inMemory(app); settings = SettingsStore(app)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test"); settings.setUserName("Sam")
    }

    private fun runtime(p: ScriptedProvider) = AgentRuntime(app, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })

    private fun asking(multiple: Boolean = false, allowCustom: Boolean = false) = ScriptedProvider(
        call("ask_user", JSONObject().put("question", "Which ones?").put("options", JSONArray(listOf("First", "Second")))
            .put("multiple", multiple).put("allow_custom", allowCustom)),
        say("Done."))

    private suspend fun awaitQuestion(): ChatItem {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            db.chat().items().firstOrNull { it.kind == "question" }?.let { return it }
            delay(20)
        }
        fail("the question card never appeared"); error("unreachable")
    }

    private fun toolResults(p: ScriptedProvider) = p.seen.flatMap { (_, msgs) -> msgs.flatMap { it.blocks } }
        .filterIsInstance<Block.ToolResult>().filter { it.content.contains("The user answered") }

    @Test fun multiAndCustomWriteAnswerAnswersCustomAndReachTheModel() = runBlocking {
        val p = asking(multiple = true, allowCustom = true)
        val rt = runtime(p)
        rt.send("pick")
        val q = awaitQuestion()
        val meta = JSONObject(db.chat().get(q.id)!!.meta)
        assertTrue(meta.getBoolean("multiple")); assertTrue(meta.getBoolean("allowCustom"))
        val out = rt.submitQuestionAnswer(q.id, QuestionAnswer(listOf("Second", "First"), "  mine  "))
        assertTrue(out is AnswerOutcome.Accepted)
        withTimeout(15_000) { rt.awaitIdle() }
        val after = JSONObject(db.chat().get(q.id)!!.meta)
        assertEquals("First, Second, Other: mine", after.getString("answer"))
        assertEquals(listOf("First", "Second", "Other: mine"), after.getJSONArray("answers").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals("mine", after.getString("custom"))
        assertEquals(1, toolResults(p).size)
        assertTrue(toolResults(p).single().content.contains("First, Second, Other: mine"))
    }

    @Test fun invalidAnswerKeepsQuestionWaitingAndFirstAnswerWinsConcurrently() = runBlocking {
        val p = asking(multiple = true)
        val rt = runtime(p)
        rt.send("pick")
        val q = awaitQuestion()
        val bad = rt.submitQuestionAnswer(q.id, QuestionAnswer(emptyList()))
        assertTrue(bad is AnswerOutcome.Invalid)
        assertFalse(JSONObject(db.chat().get(q.id)!!.meta).has("answer"))
        val results = listOf("First", "Second").map { opt ->
            async(Dispatchers.IO) { rt.submitQuestionAnswer(q.id, QuestionAnswer(listOf(opt))) }
        }.awaitAll()
        assertEquals(1, results.count { it is AnswerOutcome.Accepted })
        assertEquals(1, results.count { it == AnswerOutcome.Conflict })
        withTimeout(15_000) { rt.awaitIdle() }
        assertEquals(1, toolResults(p).size)
        assertTrue(db.chat().get(q.id)!!.meta.contains("\"answer\""))
    }

    @Test fun singleLegacyStringAnswerStillWorksAndSecondTapFails() = runBlocking {
        val p = asking()
        val rt = runtime(p)
        rt.send("pick")
        val q = awaitQuestion()
        val first = rt.submitQuestionAnswer(q.id, QuestionAnswer(listOf("First")))
        assertTrue(first is AnswerOutcome.Accepted)
        assertEquals("First", JSONObject(db.chat().get(q.id)!!.meta).getString("answer"))
        assertTrue(rt.submitQuestionAnswer(q.id, QuestionAnswer(listOf("Second"))) is AnswerOutcome.Conflict)
        withTimeout(15_000) { rt.awaitIdle() }
        assertEquals(1, toolResults(p).size)
    }

    @Test fun writeFailureRestoresTheWaitingQuestionSoTheAnswerCanBeRetried() = runBlocking {
        val p = asking()
        val rt = runtime(p)
        rt.send("pick")
        val q = awaitQuestion()
        // A rejected UPDATE from the store is the failure path: the card must stay pending, while the accepted
        // retry still completes the single deferred exactly once.
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_question_update BEFORE UPDATE ON chat_items WHEN OLD.id = ${q.id} " +
                "BEGIN SELECT RAISE(ABORT, 'write failed'); END")
        try {
            val failed = rt.submitQuestionAnswer(q.id, QuestionAnswer(listOf("First")))
            assertTrue(failed is AnswerOutcome.WriteFailed)
            assertEquals(q.id, rt.pendingQuestionId())
            assertFalse(JSONObject(db.chat().get(q.id)!!.meta).has("answer"))
            assertEquals(0, toolResults(p).size)
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_question_update")
        }
        val retried = rt.submitQuestionAnswer(q.id, QuestionAnswer(listOf("First")))
        assertTrue(retried is AnswerOutcome.Accepted)
        withTimeout(15_000) { rt.awaitIdle() }
        assertEquals("First", JSONObject(db.chat().get(q.id)!!.meta).getString("answer"))
        assertEquals(1, toolResults(p).size)
    }

    @Test fun multiCustomQuestionCarriesFlagsOnTheRow() = runBlocking {
        val p = asking(multiple = true, allowCustom = true)
        val rt = runtime(p)
        rt.send("pick")
        val q = awaitQuestion()
        val meta = AskQuestion.from(JSONObject(q.meta))
        assertTrue(meta.multiple && meta.allowCustom)
        assertTrue(meta.options.contains("No"))
        rt.submitQuestionAnswer(q.id, QuestionAnswer(listOf("No")))
        withTimeout(15_000) { rt.awaitIdle() }
    }
}
