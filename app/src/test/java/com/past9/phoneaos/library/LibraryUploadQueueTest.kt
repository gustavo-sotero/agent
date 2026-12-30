package com.past9.phoneaos.library

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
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
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryUploadQueueTest {
    private lateinit var dir: File
    private var now = 1_000L
    private lateinit var file: File
    private lateinit var queue: LibraryUploadQueue

    private fun deleteTree(f: File) {
        if (f.isDirectory) f.listFiles()?.forEach(::deleteTree)
        f.delete()
    }

    @Before fun setUp() {
        dir = Files.createTempDirectory("lib-outbox-test").toFile()
        file = File(dir, "outbox.json")
        queue = LibraryUploadQueue(file) { now }
    }

    @After fun tearDown() { deleteTree(dir) }

    @Test fun persistsVersionedSchemaAtomicallyReloadsAndDeduplicatesIdempotencyKeys() {
        val a = File(dir, "a.txt").apply { writeText("hello") }
        val e1 = queue.enqueue(a, "Doc", "upload", "text/plain", true, false, idempotencyKey = "same-key").getOrThrow()
        val e2 = queue.enqueue(a, "Other", "share", "text/plain", false, false, idempotencyKey = "same-key").getOrThrow()
        assertEquals(e1.id, e2.id)
        assertEquals(1, queue.list().size)
        assertTrue(file.exists())
        val raw = file.readText()
        assertTrue(raw.contains("\"version\":2"))
        assertTrue(raw.contains("\"idempotencyKey\":\"same-key\""))
        assertTrue(raw.contains("\"state\":\"pending\""))
        assertTrue(raw.contains("\"sourceKind\":\"file\""))
        assertTrue(raw.contains("\"kind\":\"file\""))
        assertFalse(raw.contains("Authorization"))
        assertFalse(raw.contains("Bearer"))
        assertFalse(dir.listFiles()!!.any { it.name.contains(".tmp-") })
        val reloaded = LibraryUploadQueue(file) { now }
        assertEquals(e1.id, reloaded.list().single().id)
        assertEquals("Doc", reloaded.list().single().title)
    }

    @Test fun successDeletesOwnedLocalAfterFlushAndRemovesEntry() = runBlocking {
        val a = File(dir, "owned.txt").apply { writeText("hello") }
        val entry = queue.enqueue(a, "Owned", "upload", "text/plain", false, owned = true).getOrThrow()
        val seen = mutableListOf<String>()
        val out = queue.flushOnce { e ->
            assertEquals(entry.id, e.id)
            assertEquals(entry.idempotencyKey, e.idempotencyKey)
            seen += e.idempotencyKey
            LibraryUploadOutcome.UPLOADED
        }
        assertTrue(out.uploaded)
        assertEquals(1, seen.size)
        assertFalse(a.exists())
        assertTrue(queue.list().isEmpty())
    }

    @Test fun retryBackoffMatchesExactScheduleAndFailsAfterFiveAttempts() = runBlocking {
        val a = File(dir, "retry.txt").apply { writeText("retry") }
        val entry = queue.enqueue(a, "Retry", "upload", "text/plain", false, owned = false).getOrThrow()
        val delays = listOf(5_000L, 15_000L, 60_000L, 300_000L, 900_000L)
        var expectedAttempt = 1
        for (delay in delays) {
            val before = now
            val out = queue.flushOnce(force = false) { LibraryUploadOutcome.RETRY }
            if (expectedAttempt < LibraryOutboxLimits.MAX_ATTEMPTS) assertTrue(out.retryable) else assertFalse(out.retryable)
            val e = queue.list().single()
            assertEquals(expectedAttempt, e.attempts)
            if (expectedAttempt < LibraryOutboxLimits.MAX_ATTEMPTS) {
                assertEquals("pending", e.state)
                assertEquals(before + delay, e.nextAttemptAt)
                // Before nextAttemptAt a non-forced flush must not touch the entry.
                now += delay - 1
                val skipped = queue.flushOnce(force = false) { error("must not upload before backoff") }
                assertFalse(skipped.uploaded)
                assertEquals(expectedAttempt, queue.list().single().attempts)
                now = before + delay
            } else {
                assertEquals("failed", e.state)
                assertTrue(e.failed)
                assertFalse(queue.flushOnce(force = false) { error("failed must not retry") }.uploaded)
            }
            expectedAttempt++
        }
        assertTrue(queue.retry() >= 1)
        val reset = queue.list().single()
        assertEquals(0, reset.attempts)
        assertEquals("pending", reset.state)
        assertTrue(reset.lastError.isNullOrEmpty())
    }

    @Test fun fourXxFailsNonRetryablyAnd401PausesWithoutBurningAttempts() = runBlocking {
        val a = File(dir, "bad.txt").apply { writeText("bad") }
        val b = File(dir, "auth.txt").apply { writeText("auth") }
        val bad = queue.enqueue(a, "Bad", "email", "text/plain", true).getOrThrow()
        val auth = queue.enqueue(b, "Auth", "email", "text/plain", true).getOrThrow()
        val failed = queue.flushOnce { LibraryUploadOutcome.FAILED }
        assertTrue(failed.failed)
        assertEquals("failed", queue.list().first { it.id == bad.id }.state)
        assertEquals(0, queue.list().first { it.id == bad.id }.attempts)
        assertEquals("failed", failed.entry?.state)
        // Reset bad to pending for the 401 scenario.
        queue.retry(bad.id)
        // Oldest entry is bad again; fail it with unauthorized to test pause without attempt burn.
        val unauthorized = queue.flushOnce(force = false) { LibraryUploadOutcome.UNAUTHORIZED }
        assertTrue(unauthorized.paused)
        assertTrue(queue.isPaused())
        val authEntry = queue.list().first { it.id == auth.id }
        assertEquals(0, authEntry.attempts)
        assertEquals("pending", authEntry.state)
        val skipped = queue.flushOnce(force = true) { error("paused queue must not upload") }
        assertTrue(skipped.paused)
        assertFalse(skipped.uploaded)
        queue.resume()
        assertFalse(queue.isPaused())
    }

    @Test fun contentEntriesPersistBase64MaterializeAndRespectBounds() {
        val text = "shared text".toByteArray()
        val entry = queue.enqueueContent(text, "Shared", "share", "text/plain", idempotencyKey = "text-key").getOrThrow()
        val dup = queue.enqueueContent(text, "Again", "share", "text/plain", idempotencyKey = "text-key").getOrThrow()
        assertEquals(entry.id, dup.id)
        assertNotNull(entry.contentBase64)
        val mat = entry.materializeForUpload(dir)
        assertNotNull(mat)
        assertEquals("shared text", mat!!.readText())
        val raw = file.readText()
        assertFalse(raw.contains("secret-token"))

        // 50-entry limit is explicit.
        for (i in 0 until 49) {
            queue.enqueueContent("item-$i".toByteArray(), "Item $i", "upload", "text/plain").getOrThrow()
        }
        assertEquals(50, queue.list().size)
        val overflow = queue.enqueueContent("over".toByteArray(), "Over", "upload", "text/plain")
        assertTrue(overflow.exceptionOrNull()?.message?.contains("queue_full") == true)
        assertEquals(50, queue.list().size)

        // 100 MiB per-file limit is explicit (sparse file avoids real allocation).
        val bigDir = File(dir, "big").apply { mkdirs() }
        val bigQueue = LibraryUploadQueue(File(bigDir, "outbox.json")) { now }
        val huge = File(bigDir, "huge.bin").apply {
            RandomAccessFile(this, "rw").use { it.setLength(LibraryOutboxLimits.MAX_FILE_BYTES + 1) }
        }
        val tooBig = bigQueue.enqueue(huge, "Huge", "upload", "application/octet-stream")
        assertTrue(tooBig.exceptionOrNull()?.message?.contains("too_large") == true || tooBig.exceptionOrNull()?.message?.contains("file_too_large") == true)
        assertTrue(bigQueue.list().isEmpty())
        assertNull(tooBig.getOrNull())
    }

    @Test fun deleteAndClearFailedRemoveOwnedLocalFiles() = runBlocking {
        val a = File(dir, "delete.txt").apply { writeText("delete") }
        val entry = queue.enqueue(a, "Delete", "upload", "text/plain", false, owned = true).getOrThrow()
        assertTrue(queue.delete(entry.id))
        assertFalse(a.exists())
        assertTrue(queue.list().isEmpty())

        val b = File(dir, "fail.txt").apply { writeText("fail") }
        queue.enqueue(b, "Fail", "upload", "text/plain", false, owned = true).getOrThrow()
        queue.flushOnce { LibraryUploadOutcome.FAILED }
        assertEquals(1, queue.clearFailed())
        assertFalse(b.exists())
        assertTrue(queue.list().isEmpty())
    }

    @Test fun contentMaterializedFileIsDeletedAndUploadingStateRecoversOnReload() = runBlocking {
        val content = queue.enqueueContent("shared text".toByteArray(), "Shared", "share", "text/plain", idempotencyKey = "mat-key").getOrThrow()
        val mat = content.materializeForUpload(dir)!!
        assertTrue(mat.isFile)
        assertTrue(File(dir, "library-outbox").listFiles()!!.any { it.name == mat.name })
        assertTrue(queue.flushOnce { LibraryUploadOutcome.UPLOADED }.uploaded)
        assertFalse("materialized content file must not leak after upload", mat.exists())
        assertTrue(queue.list().isEmpty())

        val f = File(dir, "crash.txt").apply { writeText("crash") }
        queue.enqueue(f, "Crash", "upload", "text/plain", owned = false).getOrThrow()
        val raw = org.json.JSONObject(file.readText())
        raw.getJSONArray("entries").getJSONObject(0).put("state", "uploading")
        file.writeText(raw.toString())
        val reloaded = LibraryUploadQueue(file) { now }
        assertEquals("pending", reloaded.list().single().state)
        assertTrue(reloaded.flushOnce { LibraryUploadOutcome.UPLOADED }.uploaded)

        // An entry stuck at the attempt cap recovers as failed, not pending.
        queue.enqueue(f, "Capped", "upload", "text/plain", owned = false).getOrThrow()
        val raw2 = org.json.JSONObject(file.readText())
        raw2.getJSONArray("entries").getJSONObject(0).put("state", "uploading").put("attempts", LibraryOutboxLimits.MAX_ATTEMPTS)
        file.writeText(raw2.toString())
        val capped = LibraryUploadQueue(file) { now }.list().single()
        assertEquals("failed", capped.state)
    }

    @Test fun drainDueUploadsAllDueItemsAndSkipsFutureBackoffEntries() = runBlocking {
        val a = File(dir, "a.txt").apply { writeText("a") }
        val b = File(dir, "b.txt").apply { writeText("b") }
        val c = File(dir, "c.txt").apply { writeText("c") }
        val ea = queue.enqueue(a, "A", "upload", "text/plain", owned = true).getOrThrow()
        val first = queue.flushOnce { LibraryUploadOutcome.RETRY }
        assertTrue(first.retryable)
        // ea is now pending with nextAttemptAt = now + 5s; enqueue two more due items.
        val eb = queue.enqueue(b, "B", "upload", "text/plain", owned = true).getOrThrow()
        val ec = queue.enqueue(c, "C", "upload", "text/plain", owned = true).getOrThrow()
        val uploaded = mutableListOf<String>()
        val result = queue.drainDue { e ->
            uploaded += e.id
            if (e.id == ea.id) LibraryUploadOutcome.UPLOADED else LibraryUploadOutcome.UPLOADED
        }
        assertEquals(listOf(eb.id, ec.id), uploaded)
        assertEquals(2, result.uploaded)
        assertEquals(1, result.remaining)
        assertEquals(now + 5_000L, result.nextAttemptAt)
        assertTrue("future backoff entry kept", queue.list().single().id == ea.id)
        now += 5_000L
        val second = queue.drainDue { uploaded += it.id; LibraryUploadOutcome.UPLOADED }
        assertEquals(1, second.uploaded)
        assertEquals(listOf(eb.id, ec.id, ea.id), uploaded)
        assertEquals(0, second.remaining)
        assertTrue(queue.list().isEmpty())
    }

    @Test fun enqueueJsonPersistsV2BodyDedupesAndEnforcesOneMiBCap() {
        val body = org.json.JSONObject().put("text", "offline note").put("title", "Note")
        val e1 = queue.enqueueJson(body, "Note", origin = "upload", idempotencyKey = "json-key").getOrThrow()
        val e2 = queue.enqueueJson(org.json.JSONObject().put("text", "offline note"), "Other", origin = "upload", idempotencyKey = "json-key").getOrThrow()
        assertEquals(e1.id, e2.id)
        assertEquals(LibraryUploadKind.JSON, e1.kind)
        assertEquals("json", e1.sourceKind)
        assertEquals("offline note", queue.list().single().body!!.getString("text"))
        val raw = file.readText()
        assertTrue(raw.contains("\"version\":2"))
        assertTrue(raw.contains("\"kind\":\"json\""))
        assertTrue(raw.contains("\"body\":{"))
        assertTrue(raw.contains("offline note"))
        assertEquals(e1.id, LibraryUploadQueue(file) { now }.list().single().id)

        val huge = org.json.JSONObject().put("text", "x".repeat((LibraryOutboxLimits.MAX_JSON_BYTES + 1).toInt()))
        val rejected = queue.enqueueJson(huge, "Huge")
        assertTrue(rejected.exceptionOrNull()?.message?.contains("too_large") == true)
        assertEquals(1, queue.list().size)
    }

    @Test fun v1OutboxMigratesContentAndFileEntriesToV2OnLoad() {
        val legacy = """
            {"version":1,"paused":false,"entries":[
              {"id":"up-old-file","idempotencyKey":"k-file","title":"Old file","origin":"upload","sourceKind":"file","localPath":"${File(dir, "old.txt").apply { writeText("old") }.absolutePath.replace("\\", "\\\\")}","uri":null,"contentBase64":null,"mime":"text/plain","size":3,"createdAt":1,"attempts":0,"lastError":null,"state":"pending","nextAttemptAt":0,"sensitive":false,"owned":false,"sourceRef":null},
              {"id":"up-old-content","idempotencyKey":"k-content","title":"Old text","origin":"share","sourceKind":"content","localPath":null,"uri":null,"contentBase64":"b2xkIHRleHQ=","mime":"text/plain","size":8,"createdAt":2,"attempts":0,"lastError":null,"state":"pending","nextAttemptAt":0,"sensitive":false,"owned":true,"sourceRef":"share://1"}
            ]}
        """.trimIndent()
        file.writeText(legacy)
        val migrated = LibraryUploadQueue(file) { now }
        val entries = migrated.list()
        assertEquals(2, entries.size)
        assertEquals(LibraryUploadKind.FILE, entries.first { it.id == "up-old-file" }.kind)
        val content = entries.first { it.id == "up-old-content" }
        assertEquals(LibraryUploadKind.JSON, content.kind)
        assertEquals("b2xkIHRleHQ=", content.contentBase64)
        assertEquals("share://1", content.sourceRef)
        val persisted = org.json.JSONObject(file.readText())
        assertEquals(2, persisted.getInt("version"))
        assertEquals("file", persisted.getJSONArray("entries").getJSONObject(0).getString("kind"))
        assertEquals("json", persisted.getJSONArray("entries").getJSONObject(1).getString("kind"))
    }

    @Test fun typedFailureCodeAndMissingUriRetainConcreteLastError() = runBlocking {
        val dir2 = Files.createTempDirectory("lib-outbox-err").toFile()
        try {
            val q = LibraryUploadQueue(File(dir2, "q.json")) { now }
            val f = File(dir2, "bad.txt").apply { writeText("bad") }
            q.enqueue(f, "Bad", "upload", "text/plain", owned = true, idempotencyKey = "bad").getOrThrow()
            val res = q.flushOnce { throw LibraryUploadException("too_large") }
            assertTrue(res.failed)
            assertEquals("too_large", q.list().single().lastError)
            assertEquals("failed", q.list().single().state)

            val missing = File(dir2, "gone.txt").apply { writeText("gone") }
            q.enqueue(missing, "Gone", "upload", "text/plain", owned = false, idempotencyKey = "gone").getOrThrow()
            missing.delete()
            val gone = q.flushOnce { throw LibraryUploadException("uri_unavailable") }
            assertTrue(gone.failed)
            assertEquals("uri_unavailable", q.list().single { it.idempotencyKey == "gone" }.lastError)
        } finally {
            deleteTree(dir2)
        }
    }
}
