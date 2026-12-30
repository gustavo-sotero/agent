package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.Completion
import com.past9.phoneaos.agent.LlmProvider
import com.past9.phoneaos.agent.Msg
import com.past9.phoneaos.agent.SilentMarker
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.ui.NewBelow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
class RoutinesSilentTest {
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private val phone = FakePhone()

    private class ReplyProvider(private val reply: String) : LlmProvider {
        override val name = "fake"
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int) =
            Completion(say(reply), "end_turn")
    }

    private class FailingProvider : LlmProvider {
        override val name = "fake"
        override suspend fun complete(system: String, messages: List<Msg>, tools: List<ToolSpec>, model: String, maxTokens: Int): Completion =
            throw IllegalStateException("provider offline")
    }

    @Before fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = AppDb.inMemory(ctx); settings = SettingsStore(ctx)
        settings.resetAll()
        settings.setMode(com.past9.phoneaos.data.PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC)
        settings.setApiKey(Provider.ANTHROPIC, "sk-test"); settings.setUserName("Sam")
        settings.setExtra("quiet_hours", "00:00-00:00")
    }

    private fun runtime(p: LlmProvider) = AgentRuntime(
        ApplicationProvider.getApplicationContext(), db, settings,
        CoroutineScope(SupervisorJob() + Dispatchers.IO), phone, providerFactory = { p })

    @Test fun exactMarkersAreSilentAndProseIsNot() {
        assertTrue(SilentMarker.isSilent("[[no-update]]"))
        assertTrue(SilentMarker.isSilent("  [SILENT]\n"))
        assertTrue(SilentMarker.isSilent("[[no-update]]  "))
        assertFalse(SilentMarker.isSilent("Nothing new [[no-update]]"))
        assertFalse(SilentMarker.isSilent("[[no-update]] because all clear"))
        assertTrue(SilentMarker.isSilent("[silent]"))
        assertFalse(SilentMarker.isSilent(""))
        assertTrue(SilentMarker.isSilent("[[NO-UPDATE]]"))
    }

    @Test fun quietAnswerIsKeptInHistoryButNotUnreadOrNotified() = runBlocking {
        val out = runtime(ReplyProvider("[[no-update]]")).runBackground("Mail check", "check mail", silentIf = SilentMarker::isSilent)
        assertEquals("[[no-update]]", out)
        val items = db.chat().all().first()
        val row = items.single()
        assertEquals("agent", row.kind)
        assertEquals("[[no-update]]", row.text)
        assertTrue(JSONObject(row.meta).optBoolean("quiet"))
        assertEquals("Mail check", JSONObject(row.meta).optString("routine"))
        assertFalse("quiet answer is not news", NewBelow.isMessageRow(row))
        assertTrue("quiet rows stay out of the unread divider", NewBelow.unreadAfter(items, 0).isEmpty())
        assertTrue("no notification on quiet answer", phone.notes.isEmpty())
    }

    @Test fun normalAndMarkerInProseNotifyAndStayUnread() = runBlocking {
        runtime(ReplyProvider("Nothing new [[no-update]]")).runBackground("Mail check", "check mail", silentIf = SilentMarker::isSilent)
        val row = db.chat().all().first().single { it.kind == "agent" }
        assertFalse(JSONObject(row.meta).optBoolean("quiet"))
        assertTrue(NewBelow.isMessageRow(row))
        val cards = db.chat().items()
            .filter { it.kind == com.past9.phoneaos.notify.CardMeta.KIND }
        assertEquals(1, cards.size)
        assertEquals("routine", JSONObject(cards.single().meta).optString("type"))
        assertTrue(phone.notes.isEmpty())
    }

    @Test fun silentRoutineFailuresStillPostFailureNotice() = runBlocking {
        val out = runtime(FailingProvider()).runBackground("Mail check", "check mail", silentIf = { true })
        assertTrue(out.contains("provider offline"))
        val items = db.chat().all().first()
        val notice = items.singleOrNull { it.kind == "notice" }
        assertNotNull("silent markers only apply to successful output, never failures", notice)
        assertTrue(notice!!.text.contains("provider offline"))
        assertTrue("no rollup notification/escalation", phone.notes.isEmpty())
    }

    @Test fun manualRunWithMarkerIsNeverQuietAndKeepsFullHistory() = runBlocking {
        // Manual runs pass silentIf = null (see RoutineWorker: only automatic runs use SilentMarker::isSilent).
        val out = runtime(ReplyProvider("[[no-update]]")).runBackground("Mail check", "check mail", silentIf = null)
        assertEquals("[[no-update]]", out)
        val row = db.chat().all().first().single { it.kind == "agent" }
        assertEquals("[[no-update]]", row.text)
        assertFalse("manual marker is not a quiet row", JSONObject(row.meta).optBoolean("quiet"))
        assertTrue(NewBelow.isMessageRow(row))
        val cards = db.chat().items()
            .filter { it.kind == com.past9.phoneaos.notify.CardMeta.KIND }
        assertEquals(1, cards.size)
        assertTrue(phone.notes.isEmpty())
    }

    @Test fun quietRowIsExcludedFromPreviewUnreadAndNotificationPaths() = runBlocking {
        val out = runtime(ReplyProvider("[[no-update]]")).runBackground("Mail check", "check mail", silentIf = SilentMarker::isSilent)
        assertEquals("[[no-update]]", out)
        val items = db.chat().all().first()
        val row = items.single()
        assertTrue("full answer is retained in history", row.text == "[[no-update]]")
        assertTrue(JSONObject(row.meta).optBoolean("quiet"))
        // NewBelow drives the chat preview/unread pill and unread divider; quiet rows stay out of all three.
        assertFalse(NewBelow.isMessageRow(row))
        assertEquals(0, NewBelow.countNewMessages(items, emptySet()))
        assertTrue(NewBelow.unreadAfter(items, 0).isEmpty())
        // No notification/sound path is entered for a quiet run.
        assertTrue(phone.notes.isEmpty())
    }

}
