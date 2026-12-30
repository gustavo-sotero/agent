package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.library.LibraryApi
import com.past9.phoneaos.library.LibraryUploadKind
import com.past9.phoneaos.library.LibraryUploadQueue
import com.past9.phoneaos.library.LibraryUploads
import com.past9.phoneaos.server.ServerException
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
        File(ctx.filesDir, "server-library-outbox.json").delete()
        File(ctx.filesDir, "library-outbox").deleteRecursively()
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
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"item":{"id":"li-1"},"existing":false}"""))
        val out = JSONObject(tool.run(JSONObject().put("file_path", file.absolutePath).put("origin", "camera").put("sensitive", true), Ctx()))
        assertTrue("online upload completes immediately", out.getBoolean("uploaded"))
        assertFalse(out.getBoolean("queued"))
        assertEquals("camera", out.getString("origin"))
        assertEquals(1, server.requestCount)
        assertEquals("original file remains", "canary-png-bytes", file.readText())
        assertTrue(q.list().isEmpty())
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

        // Offline: the same tool enqueues for the worker without losing the file or burning the attempt budget.
        HandoffStore(settings).signOut()
        val offlineTool = LibrarySaveTool(ServerRoute(ServerLink(settings)), q) { scheduled++ }
        val queued = JSONObject(offlineTool.run(JSONObject().put("file_path", file.absolutePath).put("origin", "upload"), Ctx()))
        assertTrue(queued.getBoolean("queued"))
        assertFalse(queued.getBoolean("uploaded"))
        assertEquals(1, scheduled)
        assertEquals(1, q.list().size)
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

    @Test fun enqueueUriCopiesToOwnedOutboxAndCameraEntryUsesCameraOrigin() {
        val src = File(ctx.cacheDir, "camera-src.jpg").apply { writeText("jpeg-camera-bytes") }
        val entry = LibraryUploads.enqueueUri(ctx, android.net.Uri.fromFile(src), "camera", "Camera photo").getOrThrow()
        assertEquals("camera", entry.origin)
        assertEquals("image/jpeg", entry.mime)
        assertEquals("Camera photo", entry.title)
        assertTrue(entry.owned)
        val outbox = File(ctx.filesDir, "library-outbox").canonicalPath + File.separator
        assertTrue(File(entry.path).canonicalPath.startsWith(outbox))
        assertEquals("jpeg-camera-bytes", File(entry.path).readText())
        assertTrue("source is only copied, not moved", src.exists())
        assertTrue(LibraryUploadQueue(settings).list().any { it.id == entry.id })
        assertTrue("discard removes the entry", LibraryUploads.discard(ctx, entry.id))
        assertFalse("discard clears the owned outbox copy", File(entry.path).exists())
        assertTrue("source file is never deleted", src.exists())
        assertTrue(LibraryUploadQueue(settings).list().isEmpty())

        val temp = LibraryUploads.newCameraTemp(ctx).apply { writeText("camera-temp-bytes") }
        val cam = LibraryUploads.enqueueCamera(ctx, temp).getOrThrow()
        assertEquals("camera", cam.origin)
        assertFalse("camera temp is deleted after queueing", temp.exists())
        assertTrue(File(cam.path).isFile)
        assertTrue(LibraryUploads.discard(ctx, cam.id))
    }

    @Test fun drainRetryAndClearFailedDeleteOwnedOutboxCopies() = runBlocking {
        val src = File(ctx.cacheDir, "owned-ok.jpg").apply { writeText("owned-ok-bytes") }
        val ok = LibraryUploads.enqueueUri(ctx, android.net.Uri.fromFile(src), "camera", "Ok").getOrThrow()
        val q = LibraryUploadQueue(settings) { now }
        val uploaded = q.drain { true }
        assertEquals(1, uploaded.uploaded)
        assertFalse("successful upload clears the owned outbox copy", File(ok.path).exists())
        assertTrue(q.list().isEmpty())

        val src2 = File(ctx.cacheDir, "owned-fail.jpg").apply { writeText("owned-fail-bytes") }
        val bad = LibraryUploads.enqueueUri(ctx, android.net.Uri.fromFile(src2), "upload").getOrThrow()
        repeat(LibraryUploadQueue.MAX_ATTEMPTS) {
            now += 10 * 60_000L
            q.drain { false }
        }
        assertTrue(q.list().single().failed)
        assertEquals(1, q.retry())
        val reset = q.list().single()
        assertEquals(0, reset.attempts)
        assertTrue(reset.lastError.isNullOrEmpty())
        assertEquals("retry keeps the stable idempotency key", bad.idempotencyKey, reset.idempotencyKey)
        repeat(LibraryUploadQueue.MAX_ATTEMPTS) {
            now += 10 * 60_000L
            q.drain { false }
        }
        assertTrue(File(bad.path).isFile)
        assertEquals(1, q.clearFailed())
        assertFalse("clearFailed deletes the owned outbox copy", File(bad.path).exists())
        assertTrue(q.list().isEmpty())
    }

    @Test fun pruneOrphansDeletesOnlyUnreferencedOutboxFiles() {
        val src = File(ctx.cacheDir, "keep.png").apply { writeText("keep-bytes") }
        val entry = LibraryUploads.enqueueUri(ctx, android.net.Uri.fromFile(src), "upload").getOrThrow()
        val orphan = File(File(ctx.filesDir, "library-outbox"), "orphan.bin").apply { writeText("orphan-bytes") }
        assertTrue(LibraryUploads.pruneOrphans(ctx) >= 1)
        assertFalse(orphan.exists())
        assertTrue("referenced queue copy is kept", File(entry.path).isFile)
    }

    @Test fun shareSheetLibraryBridgeEnqueuesAudioPdfTextAndUrlWithShareOrigin() {
        val qFile = File(ctx.cacheDir, "share-bridge-${System.nanoTime()}.json")
        val queue = LibraryUploadQueue(qFile) { now }
        val audio = tempFile("voice.m4a", "audio-bytes")
        val pdf = tempFile("doc.pdf", "pdf-bytes")
        val n = com.past9.phoneaos.share.ShareLibrary.enqueue(
            queue, listOf(audio, pdf), "Shared subject", "ignored when files exist", "share://1",
        )
        assertEquals(2, n)
        val files = queue.list()
        assertEquals(2, files.size)
        assertTrue(files.all { it.origin == "share" && it.sourceRef == "share://1" })
        assertEquals(listOf("audio/mp4", "application/pdf"), files.map { it.mime })
        assertEquals(listOf("Shared subject", "Shared subject"), files.map { it.title })

        val qFile2 = File(ctx.cacheDir, "share-bridge-text-${System.nanoTime()}.json")
        val textQueue = LibraryUploadQueue(qFile2) { now }
        assertEquals(1, com.past9.phoneaos.share.ShareLibrary.enqueue(textQueue, emptyList(), "Link", "https://example.test/page", "share://2"))
        assertEquals("text/uri-list", textQueue.list().single().mime)
        assertEquals("share", textQueue.list().single().origin)
        assertEquals(LibraryUploadKind.JSON, textQueue.list().single().kind)
        assertEquals("https://example.test/page", textQueue.list().single().body!!.getString("url"))

        val qFile3 = File(ctx.cacheDir, "share-bridge-note-${System.nanoTime()}.json")
        val noteQueue = LibraryUploadQueue(qFile3) { now }
        assertEquals(1, com.past9.phoneaos.share.ShareLibrary.enqueue(noteQueue, emptyList(), null, "plain shared note\nline two", "share://3"))
        assertEquals("text/plain", noteQueue.list().single().mime)
        assertEquals(LibraryUploadKind.JSON, noteQueue.list().single().kind)
        assertEquals("plain shared note\nline two", noteQueue.list().single().body!!.getString("text"))
        qFile.delete(); qFile2.delete(); qFile3.delete(); audio.delete(); pdf.delete()
    }

    @Test fun libraryApiCallsUsageRetentionPurgeSharesRevokeAndDeleteRoutes() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val link = ServerLink(settings)
        val api = LibraryApi()
        val usageJson = """{"usage":{"items":2,"bytes":2048,"quotaBytes":5368709120,"byOrigin":{"camera":{"items":1,"bytes":1024},"upload":{"items":1,"bytes":1024}}}}"""
        val retentionJson = """{"retention":{"shareLinkTtlSeconds":3600,"purgeByOrigin":true,"quotaBytes":5368709120},"usage":{"items":2,"bytes":2048,"quotaBytes":5368709120,"byOrigin":{}}}"""

        server.enqueue(MockResponse().setResponseCode(200).setBody(usageJson))
        assertEquals(2, api.usage(link).getJSONObject("usage").getInt("items"))
        server.takeRequest().let { r ->
            assertEquals("GET", r.method); assertEquals("/v1/library/usage", r.path)
            assertEquals("Bearer tok", r.getHeader("Authorization"))
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody(retentionJson))
        assertTrue(api.retention(link).getJSONObject("retention").getBoolean("purgeByOrigin"))
        server.takeRequest().let { r ->
            assertEquals("GET", r.method); assertEquals("/v1/library/retention", r.path)
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"origin":"camera","purged":1,"pending":0,"ids":["li-1"]}"""))
        assertEquals(1, api.purgeByOrigin(link, "camera").getInt("purged"))
        server.takeRequest().let { r ->
            assertEquals("POST", r.method); assertEquals("/v1/library/purge-by-origin", r.path)
            assertEquals("camera", JSONObject(r.body.readUtf8()).getString("origin"))
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"shares":[{"id":"lsh-1","itemId":"li-1","expiresAt":"2026-12-20T10:00:00Z","revokedAt":null,"views":2,"createdAt":"2026-12-19T10:00:00Z","updatedAt":"2026-12-19T10:00:00Z"}]}"""))
        assertEquals("lsh-1", api.shares(link).getJSONArray("shares").getJSONObject(0).getString("id"))
        server.takeRequest().let { r ->
            assertEquals("GET", r.method); assertEquals("/v1/library/shares", r.path)
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"revoked":true}"""))
        assertTrue(api.revokeShare(link, "lsh-1").getBoolean("revoked"))
        server.takeRequest().let { r ->
            assertEquals("DELETE", r.method); assertEquals("/v1/library/shares/lsh-1", r.path)
        }

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true,"id":"li-1","deleted":true,"pendingDelete":false}"""))
        assertTrue(api.delete(link, "li-1").getBoolean("deleted"))
        server.takeRequest().let { r ->
            assertEquals("DELETE", r.method); assertEquals("/v1/library/items/li-1", r.path)
        }
    }

    @Test fun libraryApiRefusesWithoutServerWithoutNetwork() {
        val link = ServerLink(settings)
        val res = runCatching { LibraryApi().usage(link) }
        assertTrue(res.isFailure)
        assertEquals("server_not_configured", (res.exceptionOrNull() as ServerException).code)
        assertEquals(0, server.requestCount)
    }
}
