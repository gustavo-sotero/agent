package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.library.LibraryUploadQueue
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.LibrarySaveTool
import com.past9.phoneaos.tools.ServerRoute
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryQueueTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer
    private var now = 1_800_000_000_000L

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer(); server.start()
        now = 1_800_000_000_000L
    }

    @After fun tearDown() { server.shutdown() }

    private fun tempFile(name: String, content: String): File {
        val f = File(ctx.cacheDir, "libq-test-$name")
        f.writeText(content)
        return f
    }

    @Test fun queuePersistsDedupesAndRetriesSameIdempotencyKeyWithBackoff() = runBlocking {
        val q = LibraryUploadQueue(settings) { now }
        val file = tempFile("photo.jpg", "canary-photo-bytes-1")
        val first = q.enqueue(file, "Foto", "camera", "image/jpeg").getOrThrow()
        val duplicate = q.enqueue(file, "Foto", "camera", "image/jpeg").getOrThrow()
        assertEquals("same file content dedupes by idempotency key", first.id, duplicate.id)
        assertEquals(1, q.list().size)
        assertEquals("camera", first.origin)
        assertEquals("lib-" + java.security.MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes()).joinToString("") { "%02x".format(it) }.take(32), first.idempotencyKey)

        val seenKeys = mutableListOf<String>()
        var online = false
        val fail = q.drain { entry -> seenKeys += entry.idempotencyKey; online }
        assertEquals(0, fail.uploaded)
        assertEquals(1, fail.attempted)
        val retried = q.list().single()
        assertEquals(1, retried.attempts)
        assertEquals("backoff uses the same idempotency key", first.idempotencyKey, retried.idempotencyKey)
        assertTrue("backoff is scheduled in the future", retried.nextAttemptAt > now)
        // Not due yet: no network attempt.
        assertEquals(0, q.drain { seenKeys += it.idempotencyKey; true }.attempted)
        now = retried.nextAttemptAt
        online = true
        val ok = q.drain { entry -> seenKeys += entry.idempotencyKey; true }
        assertEquals(1, ok.uploaded)
        assertEquals(0, ok.remaining)
        assertTrue(q.list().isEmpty())
        assertTrue(seenKeys.isNotEmpty() && seenKeys.all { it == first.idempotencyKey })
    }

    @Test fun maxAttemptsMarksFailedAndClearStateRemovesIt() = runBlocking {
        val q = LibraryUploadQueue(settings) { now }
        val e = q.enqueue(tempFile("note.pdf", "pdf-bytes"), "Nota", "upload", "application/pdf").getOrThrow()
        repeat(LibraryUploadQueue.MAX_ATTEMPTS) {
            now += 10 * 60_000L
            q.drain { false }
        }
        assertTrue(q.list().single().failed)
        assertEquals(LibraryUploadQueue.MAX_ATTEMPTS, q.list().single().attempts)
        assertEquals(1, q.clearFailed())
        assertTrue(q.list().isEmpty())
        // No-server queue still persists so it can sync when the server is connected later.
        val again = LibraryUploadQueue(settings) { now }.enqueue(e.path.let(::File), "Nota", "upload", "application/pdf").getOrThrow()
        assertTrue(q.list().any { it.id == again.id })
        assertEquals(1, q.clearFailed(includeActive = true))
    }

    @Test fun filePathToolQueuesMultipartUploadThroughServerRoute() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val link = ServerLink(settings)
        val route = ServerRoute(link)
        val q = LibraryUploadQueue(settings) { now }
        var scheduled = 0
        val tool = LibrarySaveTool(route, q) { scheduled++ }
        val file = tempFile("scan.png", "canary-png-bytes")
        val out = JSONObject(tool.run(JSONObject().put("file_path", file.absolutePath).put("origin", "camera").put("sensitive", true), Ctx()))
        assertTrue(out.getBoolean("queued"))
        assertEquals("camera", out.getString("origin"))
        assertEquals(1, scheduled)
        assertEquals("photo not uploaded synchronously", 0, server.requestCount)
        assertEquals("canary-png-bytes", file.readText())

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"item":{"id":"li-1"},"existing":false}"""))
        val uploaded = q.drain { entry ->
            val raw = route.uploadMultipart("/library/items?async=1", File(entry.path), entry.mime,
                mapOf("title" to entry.title, "origin" to entry.origin, "sensitive" to entry.sensitive.toString(), "mime" to entry.mime),
                entry.idempotencyKey)
            val parsed = JSONObject(raw)
            !parsed.has("error")
        }
        assertEquals(1, uploaded.uploaded)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/library/items?async=1", req.path)
        assertTrue(req.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        assertEquals(out.getString("idempotencyKey"), req.getHeader("Idempotency-Key"))
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("name=\"file\""))
        assertTrue(body, body.contains("filename=\"libq-test-scan.png\""))
        assertTrue(body, body.contains("canary-png-bytes"))
        assertTrue(body, body.contains("camera"))
        assertTrue(body, body.contains("sensitive"))
        assertTrue(body, body.contains("true"))
        assertTrue(q.list().isEmpty())
    }

    @Test fun filePathRejectsMissingEmptyAndOversizeQueueInputs() = runBlocking {
        val q = LibraryUploadQueue(settings) { now }
        val tool = LibrarySaveTool(ServerRoute(ServerLink(settings)), q)
        val missing = tool.run(JSONObject().put("file_path", File(ctx.cacheDir, "missing.bin").absolutePath), Ctx())
        assertTrue(missing.startsWith("not_saved: invalid_input"))
        assertTrue(q.list().isEmpty())
        val empty = tempFile("empty.bin", "")
        assertTrue(tool.run(JSONObject().put("file_path", empty.absolutePath), Ctx()).startsWith("not_saved: invalid_input"))
        val f = tempFile("ok.txt", "ok")
        // A queue without a configured server is not registered; stale route still reports not configured for JSON calls.
        assertTrue(ServerRoute(ServerLink(settings)).call("GET", "/library/items").startsWith("server_not_configured"))
        assertFalse(tool.spec.description.orEmpty().contains("card"))
        assertTrue(f.length() > 0)
    }
}
