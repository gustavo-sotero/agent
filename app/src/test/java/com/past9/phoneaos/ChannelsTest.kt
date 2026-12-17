package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AppKnowledge
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.channels.ChannelAdapter
import com.past9.phoneaos.channels.ChannelGuards
import com.past9.phoneaos.channels.ChannelProtocol
import com.past9.phoneaos.channels.ChannelResult
import com.past9.phoneaos.channels.ChannelService
import com.past9.phoneaos.channels.DeliveryOutcome
import com.past9.phoneaos.channels.DeliveryPayload
import com.past9.phoneaos.channels.LocalChannelAdapter
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.ChannelTools
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.ArrayDeque

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChannelsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private lateinit var settings: SettingsStore
    private var helper: SupportSQLiteOpenHelper? = null
    private var migrated: AppDb? = null
    private var now = 1_000L

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 1
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private class ScriptedAdapter(val script: List<DeliveryOutcome>) : ChannelAdapter {
        override val channel = "local"
        private val queue = ArrayDeque(script)
        override suspend fun deliver(payload: DeliveryPayload): DeliveryOutcome = if (queue.isEmpty()) DeliveryOutcome.Delivered else queue.removeFirst()
    }

    @Before fun setUp() {
        db = AppDb.inMemory(ctx)
        settings = SettingsStore(ctx).also { it.resetAll() }
        now = 1_000L
    }

    @After fun tearDown() {
        migrated?.close(); helper?.close()
        ctx.deleteDatabase(NAME)
    }

    private fun service(adapter: ChannelAdapter? = null, taskDone: suspend (Long) -> Boolean = { true }) =
        ChannelService(
            db,
            clock = { now },
            adapters = mapOf("local" to (adapter ?: LocalChannelAdapter())),
            taskDone = taskDone,
        )

    @Test fun messagesAreImmutableAndSeparateFromRetryingDeliveries() = runBlocking {
        val adapter = ScriptedAdapter(listOf(DeliveryOutcome.Retryable("offline"), DeliveryOutcome.Delivered))
        val svc = service(adapter)
        val thread = (svc.openTaskThread(1, "Task one") as ChannelResult.Ok).value
        val sent = (svc.send(thread.id, "user", "hello there") as ChannelResult.Ok).value
        assertTrue(sent.created)
        assertEquals(1, sent.deliveries.size)
        assertEquals("pending", sent.deliveries.single().status)
        assertEquals(0, sent.deliveries.single().attempts)

        val retry = (svc.deliver(sent.deliveries.single().id) as ChannelResult.Ok).value
        assertEquals("retrying", retry.status)
        assertEquals(1, retry.attempts)
        assertEquals("offline", retry.lastError)
        assertEquals(now + ChannelService.backoffMs(1), retry.nextAttemptAt)
        assertEquals("hello there", db.channels().message(sent.message.id)!!.body)

        val delivered = (svc.deliver(sent.deliveries.single().id) as ChannelResult.Ok).value
        assertEquals("delivered", delivered.status)
        assertEquals(2, delivered.attempts)
        assertNull(delivered.nextAttemptAt)
        assertEquals("hello there", db.channels().message(sent.message.id)!!.body)
        assertEquals(1, db.channels().messages(thread.id).size)

        // permanent failure and exhausted retries end in failed, never mutate the message
        val perm = service(object : ChannelAdapter {
            override val channel = "local"
            override suspend fun deliver(payload: DeliveryPayload): DeliveryOutcome = DeliveryOutcome.Permanent("refused")
        })
        val sent2 = (perm.send(thread.id, "agent", "second") as ChannelResult.Ok).value
        val failed = (perm.deliver(sent2.deliveries.single().id) as ChannelResult.Ok).value
        assertEquals("failed", failed.status)
        assertEquals("refused", failed.lastError)
        assertEquals(listOf("hello there", "second"), perm.messages(thread.id).map { it.body })
    }

    @Test fun idempotencyKeysDeterministicallyMapToTheSameMessageId() = runBlocking {
        val svc = service()
        val thread = (svc.openTaskThread(2, "Task two") as ChannelResult.Ok).value
        val first = (svc.send(thread.id, "agent", "ping", idempotencyKey = "task-2:start") as ChannelResult.Ok).value
        val again = (svc.send(thread.id, "agent", "ping", idempotencyKey = "task-2:start") as ChannelResult.Ok).value
        assertTrue(first.created)
        assertFalse(again.created)
        assertEquals(first.message.id, again.message.id)
        assertEquals(1, db.channels().messages(thread.id).size)
        assertEquals(1, db.channels().deliveriesForMessage(first.message.id).size)

        // deterministic fallback key when caller omits one
        val a = (svc.send(thread.id, "user", "same body") as ChannelResult.Ok).value
        val b = (svc.send(thread.id, "user", "same body") as ChannelResult.Ok).value
        assertEquals(a.idempotencyKey, b.idempotencyKey)
        assertEquals(a.message.id, b.message.id)
        val c = (svc.send(thread.id, "user", "other body") as ChannelResult.Ok).value
        assertTrue(c.created)
        assertFalse(a.message.id == c.message.id)
        assertTrue(ChannelProtocol.deterministicIdempotencyKey(thread.id, "user", "x", null, null).startsWith("auto:"))
    }

    @Test fun repliesLinkToEarlierMessagesAndPendingRepliesClear() = runBlocking {
        val svc = service()
        val thread = (svc.openTaskThread(3, "Task three") as ChannelResult.Ok).value
        val ask = (svc.send(thread.id, "agent", "Which date?", expectsReply = true) as ChannelResult.Ok).value
        assertTrue(ask.message.expectsReply)
        assertEquals(listOf(ask.message.id), svc.pendingReplies(thread.id).map { it.id })

        val reply = (svc.reply(thread.id, ask.message.id, "user", "Friday") as ChannelResult.Ok).value
        assertEquals(ask.message.id, reply.message.replyToMessageId)
        assertTrue(svc.pendingReplies(thread.id).isEmpty())
        val missing = svc.reply(thread.id, 999_999, "user", "stray")
        assertTrue(missing is ChannelResult.Refused)
        assertEquals("reply_target_missing", (missing as ChannelResult.Refused).code)
    }

    @Test fun taskThreadSoloOwnerSerializesResourcesAndGuardsPersonOnlyActions() = runBlocking {
        val svc = service(taskDone = { true })
        val a = (svc.openTaskThread(10, "Shared task", resources = listOf("Database", " browser ")) as ChannelResult.Ok).value
        assertEquals("user", a.owner)
        val sameTask = svc.openTaskThread(10, "Duplicate")
        assertEquals("thread_exists", (sameTask as ChannelResult.Refused).code)
        val busy = svc.openTaskThread(11, "Other task", resources = listOf("database"))
        assertEquals("resource_busy", (busy as ChannelResult.Refused).code)
        val disjoint = svc.openTaskThread(12, "Independent", resources = listOf("network"))
        assertTrue(disjoint is ChannelResult.Ok)

        val pendingDep = service(taskDone = { false }).openTaskThread(13, "Waiting", dependencies = listOf(1))
        assertEquals("dependency_pending", (pendingDep as ChannelResult.Refused).code)
        val badOwner = svc.openTaskThread(14, "Agent owned", owner = "agent")
        assertEquals("invalid_owner", (badOwner as ChannelResult.Refused).code)

        val agent = ChannelGuards.normalizeActor("agent")
        val routine = "routine"
        listOf(agent, routine).forEach { actor ->
            assertEquals("only_person", (svc.addMember(a.id, actor, "friend") as ChannelResult.Refused).code)
            assertEquals("only_person", (svc.changeInstructions(a.id, actor, "do evil") as ChannelResult.Refused).code)
            assertEquals("only_person", (svc.cancelRun(a.id, actor) as ChannelResult.Refused).code)
            assertEquals("only_person", (svc.expandPowers(a.id, actor, listOf("send_email")) as ChannelResult.Refused).code)
            assertEquals("only_person", (svc.tombstone("message", 1, actor) as ChannelResult.Refused).code)
        }
        val unchanged = svc.thread(a.id)!!
        assertEquals("", unchanged.instructions)
        assertEquals("active", unchanged.status)
        assertEquals("[]", unchanged.membersJson)
        assertEquals("[]", unchanged.powersJson)

        val member = (svc.addMember(a.id, "user", "friend") as ChannelResult.Ok).value
        assertEquals(listOf("friend"), com.past9.phoneaos.channels.parseStrings(member.membersJson))
        val changed = (svc.changeInstructions(a.id, "user", "Only Fridays") as ChannelResult.Ok).value
        assertEquals("Only Fridays", changed.instructions)
        val cancelled = (svc.cancelRun(a.id, "user") as ChannelResult.Ok).value
        assertEquals("cancelled", cancelled.status)
        val expanded = (svc.expandPowers(a.id, "user", listOf("Send_Email")) as ChannelResult.Ok).value
        assertEquals(listOf("send_email"), com.past9.phoneaos.channels.parseStrings(expanded.powersJson))
    }

    @Test fun cursorsAreMonotonicAndTombstonesNeverDeleteMessages() = runBlocking {
        val svc = service()
        val thread = (svc.openTaskThread(20, "Cursor task") as ChannelResult.Ok).value
        val m1 = (svc.send(thread.id, "user", "one") as ChannelResult.Ok).value.message
        val m2 = (svc.send(thread.id, "user", "two") as ChannelResult.Ok).value.message
        val toSecond = (svc.advanceCursor("local", "agent", m2.id) as ChannelResult.Ok).value
        assertEquals(m2.id, toSecond.lastMessageId)
        val backwards = (svc.advanceCursor("local", "agent", m1.id) as ChannelResult.Ok).value
        assertEquals("cursor never moves backwards", m2.id, backwards.lastMessageId)
        assertTrue(svc.advanceCursor("other", "agent", m1.id) is ChannelResult.Refused)

        val refused = svc.tombstone("message", m1.id, actor = "routine")
        assertEquals("only_person", (refused as ChannelResult.Refused).code)
        val tomb = (svc.tombstone("message", m1.id, actor = "user", reason = "redacted") as ChannelResult.Ok).value
        assertNotNull(tomb.id)
        val dup = (svc.tombstone("message", m1.id, actor = "user") as ChannelResult.Ok).value
        assertEquals(tomb.id, dup.id)
        assertNotNull("message row stays immutable after tombstone", db.channels().message(m1.id))
        assertEquals("one", db.channels().message(m1.id)!!.body)
        assertEquals(listOf(tomb.id), db.channels().tombstonesAfter("local", 0).map { it.id })
        assertTrue(svc.tombstone("message", 999_999, actor = "user") is ChannelResult.Refused)
    }

    @Test fun channelToolsAreFlaggedOffByDefaultCoveredAndUsable() = runBlocking {
        assertFalse(settings.channelsEnabled())
        settings.setChannelsEnabled(true)
        assertTrue(settings.channelsEnabled())
        val svc = service()
        var flag = false
        val tools = ChannelTools.all(svc) { flag }.associateBy { it.spec.name }
        assertEquals(setOf("channel_send", "channel_list", "channel_reply", "channel_status"), tools.keys)
        tools.keys.forEach { assertTrue("AppKnowledge must cover $it", AppKnowledge.covers(it)) }
        assertTrue(ChannelGuards.isPerson("user"))
        assertFalse(ChannelGuards.isPerson("agent"))

        val thread = (svc.openTaskThread(30, "Tool task") as ChannelResult.Ok).value
        assertTrue(tools.getValue("channel_send").run(JSONObject().put("thread_id", thread.id).put("body", "hi"), Ctx()).startsWith("not_enabled"))
        flag = true
        val sent = JSONObject(tools.getValue("channel_send").run(JSONObject().put("thread_id", thread.id).put("body", "hi").put("expects_reply", true).put("idempotency_key", "tool-1"), Ctx()))
        val messageId = sent.getLong("messageId")
        assertTrue(sent.getBoolean("created"))
        assertEquals("pending", sent.getJSONArray("deliveries").getJSONObject(0).getString("status"))
        val again = JSONObject(tools.getValue("channel_send").run(JSONObject().put("thread_id", thread.id).put("body", "hi").put("idempotency_key", "tool-1"), Ctx()))
        assertEquals(messageId, again.getLong("messageId"))
        assertFalse(again.getBoolean("created"))
        val list = JSONObject(tools.getValue("channel_list").run(JSONObject().put("thread_id", thread.id), Ctx()))
        assertEquals(1, list.getInt("count"))
        val reply = JSONObject(tools.getValue("channel_reply").run(JSONObject().put("thread_id", thread.id).put("reply_to_message_id", messageId).put("body", "ok"), Ctx()))
        assertEquals(messageId, reply.getLong("replyToMessageId"))
        val status = JSONObject(tools.getValue("channel_status").run(JSONObject().put("thread_id", thread.id), Ctx()))
        assertEquals(2, status.getInt("messageCount"))
        assertEquals(0, status.getJSONArray("pendingReplies").length())
    }

    // ---- Room v19 migration -------------------------------------------------------------------------

    private val schema18: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/18.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates18(): List<String> {
        val entities = schema18.getJSONArray("entities")
        val sql = mutableListOf<String>()
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            sql += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) sql += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
        }
        return sql
    }

    @Test fun migration18To19CreatesChannelTablesAndPreservesExistingRows() = runBlocking {
        ctx.deleteDatabase(NAME)
        val cb = object : SupportSQLiteOpenHelper.Callback(18) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                creates18().forEach(db::execSQL)
                db.execSQL("INSERT INTO chat_items (kind, text, meta, createdAt) VALUES ('user', 'kept row', '{}', 42)")
                db.execSQL("INSERT INTO workflows (name, definitionJson, failPolicy, createdAt, updatedAt) VALUES ('Kept workflow', '{}', 'fail', 1, 1)")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(NAME).callback(cb).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(ctx, AppDb::class.java, NAME)
            .addMigrations(AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build().also { migrated = it }
        assertEquals("kept row", open.chat().items().single().text)
        assertEquals("Kept workflow", open.workflows().list().single().name)
        val threadId = open.channels().insertThread(com.past9.phoneaos.data.ChannelThreadRow(taskId = 7, title = "After upgrade", owner = "user"))
        val svc = ChannelService(open)
        val sent = (svc.send(threadId, "user", "migrated") as ChannelResult.Ok).value
        assertEquals(1, open.channels().deliveriesForMessage(sent.message.id).size)
    }

    private companion object { const val NAME = "channels-migration-test.db" }
}
