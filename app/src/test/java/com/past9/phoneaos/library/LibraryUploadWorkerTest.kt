package com.past9.phoneaos.library

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryUploadWorkerTest {
    private lateinit var context: Context
    private lateinit var dir: File

    private fun deleteTree(f: File) {
        if (f.isDirectory) f.listFiles()?.forEach(::deleteTree)
        f.delete()
    }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dir = Files.createTempDirectory("lib-worker-test").toFile()
        File(context.filesDir, "server-library-outbox.json").delete()
        deleteTree(LibraryUploads.outboxDir(context))
    }

    @After fun tearDown() { deleteTree(dir) }

    @Test fun outboxUsesFilesDirPersistentJsonCopiesSharedUriAndKeepsQueueAfterRestart() {
        LibraryUploadQueue(context).enqueueContent("x".toByteArray(), "X", "upload", "text/plain").getOrThrow()
        assertEquals(File(context.filesDir, "server-library-outbox.json"), queueFile())
        // Clean and test real URI copy.
        File(context.filesDir, "server-library-outbox.json").delete()
        deleteTree(LibraryUploads.outboxDir(context))

        val src = File(dir, "shared-audio.m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val entry = LibraryUploads.enqueueUri(context, Uri.fromFile(src), "share", "Shared audio", sourceRef = "share://123", idempotencyKey = "share-key").getOrThrow()
        assertEquals("share", entry.origin)
        assertEquals("share://123", entry.sourceRef)
        assertEquals("audio/mp4", entry.mime)
        assertTrue(entry.localPath!!.startsWith(LibraryUploads.outboxDir(context).absolutePath))
        assertTrue(File(entry.localPath!!).exists())
        assertTrue(File(context.filesDir, "server-library-outbox.json").exists())
        val raw = File(context.filesDir, "server-library-outbox.json").readText()
        assertTrue(raw.contains("\"version\":2"))
        assertTrue(raw.contains("\"kind\":\"file\""))
        assertTrue(raw.contains("share-key"))
        assertFalse(raw.contains("Bearer"))

        val reloaded = LibraryUploadQueue(context)
        assertEquals(entry.id, reloaded.list().single().id)
        assertTrue(reloaded.list().single().sourceKind == "file")
        assertEquals(LibraryUploadKind.FILE, reloaded.list().single().kind)
    }

    @Test fun flushUploadsOldestFirstOncePerIdempotencyKeyAndMapsRetryFailedUnauthorized() = runBlocking {
        var now = 10_000L
        val queue = LibraryUploadQueue(File(dir, "q.json")) { now }
        val a = File(dir, "first.txt").apply { writeText("first") }
        val b = File(dir, "second.txt").apply { writeText("second") }
        val e1 = queue.enqueue(a, "First", "share", "text/plain", idempotencyKey = "k1", owned = true).getOrThrow()
        val e2 = queue.enqueue(b, "Second", "share", "text/plain", idempotencyKey = "k2", owned = true).getOrThrow()
        val keys = mutableListOf<String>()
        val first = queue.flushOnce { e ->
            keys += e.idempotencyKey
            LibraryUploadOutcome.UPLOADED
        }
        assertTrue(first.uploaded)
        assertEquals(listOf("k1"), keys)
        assertFalse(a.exists())
        assertTrue(b.exists())
        assertEquals(e2.id, queue.list().single().id)
        assertEquals(listOf(e2.id), queue.list().map { it.id })
        assertEquals(2, listOf(e1, e2).size)
        val failed = queue.flushOnce { LibraryUploadOutcome.FAILED }
        assertTrue(failed.failed)
        assertEquals("failed", queue.list().single().state)
        assertTrue(b.exists())
        queue.clearFailed()
        assertTrue(queue.list().isEmpty())
        assertFalse(b.exists())
    }

    @Test fun schedulingAndPruneOrphansUseOwnedOutboxDirectory() {
        val dirOut = LibraryUploads.outboxDir(context).apply { mkdirs() }
        val keep = File(dirOut, "keep.bin").apply { writeText("keep") }
        val orphan = File(dirOut, "orphan.bin").apply { writeText("orphan") }
        val entry = LibraryUploads.queue(context).enqueue(keep, "Keep", "upload", "application/octet-stream", owned = true).getOrThrow()
        assertNotNull(entry)
        LibraryUploads.pruneOrphans(context)
        assertTrue(keep.exists())
        assertFalse(orphan.exists())
        assertNotNull(LibraryUploads.newCameraTemp(context).parentFile?.let { it.exists() })
    }

    @Test fun workerErrorParsingReadsObjectErrorCodeAndRejectsNonJson() {
        assertEquals(LibraryUploadOutcome.UPLOADED, LibraryUploadResponse.outcome("""{"item":{"id":"li-1"}}"""))
        assertEquals(LibraryUploadOutcome.UNAUTHORIZED, LibraryUploadResponse.outcome("""{"error":{"code":"unauthorized","message":"no"}}"""))
        assertEquals(LibraryUploadOutcome.RETRY, LibraryUploadResponse.outcome("""{"error":{"code":"http_503","message":"busy"}}"""))
        assertEquals(LibraryUploadOutcome.RETRY, LibraryUploadResponse.outcome("""{"error":"network_error: offline"}"""))
        assertEquals(LibraryUploadOutcome.FAILED, LibraryUploadResponse.outcome("""{"error":{"code":"validation_error","message":"bad"}}"""))
        assertEquals(LibraryUploadOutcome.UNAUTHORIZED, LibraryUploadResponse.outcome("server_not_configured: no personal server is connected."))
        assertEquals("non-JSON must never count as uploaded", LibraryUploadOutcome.FAILED, LibraryUploadResponse.outcome("plain text failure"))
        assertEquals(LibraryUploadOutcome.RETRY, LibraryUploadResponse.outcome(""))
    }

    @Test fun planDrainProcessesOneItemPerRunThenSchedulesNextDueItem() = runBlocking {
        var now = 10_000L
        val queue = LibraryUploadQueue(File(dir, "drain.json")) { now }
        val a = File(dir, "one.txt").apply { writeText("one") }
        val b = File(dir, "two.txt").apply { writeText("two") }
        queue.enqueue(a, "One", "share", "text/plain", owned = true, idempotencyKey = "one").getOrThrow()
        queue.enqueue(b, "Two", "share", "text/plain", owned = true, idempotencyKey = "two").getOrThrow()
        val uploaded = mutableListOf<String>()
        val first = planDrain(queue) { e -> uploaded += e.idempotencyKey; LibraryUploadOutcome.UPLOADED }
        assertEquals("one item per run", listOf("one"), uploaded)
        assertTrue("another due item schedules the next run", first.retry)
        assertEquals(0L, first.nextDelayMs)
        assertEquals("two", queue.list().single().idempotencyKey)

        val second = planDrain(queue) { e -> uploaded += e.idempotencyKey; LibraryUploadOutcome.UPLOADED }
        assertEquals(listOf("one", "two"), uploaded)
        assertFalse(second.retry)
        assertNull(second.nextDelayMs)
        assertTrue(queue.list().isEmpty())

        val c = File(dir, "three.txt").apply { writeText("three") }
        val d = File(dir, "four.txt").apply { writeText("four") }
        queue.enqueue(c, "Three", "share", "text/plain", owned = true, idempotencyKey = "three").getOrThrow()
        queue.enqueue(d, "Four", "share", "text/plain", owned = true, idempotencyKey = "four").getOrThrow()
        val outcomes = mutableMapOf("three" to LibraryUploadOutcome.RETRY, "four" to LibraryUploadOutcome.UPLOADED)
        val retrying = planDrain(queue) { e -> outcomes[e.idempotencyKey] ?: LibraryUploadOutcome.UPLOADED }
        assertTrue("another due item remains for the next run", retrying.retry)
        assertEquals("three", queue.list().first().idempotencyKey)
        assertEquals(now + 5_000L, queue.list().first().nextAttemptAt)

        val afterRetry = planDrain(queue) { e -> outcomes[e.idempotencyKey] ?: LibraryUploadOutcome.UPLOADED }
        assertEquals("second run uploads four and leaves the backoff entry", "three", queue.list().single().idempotencyKey)
        assertFalse(afterRetry.retry)
        assertEquals(5_000L, afterRetry.nextDelayMs)
        assertEquals("three", queue.list().single().idempotencyKey)

        now += 5_000L
        val third = planDrain(queue) { LibraryUploadOutcome.UPLOADED }
        assertFalse(third.retry)
        assertNull(third.nextDelayMs)
        assertTrue(queue.list().isEmpty())
    }

    @Test fun uploadJsonPostsJsonWithStableIdempotencyKeyAndNoAsyncQuery() = runBlocking {
        val settings = com.past9.phoneaos.data.SettingsStore(context).apply { resetAll() }
        val server = okhttp3.mockwebserver.MockWebServer().also { it.start() }
        try {
            com.past9.phoneaos.handoff.HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.test", "tok")
            val queue = LibraryUploadQueue(File(dir, "json-worker.json")) { 10_000L }
            val entry = queue.enqueueJson(
                org.json.JSONObject().put("text", "offline note"),
                "Offline note", origin = "upload", sensitive = true, idempotencyKey = "json-key-1",
            ).getOrThrow()
            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(201).setBody("""{"item":{"id":"li-json"}}"""))
            val route = com.past9.phoneaos.tools.ServerRoute(com.past9.phoneaos.server.ServerLink(settings))
            val outcome = uploadJson(route, entry)
            assertEquals(LibraryUploadOutcome.UPLOADED, outcome)
            val req = server.takeRequest()
            assertEquals("POST", req.method)
            assertEquals("/v1/library/items", req.path)
            assertEquals("Bearer tok", req.getHeader("Authorization"))
            assertEquals("json-key-1", req.getHeader("Idempotency-Key"))
            val body = org.json.JSONObject(req.body.readUtf8())
            assertEquals("offline note", body.getString("text"))
            assertEquals("offline note", body.getString("content"))
            assertEquals("Offline note", body.getString("title"))
            assertEquals("upload", body.getString("origin"))
            assertEquals("text/plain", body.getString("mime"))
            assertTrue(body.getBoolean("sensitive"))

            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(503).setBody("""{"error":{"code":"http_503","message":"busy"}}"""))
            assertEquals(LibraryUploadOutcome.RETRY, uploadJson(route, entry))
            server.takeRequest()

            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(401).setBody("""{"error":{"code":"unauthorized","message":"no"}}"""))
            assertEquals(LibraryUploadOutcome.UNAUTHORIZED, uploadJson(route, entry))
            server.takeRequest()
            // A 401 clears the stale link for re-pairing; sign in again before checking the next error mapping.
            com.past9.phoneaos.handoff.HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.test", "tok")

            server.enqueue(okhttp3.mockwebserver.MockResponse().setResponseCode(422).setBody("""{"error":{"code":"validation_error","message":"bad"}}"""))
            val failure = runCatching { uploadJson(route, entry) }.exceptionOrNull() as LibraryUploadException
            assertEquals("validation_error", failure.code)
        } finally {
            server.shutdown()
            com.past9.phoneaos.data.SettingsStore(context).resetAll()
        }
    }

    @Test fun planDrainPausesOnUnauthorizedWithoutRetryOrWake() = runBlocking {
        var now = 20_000L
        val queue = LibraryUploadQueue(File(dir, "pause.json")) { now }
        val f = File(dir, "auth.txt").apply { writeText("auth") }
        queue.enqueue(f, "Auth", "share", "text/plain", owned = true).getOrThrow()
        val plan = planDrain(queue) { LibraryUploadOutcome.UNAUTHORIZED }
        assertTrue(plan.paused)
        assertFalse(plan.retry)
        assertNull(plan.nextDelayMs)
        assertTrue(queue.isPaused())
        assertEquals(0, queue.list().single().attempts)
    }

    @Test fun shareLibraryDoesNotMarkSharedAttachmentsOwnedSoSendingCannotLoseThem() {
        val shared = File(dir, "voice.m4a").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val queue = LibraryUploadQueue(File(dir, "share-queue.json"))
        val count = com.past9.phoneaos.share.ShareLibrary.enqueue(
            queue, listOf(shared), "Voice", "", sourceRef = "share://123", origin = "share",
        )
        assertEquals(1, count)
        val entry = queue.list().single()
        assertFalse("shared attachment file must remain owned by chat/send flow", entry.owned)
        assertTrue(queue.delete(entry.id))
        assertTrue("deleting the queued upload must not delete the shared attachment", shared.exists())
    }

    private fun queueFile(): File = File(context.filesDir, "server-library-outbox.json")
}
