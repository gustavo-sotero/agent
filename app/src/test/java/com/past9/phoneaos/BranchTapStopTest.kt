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
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * Step 4's settle rule, on the branch path: a tap that forked a branch is settled by that branch's own turn. A
 * `stop()` cancels the branch exactly like it cancels a main turn, and pass 11 fixed only the main path — a Room
 * write in a cancelled coroutine never lands, so the button read "sending" until the stale ceiling (50 min).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BranchTapStopTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val phone = FakePhone()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        db = AppDb.inMemory(app); settings = SettingsStore(app)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test"); settings.setUserName("Sam")
    }

    /** A model whose answer never arrives on its own: the turn stays in the provider call until it is cancelled. */
    private class SlowProvider : LlmProvider {
        override val name = "slow"
        val calls = AtomicInteger()
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
            calls.incrementAndGet()
            while (true) delay(20)
        }
    }

    private suspend fun awaitUntil(what: String, ok: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { if (ok()) return; delay(20) }
        throw AssertionError("never happened: $what")
    }

    @Test fun aStoppedBranchLeavesTheButtonTappable() = runBlocking {
        val card = db.chat().insert(ChatItem(kind = "agent", text = "Shorter or longer?", meta = "{}"))
        val p = SlowProvider()
        val rt = AgentRuntime(app, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })
        val key = ChatAct.key("0/1", "Shorter")

        rt.send("plan the trip")
        awaitUntil("the first turn is in the model") { p.calls.get() == 1 }
        // "wait, ..." supersedes the running line: the tap forks a branch and only that branch can settle it.
        rt.sendQuiet("wait, make it shorter", ActSource(card, key, "Shorter", "0/1"))
        awaitUntil("the branch exists") { db.chat().branches().isNotEmpty() }
        awaitUntil("the branch is in the model") { p.calls.get() >= 2 }
        rt.stop()
        withTimeout(20_000) { rt.awaitIdle() }

        val state = ChatAct.state(db.chat().get(card)!!.meta, key)
        assertEquals("a stopped branch leaves the button tappable, not 'sending'", ChatAct.FAILED, state?.state)
        assertEquals("no line claims a tap that never finished", 0, db.chat().items().count { it.kind == "choice" })
    }
}
