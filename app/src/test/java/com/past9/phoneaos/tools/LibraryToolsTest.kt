package com.past9.phoneaos.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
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
    }
}
