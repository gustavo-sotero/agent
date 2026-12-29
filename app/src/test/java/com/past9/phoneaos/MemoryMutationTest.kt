package com.past9.phoneaos

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.MemoryDeleteResult
import com.past9.phoneaos.data.MemoryFailure
import com.past9.phoneaos.data.MemoryLimits
import com.past9.phoneaos.data.MemoryMutations
import com.past9.phoneaos.data.MemoryPack
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.MemorySaveResult
import com.past9.phoneaos.data.MemoryTransfer
import com.past9.phoneaos.tools.MemorySaveTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The exact Memory writes: a selected count is verified inside one transaction, undo restores only missing ids, and
 * an import cannot walk past its entry/page/body bounds without saying so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryMutationTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun db() = AppDb.inMemory(ctx)
    private suspend fun fill(db: AppDb, count: Int) = db.withTransaction {
        repeat(count) { i -> db.memory().insert(MemoryRow(title = "Page $i", body = "body $i", updatedAt = 1_000L + i)) }
    }
    private fun zip(vararg entries: Pair<String, String?>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); if (t != null) z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    @Test fun bulkDeleteIsExactAndUndoRestoresOnlyMissingRows() = runBlocking {
        val db = db()
        fill(db, 25)
        val ids = db.memory().list().take(20).map { it.id }

        // The count the screen saw is part of the operation: any drift aborts it before a row is deleted.
        val stale = MemoryMutations.delete(ids, expectedCount = 21, db = db)
        assertEquals(MemoryDeleteResult.StaleSelection(21, 20), stale)
        assertEquals(25, db.memory().count())

        val done = MemoryMutations.delete(ids, expectedCount = 20, db = db, undoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertTrue(done is MemoryDeleteResult.Deleted)
        assertEquals(20, (done as MemoryDeleteResult.Deleted).rows.size)
        assertEquals(5, db.memory().count())

        // A newer row takes one of the freed ids before the undo: it is reported, not overwritten.
        db.memory().insert(MemoryRow(id = ids[0], title = "Newer work", body = "Written after the delete."))
        val restored = MemoryMutations.restore(done.rows, db)
        assertEquals(19, restored.restored)
        assertEquals(1, restored.conflicts)
        assertEquals("Newer work", db.memory().get(ids[0])!!.title)
        assertEquals(25, db.memory().count())
    }

    @Test fun moreThanTwentyRowsIsPermanentAndNeverAdvertisesUndo() = runBlocking {
        val db = db()
        fill(db, 25)
        val ids = db.memory().list().map { it.id }.take(21)
        assertEquals(21, MemoryMutations.delete(ids, 21, db).let { (it as MemoryDeleteResult.Permanent).count })
        assertEquals(4, db.memory().count())
        assertEquals(MemoryFailure.LOCAL_WRITE, (MemoryMutations.delete(emptyList(), 0, db) as MemoryDeleteResult.Failed).reason)
    }

    @Test fun saveIsATypedCollisionAndKeepsThePagesSource() = runBlocking {
        val db = db()
        db.memory().insert(MemoryRow(title = "Lerato", body = "Sister."))
        val collision = MemoryMutations.save(MemoryRow(title = "lerato", body = "Duplicate."), allowDuplicate = false, db = db)
        assertTrue(collision is MemorySaveResult.Collision)
        assertEquals("Lerato", (collision as MemorySaveResult.Collision).matches.single().title)
        assertEquals(1, db.memory().count())

        val separate = MemoryMutations.save(MemoryRow(title = "Lerato", body = "Duplicate."), allowDuplicate = true, db = db)
        assertTrue(separate is MemorySaveResult.Saved)
        assertEquals(2, db.memory().count())

        // An imported page keeps saying imported when the screen edits it.
        val imported = MemoryMutations.save(MemoryRow(title = "Bakkie", body = "The 2014 Hilux.", source = "import"), false, db)
        assertEquals("import", (imported as MemorySaveResult.Saved).row.source)
        assertEquals("import", db.memory().byTitle("Bakkie")!!.source)

        // The same page may be saved under its own name; an empty page is refused rather than wiping anything.
        assertEquals(MemoryFailure.LOCAL_WRITE, (MemoryMutations.save(MemoryRow(title = "Lerato", body = " "), true, db) as MemorySaveResult.Failed).reason)
    }

    @Test fun saveBumpsRevisionMonotonicUpdatedAtAndAgentStaleRevisionConflicts() = runBlocking {
        val db = db()
        val id = db.memory().insert(MemoryRow(title = "Fact", body = "old", revision = 2, updatedAt = 1_000L))
        // An agent holding revision 1 cannot overwrite the current revision 2.
        val stale = MemorySaveTool(db.memory()).run(
            JSONObject().put("title", "Fact").put("body", "hacked").put("revision", 1), quiet)
        assertTrue(stale, stale.contains("\"conflict\""))
        assertEquals("old", db.memory().get(id)!!.body)
        assertEquals(2, db.memory().get(id)!!.revision)

        // The UI path passes the old row without touching revision/updatedAt: the single save choke point fixes both.
        val saved = MemoryMutations.save(
            MemoryRow(id = id, title = "Fact", body = "new", revision = 0, updatedAt = 0L), false, db) as MemorySaveResult.Saved
        assertEquals(3, saved.row.revision)
        assertTrue("updatedAt moves past the old row even inside one ms", saved.row.updatedAt >= 1_001L)
        assertEquals(3, db.memory().get(id)!!.revision)
        val again = MemoryMutations.save(
            MemoryRow(id = id, title = "Fact", body = "newer", revision = 0, updatedAt = 0L), false, db) as MemorySaveResult.Saved
        assertEquals(4, again.row.revision)
        assertTrue("updatedAt is monotonic", again.row.updatedAt > saved.row.updatedAt)
    }

    @Test fun importCapsEveryEntryAndReportsTruncationAtomically() = runBlocking {
        // 20,001 directory entries: every entry counts, the one page still comes in, and the excess is reported.
        var dirs = 0
        val manyDirs = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("page.md")); z.write("# One\nA page.".toByteArray()); z.closeEntry()
                while (dirs < MemoryTransfer.MAX_ENTRIES) { z.putNextEntry(ZipEntry("d$dirs/")); z.closeEntry(); dirs++ }
            }
        }.toByteArray()
        val db = db()
        val fromZip = MemoryTransfer.importFrom("dirs.zip", ByteArrayInputStream(manyDirs), db)
        assertEquals(1, fromZip.pages)
        assertTrue("entries past the ceiling are reported", fromZip.result.limitDropped >= 1)

        // 20,001 JSON pages: 20,000 are written, exactly one is reported left out, one transaction.
        val fresh = db()
        val pages = "[" + (1..MemoryTransfer.MAX_PAGES + 1).joinToString(",") { """{"title":"P$it","body":"body $it"}""" } + "]"
        val fromJson = MemoryTransfer.importFrom("pages.json", ByteArrayInputStream(pages.toByteArray()), fresh)
        assertEquals(MemoryTransfer.MAX_PAGES, fromJson.pages)
        assertEquals(1, fromJson.result.limitDropped)
        assertEquals(MemoryTransfer.MAX_PAGES, fresh.memory().count())

        // Long titles and bodies are shortened and disclosed, never silently.
        val long = db()
        val longImport = MemoryTransfer.importFrom("long.json", ByteArrayInputStream(
            """[{"title":"${"t".repeat(201)}","body":"${"b".repeat(30_001)}"}]""".toByteArray()), long)
        assertEquals(1, longImport.result.truncatedTitles)
        assertEquals(1, longImport.result.truncatedBodies)
        assertEquals(MemoryTransfer.MAX_TITLE, long.memory().list().single().title.length)
        assertEquals(MemoryTransfer.MAX_BODY, long.memory().list().single().body.length)
        assertTrue(longImport.message().contains("shortened"))
    }

    @Test fun aMalformedImportWritesNothingAndPackFilesAreCapped() = runBlocking {
        val db = db()
        db.memory().insert(MemoryRow(title = "Keep", body = "kept"))
        val before = db.memory().count()
        assertEquals(0, MemoryTransfer.importFrom("junk.zip", ByteArrayInputStream("PK not a zip".toByteArray()), db).pages)
        assertEquals(before, db.memory().count())

        // A pending pack over 8MiB is renamed failed without touching Room.
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        File(dir, MemoryPack.FILE).writeBytes(ByteArray(MemoryTransfer.MAX_FILE + 1))
        assertEquals(0, MemoryPack.importPending(ctx, db))
        assertEquals(before, db.memory().count())
        assertTrue(MemoryPack.pending(ctx).isEmpty())
        assertTrue(dir.listFiles().orEmpty().any { it.name.startsWith("${MemoryPack.FILE}.failed-") })

        // A normal pack lands through the same bounded, transactional writer.
        File(dir, MemoryPack.FILE).writeText("""[{"title":"From adb","body":"A pack page."}]""")
        assertEquals(1, MemoryPack.importPending(ctx, db))
        assertNotNull(db.memory().byTitle("From adb"))
    }
}
