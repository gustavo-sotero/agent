package com.past9.phoneaos

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.HabitRow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Schema 9 gives a habit the `urgent` word a task reminder already has. The column is defaulted, so every existing
 * habit keeps its channel and its quiet hours exactly as before.
 *
 * The pre-9 database is built from the exported schema itself (`schemas/.../8.json`), so the migration is checked
 * against the shape an upgrading install actually has rather than a table this test invented.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema9MigrationTest {
    private lateinit var context: Context
    private var helper: SupportSQLiteOpenHelper? = null
    private var db: AppDb? = null

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After fun tearDown() {
        db?.close()
        helper?.close()
        context.deleteDatabase(NAME)
    }

    private val schema8: JSONObject by lazy {
        val path = "schemas/com.past9.phoneaos.data.AppDb/8.json"
        val file = listOf(File(path), File("app/$path")).first { it.isFile }
        JSONObject(file.readText()).getJSONObject("database")
    }

    /** Every create statement of the exported schema, or only the tables named in [only]. */
    private fun creates(only: Set<String>? = null): List<String> {
        val entities = schema8.getJSONArray("entities")
        val sql = mutableListOf<String>()
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            if (only != null && table !in only) continue
            sql += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) {
                sql += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
            }
        }
        return sql
    }

    /** One insistent habit, exactly as an install from before 9 has it. */
    private fun insertHabit(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO habits (title, icon, frequency, daysOfWeek, perWeek, preferredTime, windowEnd, " +
                "everyMin, dailyTarget, unit, maxPerDay, reminderIntensity, active, createdAt, archivedAt) " +
                "VALUES ('Water', '', 'daily', '', 0, '08:00', '22:00', 120, 8, 'glasses', 10, 'insistent', 1, 7, NULL)",
        )
    }

    private fun version8(name: String?, only: Set<String>? = null) = object : SupportSQLiteOpenHelper.Callback(8) {
        override fun onCreate(db: SupportSQLiteDatabase) {
            creates(only).forEach(db::execSQL)
            insertHabit(db)
        }
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Test
    fun everyExistingHabitKeepsTodaysBehaviour() {
        val db = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(version8(null, only = setOf("habits")))
                .build(),
        ).also { helper = it }.writableDatabase
        AppDb.MIGRATION_8_9.migrate(db)
        db.query("SELECT title, windowEnd, everyMin, dailyTarget, unit, maxPerDay, reminderIntensity, urgent FROM habits").use { c ->
            c.moveToFirst()
            assertEquals("Water", c.getString(0))
            assertEquals("22:00", c.getString(1))
            assertEquals(120, c.getInt(2))
            assertEquals(8, c.getInt(3))
            assertEquals("glasses", c.getString(4))
            assertEquals(10, c.getInt(5))
            assertEquals("insistent", c.getString(6))
            // An insistent habit from before this step never promised to break through Do Not Disturb.
            assertEquals(0, c.getInt(7))
        }
    }

    /** Room must accept the migrated database as a whole: a table it cannot verify is the crash an upgrade would see. */
    @Test
    fun anUpgradingUserOpensTheDatabaseAndSeesTheHabit() = runBlocking {
        context.deleteDatabase(NAME)
        val old = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(NAME).callback(version8(NAME)).build(),
        ).also { helper = it }
        old.writableDatabase.close()
        old.close()
        helper = null
        val open = Room.databaseBuilder(context, AppDb::class.java, NAME)
            .addMigrations(AppDb.MIGRATION_8_9, AppDb.MIGRATION_9_10, AppDb.MIGRATION_10_11, AppDb.MIGRATION_11_12, AppDb.MIGRATION_12_13, AppDb.MIGRATION_13_14, AppDb.MIGRATION_14_15, AppDb.MIGRATION_15_16, AppDb.MIGRATION_16_17, AppDb.MIGRATION_17_18, AppDb.MIGRATION_18_19, AppDb.MIGRATION_19_20)
            .allowMainThreadQueries()
            .build()
        db = open
        val habit = open.habits().all().single()
        assertEquals("Water", habit.title)
        assertEquals("22:00", habit.windowEnd)
        assertEquals(8, habit.dailyTarget)
        assertEquals("insistent", habit.reminderIntensity)
        assertFalse(habit.urgent)
    }

    @Test
    fun newHabitsAreNotUrgentUntilAsked() = runBlocking {
        val open = AppDb.inMemory(context)
        db = open
        val id = open.habits().insert(HabitRow(title = "Walk", frequency = "daily", createdAt = 0))
        assertFalse(open.habits().habit(id)!!.urgent)
    }

    private companion object {
        const val NAME = "schema9-migration-test.db"
    }
}
