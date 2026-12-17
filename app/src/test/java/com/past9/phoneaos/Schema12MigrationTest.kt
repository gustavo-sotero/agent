package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AgentEventRow
import com.past9.phoneaos.data.AppDb
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema12MigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var helper: SupportSQLiteOpenHelper? = null
    private var db: AppDb? = null

    @After fun tearDown() {
        db?.close(); helper?.close(); context.deleteDatabase(NAME)
    }

    private val schema11: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/11.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    private fun creates(): List<String> {
        val entities = schema11.getJSONArray("entities")
        val sql = mutableListOf<String>()
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            sql += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) {
                sql += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
            }
        }
        return sql
    }

    private fun version11(name: String?) = object : SupportSQLiteOpenHelper.Callback(11) {
        override fun onCreate(db: SupportSQLiteDatabase) {
            creates().forEach(db::execSQL)
        }
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Test fun theFeedIsAdditiveWithItsIndex() {
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null).callback(version11(null)).build(),
        ).also { helper = it }.writableDatabase
        AppDb.MIGRATION_11_12.migrate(old)
        old.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'agent_events'").use {
            assertEquals(1, it.count)
        }
        old.query("SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_agent_events_at'").use {
            assertEquals(1, it.count)
        }
    }

    @Test fun anUpgradingInstallReadsTheNewFeed() = runBlocking {
        context.deleteDatabase(NAME)
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(NAME).callback(version11(NAME)).build(),
        ).also { helper = it }
        old.writableDatabase.close(); old.close(); helper = null
        val open = Room.databaseBuilder(context, AppDb::class.java, NAME)
            .addMigrations(AppDb.MIGRATION_8_9, AppDb.MIGRATION_9_10, AppDb.MIGRATION_10_11, AppDb.MIGRATION_11_12, AppDb.MIGRATION_12_13, AppDb.MIGRATION_13_14, AppDb.MIGRATION_14_15, AppDb.MIGRATION_15_16, AppDb.MIGRATION_16_17, AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build()
        db = open
        open.agentEvents().insert(AgentEventRow(at = 10, kind = "routine", refId = 1, title = "Morning", line = "done", status = "ok"))
        assertEquals(listOf("Morning"), open.agentEvents().recent(10).map { it.title })
    }

    private companion object { const val NAME = "schema12-migration-test.db" }
}
