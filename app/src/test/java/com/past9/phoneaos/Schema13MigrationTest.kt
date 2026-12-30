package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M2: schema 13 exists and upgrades from 12/13/14 preserve memory rows (no destructive fallback). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema13MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var helper: SupportSQLiteOpenHelper? = null
    private var db: AppDb? = null
    private val names = mutableListOf<String>()

    @After fun tearDown() {
        db?.close(); helper?.close()
        names.forEach { context.deleteDatabase(it) }
    }

    private fun schema(version: Int): JSONObject {
        val path = "schemas/com.past9.phoneaos.data.AppDb/$version.json"
        val file = listOf(java.io.File(path), java.io.File("app/$path")).first { it.isFile }
        return JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates(version: Int): List<String> {
        val entities = schema(version).getJSONArray("entities")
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

    private fun migrations() = arrayOf(
        AppDb.MIGRATION_12_13, AppDb.MIGRATION_13_14, AppDb.MIGRATION_14_15, AppDb.MIGRATION_15_16,
        AppDb.MIGRATION_16_17, AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20,
    )

    private fun openFrom(version: Int, insert: (SupportSQLiteDatabase) -> Unit): AppDb {
        val name = "schema${version}-migration-test.db"
        names += name
        context.deleteDatabase(name)
        val cb = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(sdb: SupportSQLiteDatabase) {
                creates(version).forEach(sdb::execSQL)
                insert(sdb)
            }
            override fun onUpgrade(sdb: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name).callback(cb).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        return Room.databaseBuilder(context, AppDb::class.java, name)
            .addMigrations(*migrations())
            .allowMainThreadQueries()
            .build().also { db = it }
    }

    @Test fun schema13ExistsAndHasTheMemoryColumnsAndIndex() {
        val s = schema(13)
        assertEquals(13, s.getInt("version"))
        val entities = s.getJSONArray("entities")
        var memories: JSONObject? = null
        var triggers: JSONObject? = null
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            if (e.getString("tableName") == "memories") memories = e
            if (e.getString("tableName") == "triggers") triggers = e
        }
        val m = memories!!
        assertTrue(m.getString("createSql").contains("`user_controlled` INTEGER NOT NULL DEFAULT 0"))
        assertTrue(m.getString("createSql").contains("`essential` INTEGER NOT NULL DEFAULT 0"))
        assertTrue(m.getString("createSql").contains("`revision` INTEGER NOT NULL DEFAULT 0"))
        val indices = m.optJSONArray("indices")!!
        assertTrue((0 until indices.length()).any { indices.getJSONObject(it).getString("name") == "index_memories_site" })
        // Schema 13 predates routine predicates (added by migration 13->14).
        assertFalse(triggers!!.getString("createSql").contains("predicate"))
    }

    @Test fun upgradingFrom12PreservesMemoryAndAddsNewColumnsWithDefaults() = runBlocking {
        val open = openFrom(12) { sdb ->
            sdb.execSQL("INSERT INTO memories (title, body, kind, topics, pinned, source, createdAt, updatedAt) VALUES ('Existing', 'kept body', 'fact', 'tag', 0, 'agent', 10, 20)")
        }
        val row = open.memory().byTitle("Existing")!!
        assertEquals("kept body", row.body)
        assertFalse(row.essential)
        assertFalse(row.userControlled)
        assertEquals(0, row.revision)
        assertEquals(null, row.site)
    }

    @Test fun upgradingFrom13And14PreservesMemoryRowsAndUserControlledFlag() = runBlocking {
        val from13 = openFrom(13) { sdb ->
            sdb.execSQL("INSERT INTO memories (title, body, kind, topics, pinned, source, createdAt, updatedAt, essential, site, revision, user_controlled) VALUES ('From13', 'thirteen', 'fact', '', 0, 'agent', 10, 20, 0, NULL, 0, 0)")
            sdb.execSQL("INSERT INTO triggers (name, kind, spec, prompt, enabled, lastResult, cursor, createdAt, reminder, reminderRingMs, urgent) VALUES ('existing', 'routine', '{}', 'p', 1, '', '', 10, '', 0, 0)")
        }
        assertEquals("thirteen", from13.memory().byTitle("From13")!!.body)
        from13.openHelper.readableDatabase.query("SELECT predicate FROM triggers WHERE name='existing'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("", c.getString(0))
        }
        from13.close(); db = null

        val from14 = openFrom(14) { sdb ->
            sdb.execSQL("INSERT INTO memories (title, body, kind, topics, pinned, source, createdAt, updatedAt, essential, site, revision, user_controlled) VALUES ('From14', 'fourteen', 'preference', 't', 1, 'user', 10, 20, 1, 'example.com', 3, 1)")
        }
        val row = from14.memory().byTitle("From14")!!
        assertEquals("fourteen", row.body)
        assertTrue(row.essential)
        assertEquals("example.com", row.site)
        assertEquals(3, row.revision)
        assertTrue(row.userControlled)
    }
}
