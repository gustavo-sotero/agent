package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.InboxItemRow
import com.past9.phoneaos.tools.InboxListTool
import com.past9.phoneaos.tools.InboxMuteTool
import com.past9.phoneaos.tools.InboxTriageTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The three inbox tools: read the waiting items, run triage, mute an app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InboxToolsTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb

    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = App.graph(ctx).db
        runBlocking { db.inbox().prune(Long.MAX_VALUE) }
        App.graph(ctx).settings.setInboxMuted(emptySet())
        App.graph(ctx).settings.setNotifApp("com.bank.test", true)
    }

    @After fun tearDown() {
        App.graph(ctx).settings.setInboxMuted(emptySet())
        runBlocking { db.inbox().prune(Long.MAX_VALUE) }
    }

    private fun item(title: String = "Pagar boleto"): Long = runBlocking {
        db.inbox().upsert(
            InboxItemRow(
                source = "notification",
                sourceRef = "t${System.nanoTime()}",
                app = "Banco",
                title = title,
                body = "20 EUR",
                receivedAt = System.currentTimeMillis(),
                createdAt = System.currentTimeMillis(),
            ),
        )
    }

    @Test fun inboxListReturnsTheWaitingItems() = runBlocking {
        item()
        val json = JSONObject(InboxListTool(ctx).run(JSONObject(), toolCtx))
        val items = json.getJSONArray("items")
        assertEquals(1, items.length())
        assertEquals("Pagar boleto", items.getJSONObject(0).getString("title"))
        assertEquals("new", items.getJSONObject(0).getString("state"))
    }

    @Test fun triageWithNothingToDoReportsZero() = runBlocking {
        val json = JSONObject(InboxTriageTool(ctx).run(JSONObject(), toolCtx))
        assertEquals(0, json.getInt("triaged"))
    }

    @Test fun muteAddsTheAppToTheMutedList() = runBlocking {
        val json = JSONObject(InboxMuteTool(ctx).run(JSONObject().put("app", "Banco"), toolCtx))
        assertEquals("Banco", json.getString("muted"))
        assertTrue("Banco" in App.graph(ctx).settings.inboxMuted())
    }

    @Test fun muteNeedsAnApp() = runBlocking {
        val json = JSONObject(InboxMuteTool(ctx).run(JSONObject(), toolCtx))
        assertTrue(json.has("error"))
    }
}
