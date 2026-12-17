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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Schema 10 links each model row to the user row that opened its exchange; older rows default to 0. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema10MigrationTest {
    private lateinit var context: Context
    private var helper: SupportSQLiteOpenHelper? = null
    private var db: AppDb? = null

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext() }

    @After fun tearDown() {
        db?.close(); helper?.close(); context.deleteDatabase(NAME)
    }

    private val schema9: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/9.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates(only: Set<String>? = null): List<String> {
        val entities = schema9.getJSONArray("entities")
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

    private fun version9(name: String?, only: Set<String>? = null) = object : SupportSQLiteOpenHelper.Callback(9) {
        override fun onCreate(db: SupportSQLiteDatabase) {
            creates(only).forEach(db::execSQL)
            db.execSQL("INSERT INTO turns (id, thread, json, createdAt) VALUES (7, 'main', '{}', 100)")
        }
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Test
    fun oldTurnsGainAZeroGroup() {
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(version9(null, only = setOf("turns"))).build(),
        ).also { helper = it }.writableDatabase
        AppDb.MIGRATION_9_10.migrate(old)
        old.query("SELECT id, thread, json, createdAt, chatId FROM turns").use { c ->
            c.moveToFirst()
            assertEquals(7L, c.getLong(0))
            assertEquals("main", c.getString(1))
            assertEquals("{}", c.getString(2))
            assertEquals(100L, c.getLong(3))
            assertEquals(0L, c.getLong(4))
        }
    }

    @Test
    fun anUpgradingUserOpensTheDatabaseAndFindsTheTurn() = runBlocking {
        context.deleteDatabase(NAME)
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(NAME).callback(version9(NAME)).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(context, AppDb::class.java, NAME)
            .addMigrations(AppDb.MIGRATION_8_9, AppDb.MIGRATION_9_10, AppDb.MIGRATION_10_11, AppDb.MIGRATION_11_12, AppDb.MIGRATION_12_13, AppDb.MIGRATION_13_14, AppDb.MIGRATION_14_15, AppDb.MIGRATION_15_16, AppDb.MIGRATION_16_17, AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build()
        db = open
        val turn = open.chat().turns().single()
        assertEquals(7L, turn.id)
        assertEquals(0L, turn.chatId)
    }

    private companion object { const val NAME = "schema10-migration-test.db" }
}
