package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.CommandPoller
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommandPollerTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private var now = 10_000L

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ApplicationProvider.getApplicationContext()); settings.resetAll()
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
    }
    @After fun tearDown() { server.shutdown() }

    private fun pull(vararg changes: JSONObject, cursor: Long = 9): MockResponse = MockResponse().setBody(JSONObject().put("changes", JSONArray(changes.toList())).put("cursor", cursor).toString())
    private fun row(seq: Long, id: String, expiresAt: Long = 50_000L) = JSONObject().put("seq", seq).put("id", id).put("entity", "command").put("payload",
        JSONObject().put("commandId", id).put("prompt", "do $id").put("dueAt", 0).put("payload", JSONObject()).put("expiresAt", expiresAt))

    @Test fun executesEachCommandOnceAcksIdempotentlyAndSkipsExpired(): Unit = runBlocking {
        var ran = mutableListOf<String>()
        val poller = CommandPoller(settings, clock = { now }, execute = { c -> ran += c.commandId; "done ${c.commandId}" })
        server.enqueue(pull(row(1, "c1"), row(2, "c2", expiresAt = 5_000L), cursor = 2))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val r = poller.pollOnce()
        assertEquals(1, r.executed); assertEquals(1, r.expired); assertEquals(listOf("c1"), ran)
        val req1 = server.takeRequest(); assertTrue(req1.path!!.contains("/v1/sync/pull") && req1.path!!.contains("entity=command"))
        val acks = listOf(JSONObject(server.takeRequest().body.readUtf8()), JSONObject(server.takeRequest().body.readUtf8()))
        val ackExpired = acks.single { it.getString("state") == "expired" }
        val ackDone = acks.single { it.getString("state") == "done" }; assertEquals("done c1", ackDone.getString("result"))
        // Retry response repeats the same rows: nothing re-executes.
        server.enqueue(pull(row(1, "c1"), row(2, "c2", expiresAt = 5_000L), cursor = 2))
        val again = poller.pollOnce()
        assertEquals(0, again.executed); assertEquals(0, again.expired); assertEquals(listOf("c1"), ran)
        server.takeRequest()
    }

    @Test fun acceptsIso8601DueAndExpiryFromServer(): Unit = runBlocking {
        var ran = 0
        val poller = CommandPoller(settings, clock = { 1_700_000_000_000L }, execute = { ran++; "ok" })
        val row = JSONObject().put("seq", 1).put("id", "c-iso").put("entity", "command").put("payload", JSONObject()
            .put("commandId", "c-iso").put("prompt", "iso").put("dueAt", "2023-11-14T22:00:00.000Z")
            .put("payload", JSONObject()).put("expiresAt", "2023-11-15T00:00:00.000Z"))
        server.enqueue(pull(row, cursor = 1))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val r = poller.pollOnce()
        assertEquals(1, r.executed)
        assertEquals(0, r.expired)
        assertEquals(1, ran)
    }

    @Test fun noServerIsNoOpAndFailedCommandAcksFailed(): Unit = runBlocking {
        settings.resetAll()
        var calls = 0
        val off = CommandPoller(settings, clock = { now }, execute = { calls++; "x" })
        assertEquals(0, off.pollOnce().executed); assertEquals(0, calls)
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val failing = CommandPoller(settings, clock = { now }, execute = { error("boom") })
        server.enqueue(pull(row(1, "bad"), cursor = 1)); server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        assertEquals(1, failing.pollOnce().executed)
        server.takeRequest()
        val ack = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("failed", ack.getString("state")); assertTrue(ack.getString("result").contains("boom"))
    }

    @Test fun ackFailurePersistsResultAndRetriesOnlyAckWithoutReexecuting(): Unit = runBlocking {
        var runs = 0
        val poller = CommandPoller(settings, clock = { now }, execute = { runs++; "stored ${it.commandId}" })
        // First poll: pull, execute once, ack fails with 500.
        server.enqueue(pull(row(1, "c-retry"), cursor = 1))
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"internal_error"}}"""))
        assertEquals(1, poller.pollOnce().executed)
        assertEquals(1, runs)
        assertEquals(settings.extra("command_cursor"), null)
        val ledger1 = JSONObject(settings.extra("command_ledger")!!)
        val entry1 = ledger1.getJSONObject("c-retry")
        assertEquals("done", entry1.getString("state"))
        assertEquals("stored c-retry", entry1.getString("result"))
        assertTrue(!entry1.getBoolean("acked"))
        server.takeRequest(); server.takeRequest()

        // Second poll repeats the row: only the stored ack is retried; execute is not called again.
        server.enqueue(pull(row(1, "c-retry"), cursor = 1))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val second = poller.pollOnce()
        assertEquals(0, second.executed); assertEquals(1, runs)
        server.takeRequest()
        val retryAck = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("done", retryAck.getString("state"))
        assertEquals("stored c-retry", retryAck.getString("result"))
        assertEquals("1", settings.extra("command_cursor"))
        val entry2 = JSONObject(settings.extra("command_ledger")!!).getJSONObject("c-retry")
        assertTrue(entry2.getBoolean("acked"))

        // Retry pull response again: seen/acked means nothing happens.
        server.enqueue(pull(row(1, "c-retry"), cursor = 1))
        assertEquals(0, poller.pollOnce().executed); assertEquals(1, runs)
        server.takeRequest()
    }

    @Test fun crashedClaimedCommandBecomesUncertainAndIsAckedFailedWithoutRerun(): Unit = runBlocking {
        settings.setExtra("command_ledger", JSONObject().put("c-crash",
            JSONObject().put("state", "claimed").put("result", "").put("ackState", JSONObject.NULL)
                .put("acked", false).put("updatedAt", 1L)).toString())
        var runs = 0
        val poller = CommandPoller(settings, clock = { now }, execute = { runs++; "should-not-run" })
        server.enqueue(pull(row(1, "c-crash"), cursor = 1))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val result = poller.pollOnce()
        assertEquals(0, result.executed)
        assertEquals(0, runs)
        server.takeRequest()
        val ack = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("failed", ack.getString("state"))
        assertTrue(ack.getString("result").contains("uncertain"))
        val entry = JSONObject(settings.extra("command_ledger")!!).getJSONObject("c-crash")
        assertEquals("uncertain", entry.getString("state"))
        assertTrue(entry.getBoolean("acked"))
        assertEquals("1", settings.extra("command_cursor"))
    }
}
