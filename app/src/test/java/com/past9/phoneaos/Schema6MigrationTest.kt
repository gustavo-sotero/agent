package com.past9.phoneaos

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.DEFAULT_RING_MS
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderDnd
import com.past9.phoneaos.triggers.ReminderEscalation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Schema 6 adds one defaulted column, so an upgrade keeps every task and its reminder.
 *
 * The step is run directly against a schema-5 `tasks` table (the ALTER and its default are the risk) and then the
 * real database is opened fresh to prove the field round-trips.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Schema6MigrationTest {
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

    /** A version-5 tasks table, exactly the pre-6 columns that matter: id and the reminder settings. */
    private fun schema5(): SupportSQLiteDatabase {
        val h = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE tasks (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, " +
                                "reminder TEXT NOT NULL, reminderSound TEXT, reminderRepeatMin INTEGER, reminderMaxTries INTEGER)",
                        )
                        db.execSQL("INSERT INTO tasks (title, reminder) VALUES ('Buy stamps', 'normal')")
                        db.execSQL("INSERT INTO tasks (title, reminder) VALUES ('Call plumber', 'insistent')")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper = h
        return h.writableDatabase
    }

    @Test
    fun everyExistingTaskGetsTheDeliveredRing() {
        val db = schema5()
        AppDb.MIGRATION_5_6.migrate(db)
        db.query("SELECT title, reminderRingMs FROM tasks ORDER BY id").use { c ->
            assertEquals(2, c.count)
            while (c.moveToNext()) {
                assertEquals(3500, c.getInt(1))
            }
            c.moveToFirst()
            assertEquals("Buy stamps", c.getString(0))
        }
    }

    @Test
    fun theColumnHasAThreeAndAHalfSecondDefaultForNewRows() {
        val db = schema5()
        AppDb.MIGRATION_5_6.migrate(db)
        db.execSQL("INSERT INTO tasks (title, reminder) VALUES ('Water plants', 'normal')")
        db.query("SELECT reminderRingMs FROM tasks WHERE title = 'Water plants'").use { c ->
            c.moveToFirst()
            assertEquals(DEFAULT_RING_MS, c.getInt(0))
        }
    }

    @Test
    fun aTaskCanKeepItsOwnRing() = runBlocking {
        val open = AppDb.inMemory(context)
        db = open
        val id = open.tasks().insertTask(TaskRow(title = "Stand-up", reminderRingMs = 20_000))
        assertEquals(20_000, open.tasks().task(id)?.reminderRingMs)
    }

    @Test
    fun aNewTaskStartsAtThreeAndAHalfSeconds() = runBlocking {
        val open = AppDb.inMemory(context)
        db = open
        val id = open.tasks().insertTask(TaskRow(title = "Renew licence"))
        assertEquals(DEFAULT_RING_MS, open.tasks().task(id)?.reminderRingMs)
    }

    @Test
    fun theRuleCarriesTheTasksRingAndClampsIt() {
        assertEquals(3_500, ReminderEscalation.rule(ReminderEscalation.INSISTENT).ringMs)
        assertEquals(20_000, ReminderEscalation.rule(ReminderEscalation.INSISTENT, ringMs = 20_000).ringMs)
        assertEquals(1, ReminderEscalation.rule(ReminderEscalation.INSISTENT, ringMs = 0).ringMs)
        assertEquals(120_000, ReminderEscalation.rule(ReminderEscalation.INSISTENT, ringMs = 999_999).ringMs)
    }

    @Test
    fun onlyAnInsistentReminderRingsAndALongRingStopsAtTwoMinutes() {
        val insistent = ReminderEscalation.rule(ReminderEscalation.INSISTENT, ringMs = 20_000)
        assertEquals(20_000L, ReminderDnd.ringMs(insistent))
        assertEquals(0L, ReminderDnd.ringMs(ReminderEscalation.rule(ReminderEscalation.NORMAL)))
        assertEquals(ReminderDnd.RING_CAP_MS, ReminderDnd.ringMs(insistent.copy(ringMs = 999_999)))
    }
}
