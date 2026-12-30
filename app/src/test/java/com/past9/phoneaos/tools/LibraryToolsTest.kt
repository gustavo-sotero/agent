package com.past9.phoneaos.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.library.LibraryUploadKind
import com.past9.phoneaos.library.LibraryUploadQueue
import com.past9.phoneaos.server.ServerLink
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryToolsTest {
    private lateinit var context: Context
    private lateinit var settings: SettingsStore
    private lateinit var dir: File
    private lateinit var server: MockWebServer

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private fun deleteTree(f: File) {
        if (f.isDirectory) f.listFiles()?.forEach(::deleteTree)
        f.delete()
    }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(context).apply { resetAll() }
        dir = Files.createTempDirectory("lib-tools-test").toFile()
        File(context.filesDir, "server-library-outbox.json").delete()
        deleteTree(File(context.filesDir, "library-outbox"))
        server = MockWebServer().also { it.start() }
    }

    @After fun tearDown() {
        SettingsStore(context).resetAll()
        server.shutdown()
        deleteTree(dir)
        File(context.filesDir, "server-library-outbox.json").delete()
        deleteTree(File(context.filesDir, "library-outbox"))
    }

    @Test fun librarySaveReturnsQueuedOfflineAndSchedulesUpload() = runBlocking {
        val queue = LibraryUploadQueue(context)
        var scheduled = 0
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), queue) { scheduled++ }
        val file = File(dir, "offline.txt").apply { writeText("offline") }
        val result = JSONObject(tool.run(JSONObject().put("file_path", file.absolutePath).put("title", "Offline"), Ctx()))
        assertTrue(result.getBoolean("queued"))
        assertFalse(result.getBoolean("uploaded"))
        assertEquals(1, scheduled)
        assertEquals(1, queue.list().size)
        assertEquals(file.absolutePath, queue.list().single().localPath)
    }

    @Test fun librarySaveFlushesImmediatelyWhenLinkedAndReturnsUploaded() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("{\"item\":{\"id\":\"li_1\"}}"))
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val queue = LibraryUploadQueue(context)
        var scheduled = 0
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), queue) { scheduled++ }
        val file = File(dir, "online.txt").apply { writeText("online") }
        val result = JSONObject(tool.run(JSONObject().put("file_path", file.absolutePath).put("title", "Online").put("origin", "email"), Ctx()))
        assertTrue(result.getBoolean("uploaded"))
        assertFalse(result.getBoolean("queued"))
        assertEquals("Online", result.getString("title"))
        assertEquals(0, scheduled)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/library/items?async=1", request.path)
        assertEquals("Bearer tok", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Idempotency-Key")!!.startsWith("lib-"))
        assertTrue(queue.list().isEmpty())
    }

    @Test fun librarySaveMapsErrorEnvelopeToFailedOrQueuedNeverFalseSuccess() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val queue = LibraryUploadQueue(context)
        var scheduled = 0
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), queue) { scheduled++ }

        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"invalid_input","message":"bad file"}}"""))
        val bad = File(dir, "bad.bin").apply { writeText("bad") }
        val failed = JSONObject(tool.run(JSONObject().put("file_path", bad.absolutePath).put("title", "Bad"), Ctx()))
        assertFalse(failed.getBoolean("uploaded"))
        assertFalse(failed.getBoolean("queued"))
        assertTrue(failed.optBoolean("failed"))
        assertEquals("failed", queue.list().single().state)

        // Reset the failed entry for a retryable 5xx path.
        queue.retry()
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"code":"http_503","message":"busy"}}"""))
        // Flush through a fresh enqueue of the same failed entry's content key is deduped; retry resets it.
        val queuedResult = queue.flushOnce { entry ->
            com.past9.phoneaos.library.LibraryUploadResponse.outcome(
                com.past9.phoneaos.tools.ServerRoute(ServerLink(settings)).uploadMultipart(
                    "/library/items?async=1", bad, entry.mime,
                    mapOf("title" to entry.title, "origin" to entry.origin, "mime" to entry.mime, "sensitive" to entry.sensitive.toString()),
                    entry.idempotencyKey,
                )
            )
        }
        assertTrue("503 is retryable, not failed", queuedResult.retryable)
        assertEquals(1, queue.list().single().attempts)
        assertEquals("pending", queue.list().single().state)
        assertTrue(queue.list().single().nextAttemptAt > System.currentTimeMillis())
        assertTrue(scheduled >= 0)
    }

    @Test fun librarySaveRejectsUnsupportedInputsAndSurfacesForbiddenSecretFields() = runBlocking {
        val queue = LibraryUploadQueue(context)
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), queue) {}
        val none = tool.run(JSONObject().put("title", "Nothing"), Ctx())
        assertTrue(none.contains("invalid_input"))
        val secret = tool.run(JSONObject().put("file_path", File(dir, "a.txt").apply { writeText("a") }.absolutePath).put("api_key", "canary-secret"), Ctx())
        assertFalse(secret.contains("canary-secret"))
        assertTrue(secret.contains("forbidden"))
        assertEquals(0, queue.list().size)
        listOf("private_key", "access_key", "ssh_key", "client_secret").forEach { key ->
            val out = tool.run(JSONObject().put("raw", JSONObject().put(key, "canary-key-material")).put("title", "Key"), Ctx())
            assertFalse("$key must be rejected without echoing the value: $out", out.contains("canary-key-material"))
            assertTrue("$key must be rejected: $out", out.contains("forbidden"))
        }
        assertEquals(0, queue.list().size)
        assertFalse(File(context.filesDir, "server-library-outbox.json").let { it.exists() && it.readText().contains("canary-key-material") })
    }

    @Test fun offlineJsonModesAllPersistAsJsonEntriesWithContentHashSourceRef() = runBlocking {
        val queue = LibraryUploadQueue(context)
        var scheduled = 0
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), queue) { scheduled++ }
        val inputs = listOf(
            JSONObject().put("text", "offline note").put("title", "Note"),
            JSONObject().put("url", "https://example.test/page").put("title", "Page"),
            JSONObject().put("file_id", "file_123").put("title", "Existing"),
            JSONObject().put("raw", JSONObject().put("contentBase64", "cmF3LWJ5dGVz")).put("title", "Raw"),
        )
        inputs.forEachIndexed { i, input ->
            val out = JSONObject(tool.run(input, Ctx()))
            assertTrue("mode $i queued", out.getBoolean("queued"))
            assertFalse("mode $i not uploaded offline", out.getBoolean("uploaded"))
            assertEquals("json", out.getString("kind"))
        }
        assertEquals(4, scheduled)
        val entries = queue.list()
        assertEquals(4, entries.size)
        assertTrue(entries.all { it.kind == LibraryUploadKind.JSON && it.sourceKind == "json" })
        assertEquals("offline note", entries[0].body!!.getString("text"))
        assertEquals("https://example.test/page", entries[1].body!!.getString("url"))
        assertEquals("file_123", entries[2].body!!.getString("fileId"))
        assertEquals("cmF3LWJ5dGVz", entries[3].body!!.getString("contentBase64"))
        entries.forEach { e ->
            assertTrue("content hash sourceRef for ${e.title}", e.sourceRef.orEmpty().startsWith("sha256:"))
            assertTrue(e.sourceRef.orEmpty().length > 20)
        }
        assertEquals(entries.map { it.idempotencyKey }.toSet().size, entries.size)
        val raw = File(context.filesDir, "server-library-outbox.json").readText()
        assertTrue(raw.contains("\"version\":2"))
        assertTrue(raw.contains("\"kind\":\"json\""))
        assertFalse(raw.contains("Bearer"))
    }

    @Test fun onlineJsonModesUploadAsJsonWithIdempotencyKeyAndNoAsyncQuery() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val queue = LibraryUploadQueue(context)
        var scheduled = 0
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), queue) { scheduled++ }
        val cases = listOf(
            Triple(JSONObject().put("text", "online note").put("title", "Online note"), "text", "online note"),
            Triple(JSONObject().put("url", "https://example.test/online").put("title", "Online URL"), "url", "https://example.test/online"),
            Triple(JSONObject().put("file_id", "file_9").put("title", "File id"), "fileId", "file_9"),
            Triple(JSONObject().put("raw", JSONObject().put("contentBase64", "cmF3LWJ5dGVz")).put("title", "Raw payload"), "contentBase64", "cmF3LWJ5dGVz"),
        )
        val keys = mutableListOf<String>()
        for ((input, field, value) in cases) {
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"item":{"id":"li_${field}"}}"""))
            val out = JSONObject(tool.run(input, Ctx()))
            assertTrue("uploaded $field: $out", out.getBoolean("uploaded"))
            assertFalse(out.getBoolean("queued"))
            assertEquals("json", out.getString("kind"))
            keys += out.getString("idempotencyKey")
            val req = server.takeRequest()
            assertEquals("POST", req.method)
            assertEquals("/v1/library/items", req.path)
            assertEquals("Bearer tok", req.getHeader("Authorization"))
            assertEquals(out.getString("idempotencyKey"), req.getHeader("Idempotency-Key"))
            val body = JSONObject(req.body.readUtf8())
            assertEquals(value, body.getString(field))
            assertTrue(body.has("title"))
            assertTrue(body.has("origin"))
        }
        assertEquals(4, keys.toSet().size)
        assertEquals(0, scheduled)
        assertTrue(queue.list().isEmpty())
    }

    @Test fun onlineJsonValidationFailureMarksEntryFailedAndOversizeNeverEnqueues() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val queue = LibraryUploadQueue(context)
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), queue) {}
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"error":{"code":"invalid_input","message":"bad json"}}"""))
        val failed = JSONObject(tool.run(JSONObject().put("text", "bad text").put("title", "Bad"), Ctx()))
        assertTrue(failed.getBoolean("failed"))
        assertFalse(failed.getBoolean("uploaded"))
        assertFalse(failed.getBoolean("queued"))
        assertEquals("failed", queue.list().single().state)
        queue.clearFailed(includeActive = true)

        val huge = "x".repeat((com.past9.phoneaos.library.LibraryOutboxLimits.MAX_JSON_BYTES + 1).toInt())
        val oversize = tool.run(JSONObject().put("text", huge).put("title", "Huge"), Ctx())
        assertTrue(oversize, oversize.contains("too_large"))
        assertTrue(queue.list().isEmpty())
    }

    @Test fun shareListMapsFieldsWithoutTokensAndFiltersByItem() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val route = ServerRoute(ServerLink(settings))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"shares":[{"id":"lsh_1","itemId":"li_9","expiresAt":"2027-01-01T00:00:00.000Z","revokedAt":null,"views":3,"createdAt":"2026-12-01T00:00:00.000Z","updatedAt":"2026-12-02T00:00:00.000Z","token":"secret","tokenHash":"hash"}]}"""))
        val out = JSONObject(LibraryShareListTool(route).run(JSONObject().put("item_id", "li_9"), Ctx()))
        val share = out.getJSONArray("shares").getJSONObject(0)
        assertEquals("lsh_1", share.getString("id"))
        assertEquals("li_9", share.getString("item_id"))
        assertEquals("2027-01-01T00:00:00.000Z", share.getString("expires_at"))
        assertTrue(share.isNull("revoked_at"))
        assertEquals(3, share.getInt("views"))
        assertEquals("2026-12-01T00:00:00.000Z", share.getString("created_at"))
        assertFalse(out.toString().contains("secret"))
        assertFalse(out.toString().contains("token"))
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/v1/library/shares?itemId=li_9", req.path)

        // unlinked refuses honestly and never touches the network
        val unlinked = LibraryShareListTool(ServerRoute(ServerLink(SettingsStore(context).apply { resetAll() })))
        assertTrue(unlinked.run(JSONObject(), Ctx()).startsWith("server_not_configured"))
    }

    @Test fun shareRevokeCallsDeleteByIdOrHashAndPassesErrorsThrough() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "u@example.test", "tok")
        val route = ServerRoute(ServerLink(settings))
        val tool = LibraryShareRevokeTool(route)
        assertEquals("""{"error":"provide id or token_hash"}""", tool.run(JSONObject(), Ctx()))
        assertTrue(JSONObject(tool.run(JSONObject().put("id", "lsh_1").put("token_hash", "abc"), Ctx())).has("error"))

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"revoked":true}"""))
        assertEquals("Revoked share.", tool.run(JSONObject().put("id", "lsh_1"), Ctx()))
        var req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/v1/library/shares/lsh_1", req.path)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"revoked":true}"""))
        assertEquals("Revoked share.", tool.run(JSONObject().put("token_hash", "hash_1"), Ctx()))
        req = server.takeRequest()
        assertEquals("/v1/library/shares/hash_1", req.path)

        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"library_share_not_found","message":"Library share not found"}}"""))
        val missing = JSONObject(tool.run(JSONObject().put("id", "nope"), Ctx()))
        assertEquals("library_share_not_found", missing.getJSONObject("error").getString("code"))

        val unlinked = LibraryShareRevokeTool(ServerRoute(ServerLink(SettingsStore(context).apply { resetAll() })))
        assertTrue(unlinked.run(JSONObject().put("id", "lsh_1"), Ctx()).startsWith("server_not_configured"))
    }
}
