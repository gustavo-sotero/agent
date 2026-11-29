package com.past9.phoneaos

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.HabitCheckinRow
import com.past9.phoneaos.data.HabitRow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Schema 7 adds targets and windows to a habit and a counter to a check-in. The columns are defaulted, so every old
 * row keeps today's behaviour exactly, and a done check-in becomes a count of one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema7MigrationTest {
    private lateinit var context: Context
    private var helper: SupportSQLiteOpenHelper? = null
    private var db: AppDb? = null

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After fun tearDown() {
        db?.close()
        helper?.close()
    }

    /** A version-6 pair of tables, exactly the pre-7 columns the migration touches. */
    private fun schema6(): SupportSQLiteDatabase {
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE habits (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, " +
                                "frequency TEXT NOT NULL, preferredTime TEXT NOT NULL, reminderIntensity TEXT NOT NULL, " +
                                "active INTEGER NOT NULL, createdAt INTEGER NOT NULL)",
                        )
                        db.execSQL(
                            "CREATE TABLE habit_checkins (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, habitId INTEGER NOT NULL, " +
                                "date TEXT NOT NULL, state TEXT NOT NULL, note TEXT NOT NULL, at INTEGER NOT NULL)",
                        )
                        db.execSQL("INSERT INTO habits (title, frequency, preferredTime, reminderIntensity, active, createdAt) VALUES ('Water', 'daily', '08:00', 'normal', 1, 1)")
                        db.execSQL("INSERT INTO habit_checkins (habitId, date, state, note, at) VALUES (1, '2026-11-26', 'done', '', 1)")
                        db.execSQL("INSERT INTO habit_checkins (habitId, date, state, note, at) VALUES (1, '2026-11-25', 'partial', '', 1)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper = h
        return h.writableDatabase
    }

    @Test
    fun everyExistingHabitKeepsTodaysBehaviour() {
        val db = schema6()
        AppDb.MIGRATION_6_7.migrate(db)
        db.query("SELECT windowEnd, everyMin, dailyTarget, unit, maxPerDay FROM habits").use { c ->
            c.moveToFirst()
            assertEquals("", c.getString(0))
            assertEquals(0, c.getInt(1))
            assertEquals(1, c.getInt(2))
            assertEquals("", c.getString(3))
            assertEquals(0, c.getInt(4))
        }
    }

    @Test
    fun aDoneCheckinBecomesOneAndEverythingElseStaysZero() {
        val db = schema6()
        AppDb.MIGRATION_6_7.migrate(db)
        db.query("SELECT date, `count` FROM habit_checkins ORDER BY date").use { c ->
            c.moveToNext()
            assertEquals("2026-11-25", c.getString(0))
            assertEquals(0, c.getInt(1))
            c.moveToNext()
            assertEquals("2026-11-26", c.getString(0))
            assertEquals(1, c.getInt(1))
        }
    }

    @Test
    fun newRowsCarryTheModelDefaults() = runBlocking {
        val open = AppDb.inMemory(context)
        db = open
        val id = open.habits().insert(HabitRow(title = "Walk", frequency = "daily", createdAt = 0))
        val row = open.habits().habit(id)!!
        assertEquals("", row.windowEnd)
        assertEquals(0, row.everyMin)
        assertEquals(1, row.dailyTarget)
        assertEquals("", row.unit)
        assertEquals(0, row.maxPerDay)
        val checkin = HabitCheckinRow(habitId = id, date = "2026-11-27", state = "partial", count = 3, at = 1)
        open.habits().upsertCheckin(checkin)
        assertEquals(3, open.habits().checkins(id, "2026-11-01").single().count)
    }
}
