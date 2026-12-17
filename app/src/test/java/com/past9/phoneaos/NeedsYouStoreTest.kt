package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.NeedsYouAudit
import com.past9.phoneaos.agent.NeedsYouEngine
import com.past9.phoneaos.agent.NeedsYouStore
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ChatItem
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NeedsYouStoreTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDb
    private val day = "2026-12-17"
    private val now = 1_800_000_000_000L
    private var helper: SupportSQLiteOpenHelper? = null
    private var migrated: AppDb? = null

    @Before fun setUp() { db = AppDb.inMemory(ctx) }

    @After fun tearDown() {
        migrated?.close(); helper?.close(); ctx.deleteDatabase("needs-you-migration-test.db")
    }

    private fun overdue(id: Long, title: String) = NeedsYouEngine.OverdueTask(id, title, now - id * 3_600_000L)

    @Test fun maxThreePerDayAndDedupe() = runBlocking {
        val tasks = (1..6).map { overdue(it.toLong(), "Task $it") }
        val first = NeedsYouAudit.audit(db.needsYou(), tasks, emptyList(), emptyList(), day, now)
        assertEquals(3, first.size)
        // Running again never adds a fourth row or duplicates keys.
        val second = NeedsYouAudit.audit(db.needsYou(), tasks, emptyList(), emptyList(), day, now)
        assertTrue(second.isEmpty())
        val rows = db.needsYou().forDay(day)
        assertEquals(3, rows.size)
        assertEquals(3, rows.map { it.key }.toSet().size)
        assertEquals(3, db.needsYou().flowForDay(day).first().size)
    }

    @Test fun quietHoursDeferWithoutWriting() = runBlocking {
        val out = NeedsYouAudit.audit(db.needsYou(), listOf(overdue(1, "Pay rent")), emptyList(), emptyList(), day, now, quiet = true)
        assertTrue(out.isEmpty())
        assertTrue(db.needsYou().forDay(day).isEmpty())
    }

    @Test fun modelFailureFallsBackToDeterministicCandidates() = runBlocking {
        val tasks = listOf(overdue(1, "Pay rent"), overdue(2, "Call bank"))
        val failing = NeedsYouAudit.audit(db.needsYou(), tasks, emptyList(), emptyList(), day, now) { throw IllegalStateException("offline") }
        assertEquals(2, failing.size)
        assertTrue(failing.any { it.title == "Overdue: Pay rent" })
        assertTrue(failing.any { it.title == "Overdue: Call bank" })
    }

    @Test fun modelCanOnlyRewriteExistingCandidates() = runBlocking {
        val tasks = listOf(overdue(1, "Pay rent"), overdue(2, "Call bank"))
        val out = NeedsYouAudit.audit(db.needsYou(), tasks, emptyList(), emptyList(), day, now) {
            """{"items":[{"key":"invented","title":"Invented"},{"key":"task:2","title":"Call the bank today","why":"Fees start tomorrow"}]}"""
        }
        assertEquals(1, out.size)
        assertEquals("task:2", out.first().key)
        assertEquals("Call the bank today", out.first().title)
        assertTrue(db.needsYou().forDay(day).none { it.key == "invented" })
    }

    @Test fun snoozeHidesUntilDueAndResolveDropsFromHome() = runBlocking {
        val rows = NeedsYouAudit.audit(db.needsYou(), listOf(overdue(1, "Pay rent"), overdue(2, "Call bank")), emptyList(), emptyList(), day, now)
        val id = rows.first().id
        assertTrue(NeedsYouStore.snooze(db.needsYou(), id, now + 3_600_000L))
        assertEquals(1, NeedsYouStore.visible(db.needsYou().forDay(day), now).size)
        assertTrue(NeedsYouStore.visible(db.needsYou().forDay(day), now + 3_600_001L).any { it.id == id })
        assertTrue(NeedsYouStore.resolve(db.needsYou(), rows[1].id, now + 10))
        assertTrue(NeedsYouStore.visible(db.needsYou().forDay(day), now + 3_600_001L).none { it.id == rows[1].id })
        assertEquals(now + 10, db.needsYou().byId(rows[1].id)!!.resolvedAt)
        assertFalse(NeedsYouStore.resolve(db.needsYou(), rows[1].id, now + 20))
        assertTrue(NeedsYouStore.drop(db.needsYou(), id))
        assertTrue(NeedsYouStore.visible(db.needsYou().forDay(day), now + 3_600_001L).isEmpty())
    }

    @Test fun snoozedOrResolvedKeysAreNotReadded() = runBlocking {
        val rows = NeedsYouAudit.audit(db.needsYou(), listOf(overdue(1, "Pay rent")), emptyList(), emptyList(), day, now)
        NeedsYouStore.resolve(db.needsYou(), rows.first().id, now)
        val tasks = listOf(overdue(1, "Pay rent"), overdue(2, "Call bank"))
        val again = NeedsYouAudit.audit(db.needsYou(), tasks, emptyList(), emptyList(), day, now)
        assertEquals(listOf("task:2"), again.map { it.key })
    }

    // ---- Room v15 migration -------------------------------------------------------------------------

    private val schema14: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/14.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates(): List<String> {
        val entities = schema14.getJSONArray("entities")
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

    @Test fun migration14To15CreatesNeedsYouAndPreservesRows() = runBlocking {
        val name = "needs-you-migration-test.db"
        ctx.deleteDatabase(name)
        val cb = object : SupportSQLiteOpenHelper.Callback(14) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                creates().forEach(db::execSQL)
                db.execSQL("INSERT INTO chat_items (kind, text, meta, createdAt) VALUES ('user', 'kept row', '{}', 42)")
            }
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ctx).name(name).callback(cb).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(ctx, AppDb::class.java, name)
            .addMigrations(AppDb.MIGRATION_8_9, AppDb.MIGRATION_9_10, AppDb.MIGRATION_10_11, AppDb.MIGRATION_11_12, AppDb.MIGRATION_12_13, AppDb.MIGRATION_13_14, AppDb.MIGRATION_14_15, AppDb.MIGRATION_15_16, AppDb.MIGRATION_16_17, AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build().also { migrated = it }
        defaultValue()
        assertEquals("kept row", open.chat().items().single().text)
        open.needsYou().insert(com.past9.phoneaos.data.NeedsYouRow(day = day, key = "task:1", kind = "overdue_task", title = "Pay rent", createdAt = now))
        assertEquals(1, open.needsYou().forDay(day).size)
        // Unique (day,key) rejects a duplicate through INSERT IGNORE.
        val dup = open.needsYou().insert(com.past9.phoneaos.data.NeedsYouRow(day = day, key = "task:1", kind = "overdue_task", title = "Again", createdAt = now))
        assertEquals(-1L, dup)
        assertEquals(1, open.needsYou().forDay(day).size)
    }

    private fun defaultValue() = Unit
}
