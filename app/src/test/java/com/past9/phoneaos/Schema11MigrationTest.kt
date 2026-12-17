package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.ListItemRow
import com.past9.phoneaos.data.ListRow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Schema 11 gives a task a repeat rule and an origin, and adds user lists. Every new column is defaulted, so a task
 * written by schema 10 opens as non-recurring with no recorded origin.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema11MigrationTest {
    private lateinit var context: Context
    private var helper: SupportSQLiteOpenHelper? = null
    private var db: AppDb? = null

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext() }

    @After fun tearDown() {
        db?.close(); helper?.close(); context.deleteDatabase(NAME)
    }

    private val schema10: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/10.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates(only: Set<String>? = null): List<String> {
        val entities = schema10.getJSONArray("entities")
        val sql = mutableListOf<String>()
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            if (only != null && table !in only) continue
            sql += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) sql += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
        }
        return sql
    }

    private fun version10(name: String?, only: Set<String>? = null) = object : SupportSQLiteOpenHelper.Callback(10) {
        override fun onCreate(db: SupportSQLiteDatabase) {
            creates(only).forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO tasks (id, title, notes, status, owner, blocker, createdAt, updatedAt, urgent, reminder, " +
                    "reminderRingMs, prereq, `order`, priority) " +
                    "VALUES (5, 'Water the plants', '', 'todo', 'user', '', 100, 100, 0, 'normal', 3500, '', 0, 'normal')",
            )
        }
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Test
    fun oldTasksGainRecurrenceAndOriginDefaults() {
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(version10(null, only = setOf("tasks"))).build(),
        ).also { helper = it }.writableDatabase
        AppDb.MIGRATION_10_11.migrate(old)
        old.query("SELECT id, title, repeatRule, seriesId, source, sourceRef FROM tasks").use { c ->
            c.moveToFirst()
            assertEquals(5L, c.getLong(0))
            assertEquals("Water the plants", c.getString(1))
            assertEquals("none", c.getString(2))
            assertEquals("", c.getString(3))
            assertEquals("", c.getString(4))
            assertEquals("", c.getString(5))
        }
    }

    @Test
    fun listsAreCreatedWithTheirIndex() {
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(version10(null, only = setOf("tasks"))).build(),
        ).also { helper = it }.writableDatabase
        AppDb.MIGRATION_10_11.migrate(old)
        old.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('lists', 'list_items')").use { c ->
            val names = mutableSetOf<String>()
            while (c.moveToNext()) names += c.getString(0)
            assertEquals(setOf("lists", "list_items"), names)
        }
        old.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_list_items_listId'").use { c ->
            assertEquals(1, c.count)
        }
    }

    @Test
    fun anUpgradingUserOpensTheDatabaseAndKeepsTheTask() = runBlocking {
        context.deleteDatabase(NAME)
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(NAME).callback(version10(NAME)).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(context, AppDb::class.java, NAME)
            .addMigrations(AppDb.MIGRATION_8_9, AppDb.MIGRATION_9_10, AppDb.MIGRATION_10_11, AppDb.MIGRATION_11_12, AppDb.MIGRATION_12_13, AppDb.MIGRATION_13_14, AppDb.MIGRATION_14_15, AppDb.MIGRATION_15_16, AppDb.MIGRATION_16_17, AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build()
        db = open
        val task = open.tasks().task(5)
        assertNotNull(task)
        assertEquals("none", task!!.repeatRule)
        assertEquals("", task.seriesId)
        assertEquals("", task.source)
        assertEquals("", task.sourceRef)
        val listId = open.listDao().insertList(ListRow(title = "Groceries", createdAt = 1, updatedAt = 1))
        open.listDao().insertItem(ListItemRow(listId = listId, text = "Milk", createdAt = 1, updatedAt = 1))
        assertEquals(listOf("Milk"), open.listDao().itemsOnce(listId).map { it.text })
    }

    private companion object { const val NAME = "schema11-migration-test.db" }
}
