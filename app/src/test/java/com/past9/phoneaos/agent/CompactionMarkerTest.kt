package com.past9.phoneaos.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.FakePhone
import com.past9.phoneaos.ScriptedProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.data.TurnRow
import com.past9.phoneaos.ui.NewBelow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B1: compaction leaves one visible notice, never an unread message and never a duplicate in a chain. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CompactionMarkerTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private lateinit var runtime: AgentRuntime

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDb.inMemory(ctx)
        settings = SettingsStore(ctx).apply { resetAll() }
        settings.setMode(PowerMode.API_KEY)
        settings.setProvider(Provider.ANTHROPIC)
        settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        runtime = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider() })
    }

    private suspend fun turn(thread: String = "main") = db.chat().insertTurn(TurnRow(thread = thread, json = "{}"))

    private suspend fun markers() = db.chat().items().filter { it.kind == "notice" && JSONObject(it.meta).optString("type") == "compact_marker" }

    @Test fun compactWithTurnsInsertsOneLocalizedNoticeThatIsNotAMessage() = runBlocking {
        turn(); turn()
        runtime.compact()
        val marker = markers().single()
        assertEquals("notice", marker.kind)
        assertEquals(1, JSONObject(marker.meta).getInt("v"))
        assertTrue(marker.text, marker.text.contains("Conversation compacted"))
        assertEquals(0, db.chat().turnCount("main"))
        assertFalse("marker is not a message/new", NewBelow.isMessageRow(marker))
        assertTrue(NewBelow.unreadAfter(listOf(marker), 0).isEmpty())
    }

    @Test fun compactWithZeroTurnsInsertsNothing() = runBlocking {
        runtime.compact()
        assertTrue(markers().isEmpty())
    }

    @Test fun chainedCompactDoesNotDuplicateButNewMessageAllowsAnother() = runBlocking {
        turn()
        runtime.compact()
        assertEquals(1, markers().size)

        turn()
        runtime.compact()
        assertEquals("no new visible message between compactions", 1, markers().size)

        db.chat().insert(ChatItem(kind = "user", text = "next day"))
        turn()
        runtime.compact()
        assertEquals(2, markers().size)
        assertTrue("newest last", markers().last().id > markers().first().id)
    }

    @Test fun markerIsNotInTheModelPromptAndClearRemovesIt() = runBlocking {
        turn()
        runtime.compact()
        val marker = markers().single()
        val prompt = runtime.systemPrompt("x")
        assertFalse("marker text must not reach the prompt", prompt.contains(marker.text))
        val before = runtime.newConversation()
        assertTrue(before != null)
        assertTrue(db.chat().items().none { it.id == marker.id })
        assertTrue(markers().isEmpty())
    }
}
