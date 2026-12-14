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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TurnStalledNoticeTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val phone = FakePhone()

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
    }

    private class StallsOnce : LlmProvider {
        override val name = "stalls"
        var calls = 0
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion {
            calls++
            if (calls == 1) throw TurnStalled(Stall.NO_PROGRESS, "no progress for 4 min")
            return Completion(Msg(Role.ASSISTANT, listOf(Block.Text("back"))), "end_turn")
        }
    }

    @Test fun aStallBecomesAVisibleRetryableNotice() = runBlocking {
        val p = StallsOnce()
        val rt = AgentRuntime(ApplicationProvider.getApplicationContext(), db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, { p })
        rt.send("hello")
        withTimeout(15_000) { rt.awaitIdle() }
        assertFalse(rt.status.value.working)
        val notice = db.chat().items().single { it.kind == "notice" }
        val expected = ApplicationProvider.getApplicationContext<android.content.Context>().getString(R.string.rt_turn_stalled)
        assertEquals(expected, notice.text)
        val meta = JSONObject(notice.meta)
        assertTrue(meta.optBoolean("error"))
        assertEquals("no progress for 4 min", meta.optString("detail"))
        val said = db.chat().items().single { it.kind == "user" }
        assertTrue(rt.resend(said.id, again = false))
        withTimeout(15_000) { rt.awaitIdle() }
        assertNotNull(db.chat().items().singleOrNull { it.kind == "agent" })
    }
}
