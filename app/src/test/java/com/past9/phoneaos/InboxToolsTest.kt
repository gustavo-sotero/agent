package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.InboxItemRow
import android.app.AlarmManager
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.tools.InboxArchiveTool
import com.past9.phoneaos.tools.InboxListTool
import com.past9.phoneaos.tools.InboxMuteTool
import com.past9.phoneaos.tools.InboxRestoreTool
import com.past9.phoneaos.tools.InboxSnoozeTool
import com.past9.phoneaos.tools.InboxToTaskTool
import com.past9.phoneaos.tools.InboxTriageTool
import com.past9.phoneaos.tools.InboxUnmuteTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
        val id = item()
        val json = JSONObject(InboxListTool(ctx).run(JSONObject(), toolCtx))
        val items = json.getJSONArray("items")
        assertEquals(1, items.length())
        val first = items.getJSONObject(0)
        assertEquals(id, first.getLong("id"))
        assertEquals("Banco", first.getString("app"))
        assertEquals("Pagar boleto", first.getString("title"))
        assertEquals("20 EUR", first.getString("body"))
        assertEquals("new", first.getString("state"))
        assertTrue(first.has("received_at"))
        assertTrue(first.has("priority"))
        assertTrue(first.has("why"))
        assertTrue(first.has("task_id"))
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

    @Test fun muteDeduplicatesAndReturnsTheWholeMutedList() = runBlocking {
        InboxMuteTool(ctx).run(JSONObject().put("app", "com.bank.test"), toolCtx)
        val json = JSONObject(InboxMuteTool(ctx).run(JSONObject().put("app", "com.bank.test"), toolCtx))
        assertEquals("""["com.bank.test"]""", json.getJSONArray("apps").toString())
        assertEquals(1, App.graph(ctx).settings.inboxMuted().size)
    }

    @Test fun unmuteByPackageAndLabelAndUnknown() = runBlocking {
        val mute = InboxMuteTool(ctx)
        val unmute = InboxUnmuteTool(ctx)
        mute.run(JSONObject().put("app", "com.bank.test"), toolCtx)
        mute.run(JSONObject().put("app", "com.shop"), toolCtx)
        // idempotent by package
        val first = JSONObject(unmute.run(JSONObject().put("app", "com.bank.test"), toolCtx))
        assertEquals("com.bank.test", first.getString("unmuted"))
        assertEquals("""["com.shop"]""", first.getJSONArray("apps").toString())
        val again = JSONObject(unmute.run(JSONObject().put("app", "com.bank.test"), toolCtx))
        assertEquals("""["com.shop"]""", again.getJSONArray("apps").toString())
        // blank app is refused and leaves the list alone
        val blank = JSONObject(unmute.run(JSONObject().put("app", "  "), toolCtx))
        assertEquals("app is required", blank.getString("error"))
        // unknown label not in the muted list is refused with the current list
        val unknown = JSONObject(unmute.run(JSONObject().put("app", "Nobody"), toolCtx))
        assertEquals("unknown app Nobody", unknown.getString("error"))
        assertEquals("""["com.shop"]""", unknown.getJSONArray("apps").toString())
        // a raw name that IS muted can be removed (legacy)
        mute.run(JSONObject().put("app", "Banco"), toolCtx)
        val legacy = JSONObject(unmute.run(JSONObject().put("app", "Banco"), toolCtx))
        assertEquals("Banco", legacy.getString("unmuted"))
        assertTrue("com.shop" in App.graph(ctx).settings.inboxMuted())
        assertFalse("Banco" in App.graph(ctx).settings.inboxMuted())
    }

    @Test fun toTaskIsIdempotentAndKeepsOneTask() = runBlocking {
        val id = item()
        val tool = InboxToTaskTool(ctx)
        val first = JSONObject(tool.run(JSONObject().put("id", id), toolCtx))
        val taskId = first.getLong("task_id")
        assertEquals("actioned", first.getString("state"))
        assertEquals(1, db.tasks().allTasks().count { it.source == "inbox" })
        val second = JSONObject(tool.run(JSONObject().put("item_id", id), toolCtx))
        assertEquals(taskId, second.getLong("task_id"))
        assertEquals(1, db.tasks().allTasks().count { it.source == "inbox" })
        assertEquals("no inbox item 999", JSONObject(tool.run(JSONObject().put("id", 999), toolCtx)).getString("error"))
    }

    @Test fun snoozeValidatesMinutesStrictlyAndRestoreCancelsTheAlarm() = runBlocking {
        val id = item()
        val snooze = InboxSnoozeTool(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val alarmIntent = ExactAlarms.intent(ctx, ExactAlarms.ACTION_INBOX, id, 0)
        for (bad in listOf(JSONObject(), JSONObject().put("id", id), JSONObject().put("id", id).put("minutes", 0),
            JSONObject().put("id", id).put("minutes", 10081), JSONObject().put("id", id).put("minutes", "30"),
            JSONObject().put("id", id).put("minutes", 1.5))) {
            val out = JSONObject(snooze.run(bad, toolCtx))
            assertTrue("bad minutes accepted: $bad -> $out", out.has("error"))
        }
        assertEquals("new", db.inbox().byId(id)!!.state)
        assertTrue(shadowOf(am).scheduledAlarms.none { it.operation == alarmIntent })

        assertEquals("Snoozed \"Pagar boleto\" for 30 minutes.", snooze.run(JSONObject().put("id", id).put("minutes", 30), toolCtx))
        assertEquals("snoozed", db.inbox().byId(id)!!.state)
        assertTrue(shadowOf(am).scheduledAlarms.any { it.operation == alarmIntent })

        assertEquals("Restored Pagar boleto to the inbox.", InboxRestoreTool(ctx).run(JSONObject().put("id", id), toolCtx))
        assertEquals("new", db.inbox().byId(id)!!.state)
        assertTrue("restore cancels the snooze alarm", shadowOf(am).scheduledAlarms.none { it.operation == alarmIntent })
        // idempotent on an already-new item
        assertEquals("Restored Pagar boleto to the inbox.", InboxRestoreTool(ctx).run(JSONObject().put("id", id), toolCtx))
        assertEquals("no inbox item 999", JSONObject(InboxRestoreTool(ctx).run(JSONObject().put("id", 999), toolCtx)).getString("error"))
        assertEquals("no inbox item 999", JSONObject(snooze.run(JSONObject().put("id", 999).put("minutes", 10), toolCtx)).getString("error"))
    }

    @Test fun archiveAndRestoreFlipTheStateWithoutApproval() = runBlocking {
        val id = item()
        val archive = InboxArchiveTool(ctx)
        assertEquals("Archived Pagar boleto.", archive.run(JSONObject().put("id", id), toolCtx))
        assertEquals("dismissed", db.inbox().byId(id)!!.state)
        // archive is idempotent on an already dismissed item
        assertEquals("Archived Pagar boleto.", archive.run(JSONObject().put("id", id), toolCtx))
        assertEquals("dismissed", db.inbox().byId(id)!!.state)
        assertEquals("Restored Pagar boleto to the inbox.", InboxRestoreTool(ctx).run(JSONObject().put("id", id), toolCtx))
        assertEquals("new", db.inbox().byId(id)!!.state)
        assertEquals("no inbox item 999", JSONObject(archive.run(JSONObject().put("id", 999), toolCtx)).getString("error"))
    }
}
