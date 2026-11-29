package com.past9.phoneaos

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.DEFAULT_RING_MS
import com.past9.phoneaos.data.TriggerRow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Schema 8 adds the reminder values a routine uses for the alert its run posts, plus the text that alert repeats.
 * Every column is defaulted, so an upgraded routine keeps today's plain notification and an open task reminder is
 * untouched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema8MigrationTest {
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

    /** A version-7 pair of tables, exactly the pre-8 columns the migration touches. */
    private fun schema7(): SupportSQLiteDatabase {
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE triggers (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, " +
                                "kind TEXT NOT NULL, spec TEXT NOT NULL, prompt TEXT NOT NULL, enabled INTEGER NOT NULL, " +
                                "lastRunAt INTEGER, lastResult TEXT NOT NULL, cursor TEXT NOT NULL, createdAt INTEGER NOT NULL)",
                        )
                        db.execSQL(
                            "CREATE TABLE reminder_state (taskId INTEGER NOT NULL, dueAt INTEGER NOT NULL, phase TEXT NOT NULL, " +
                                "tries INTEGER NOT NULL, nextAt INTEGER, ack TEXT NOT NULL, lastFiredAt INTEGER NOT NULL, " +
                                "updatedAt INTEGER NOT NULL, PRIMARY KEY(taskId))",
                        )
                        db.execSQL(
                            "INSERT INTO triggers (name, kind, spec, prompt, enabled, lastResult, cursor, createdAt, lastRunAt) " +
                                "VALUES ('Morning brief', 'daily', '07:00', 'Brief me', 1, '', '', 1, 5)",
                        )
                        db.execSQL(
                            "INSERT INTO reminder_state (taskId, dueAt, phase, tries, nextAt, ack, lastFiredAt, updatedAt) " +
                                "VALUES (9, 1000, 'escalation', 1, 2000, 'pending', 900, 950)",
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper = h
        return h.writableDatabase
    }

    @Test
    fun everyExistingRoutineKeepsTodaysPlainNotification() {
        val db = schema7()
        AppDb.MIGRATION_7_8.migrate(db)
        db.query("SELECT name, reminder, reminderSound, reminderRepeatMin, reminderMaxTries, reminderRingMs, urgent FROM triggers").use { c ->
            c.moveToFirst()
            assertEquals("Morning brief", c.getString(0))
            assertEquals("none", c.getString(1))
            assertTrueNull(c, 2)
            assertTrueNull(c, 3)
            assertTrueNull(c, 4)
            assertEquals(DEFAULT_RING_MS, c.getInt(5))
            assertEquals(0, c.getInt(6))
        }
    }

    private fun assertTrueNull(c: android.database.Cursor, column: Int) {
        assertTrue("column $column should be NULL", c.isNull(column))
    }

    @Test
    fun anOpenTaskReminderIsKeptWithNoRoutineText() {
        val db = schema7()
        AppDb.MIGRATION_7_8.migrate(db)
        db.query("SELECT taskId, ack, nextAt, body FROM reminder_state").use { c ->
            c.moveToFirst()
            assertEquals(9L, c.getLong(0))
            assertEquals("pending", c.getString(1))
            assertEquals(2000L, c.getLong(2))
            assertEquals("", c.getString(3))
        }
    }

    @Test
    fun newRoutinesCarryTheModelDefaults() = runBlocking {
        val open = AppDb.inMemory(context)
        db = open
        val id = open.triggers().upsert(TriggerRow(name = "Bank watch", kind = "daily", spec = "07:00", prompt = "Check", createdAt = 0))
        val row = open.triggers().get(id)!!
        assertEquals("none", row.reminder)
        assertNull(row.reminderSound)
        assertNull(row.reminderRepeatMin)
        assertNull(row.reminderMaxTries)
        assertEquals(DEFAULT_RING_MS, row.reminderRingMs)
        assertFalse(row.urgent)
    }
}
