package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.*
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResendTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val phone = FakePhone()

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private fun runtime(p: LlmProvider) = AgentRuntime(ApplicationProvider.getApplicationContext(), db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })

    private suspend fun waitIdle(rt: AgentRuntime) { withTimeout(15_000) { rt.awaitIdle() } }

    private class Flaky(private val answer: String) : LlmProvider {
        override val name = "flaky"
        /** Every request the model was sent, so a retry can be checked for the photo it must carry. */
        val requests = mutableListOf<List<Msg>>()
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
            requests += messages.toList()
            if (requests.size == 1) throw ProviderException("boom", 500)
            return Completion(Msg(Role.ASSISTANT, listOf(Block.Text(answer))), "end_turn")
        }
    }

    @Test fun retryKeepsOneBubbleAndItsPhoto() = runBlocking {
        val photo = java.io.File.createTempFile("photo", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val p = Flaky("recovered")
        val rt = runtime(p)
        rt.send("look at this", images = listOf(photo.absolutePath))
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        assertTrue(db.chat().items().any { it.kind == "notice" })
        assertTrue(rt.resend(user.id, again = false))
        waitIdle(rt)
        val items = db.chat().items()
        assertEquals(1, items.count { it.kind == "user" })
        assertEquals("recovered", items.single { it.kind == "agent" }.text)
        assertTrue(db.chat().turnsOf(user.id).isNotEmpty())
        val retried = p.requests.last().flatMap { m -> m.blocks.filterIsInstance<Block.Image>().map { it.path } }
        assertTrue(retried.contains(photo.absolutePath))
        photo.delete()
        Unit
    }

    @Test fun regenerateReplacesTheAnswerAndLeavesOneExchange() = runBlocking {
        val p = ScriptedProvider(say("one"), say("two"))
        val rt = runtime(p)
        rt.send("hello")
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        assertEquals("one", db.chat().items().single { it.kind == "agent" }.text)
        assertTrue(rt.resend(user.id, again = true))
        waitIdle(rt)
        val items = db.chat().items()
        assertEquals(1, items.count { it.kind == "user" })
        assertEquals("two", items.single { it.kind == "agent" }.text)
        assertNotNull(db.chat().get(user.id))
    }

    @Test fun deleteAndUndoRestoreTheSameRows() = runBlocking {
        val p = ScriptedProvider(say("answer"))
        val rt = runtime(p)
        rt.send("delete me")
        waitIdle(rt)
        val user = db.chat().items().single { it.kind == "user" }
        val deleted = rt.deleteTurn(user.id)
        assertNotNull(deleted)
        assertTrue(db.chat().items().none { it.id == user.id })
        rt.restoreTurn(deleted!!)
        val back = db.chat().get(user.id)
        assertEquals("delete me", back!!.text)
        assertEquals("answer", db.chat().items().single { it.kind == "agent" }.text)
    }
}
