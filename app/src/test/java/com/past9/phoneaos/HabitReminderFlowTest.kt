package com.past9.phoneaos

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.triggers.HabitReminders
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.LocalDate
import java.time.ZoneId

/** The habit alarm is one per active habit, at the next applicable preferred time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HabitReminderFlowTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDb
    private lateinit var am: AlarmManager
    private lateinit var nm: NotificationManager

    private val zone: ZoneId get() = ZoneId.systemDefault()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = App.graph(ctx).db
        am = ctx.getSystemService(AlarmManager::class.java)
        nm = ctx.getSystemService(NotificationManager::class.java)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        runBlocking { clear() }
    }

    @After fun tearDown() = runBlocking { clear() }

    private suspend fun clear() {
        db.habits().all().forEach { h ->
            ExactAlarms.cancel(ctx, ExactAlarms.ACTION_HABIT, h.id)
            db.habits().checkinsSince("0000-01-01")
                .filter { it.habitId == h.id }
                .forEach { db.habits().deleteCheckin(it.habitId, it.date) }
            db.habits().archive(h.id, System.currentTimeMillis())
        }
    }

    private fun alarms(id: Long) =
        shadowOf(am).scheduledAlarms.filter {
            it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_HABIT, id, 0)
        }

    private suspend fun habit(
        intensity: String = "normal",
        frequency: String = "daily",
        days: String = "",
        perWeek: Int = 0,
        preferred: String = "08:00",
        active: Boolean = true,
    ): Long = db.habits().insert(
        HabitRow(
            title = "Stretch",
            frequency = frequency,
            daysOfWeek = days,
            perWeek = perWeek,
            preferredTime = preferred,
            reminderIntensity = intensity,
            active = active,
            createdAt = System.currentTimeMillis(),
        ),
    )

    @Test fun noneIntensityArmsNoAlarm() = runBlocking {
        val id = habit(intensity = "none")
        HabitReminders.syncAll(ctx, force = true)
        assertEquals(0, alarms(id).size)
    }

    @Test fun dailyHabitArmsTomorrowAfterDone() = runBlocking {
        val id = habit(preferred = "08:00")
        HabitReminders.ack(ctx, id, "done")
        val tomorrow = LocalDate.now(zone).plusDays(1).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue(alarms(id).any { it.triggerAtTime == tomorrow })
    }

    @Test fun weeklyHabitArmsOnlyOnItsDays() = runBlocking {
        val tomorrow = LocalDate.now(zone).plusDays(1)
        val id = habit(frequency = "weekly", days = tomorrow.dayOfWeek.value.toString())
        HabitReminders.syncAll(ctx, force = true)
        val at = tomorrow.atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue(alarms(id).any { it.triggerAtTime == at })
        // The same habit fired on a day its frequency does not predict posts nothing.
        HabitReminders.fire(ctx, id, System.currentTimeMillis())
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }

    @Test fun archivedHabitClearsItsAlarm() = runBlocking {
        val id = habit()
        HabitReminders.syncAll(ctx, force = true)
        assertTrue(alarms(id).isNotEmpty())
        db.habits().archive(id, System.currentTimeMillis())
        HabitReminders.syncAll(ctx, force = true)
        assertEquals(0, alarms(id).size)
    }

    @Test fun insistentHasItsOwnChannelWithSound() = runBlocking {
        val id = habit(intensity = "insistent")
        HabitReminders.fire(ctx, id, System.currentTimeMillis())
        val channel = nm.getNotificationChannel("habits_insistent_default")
        assertNotNull(channel)
        assertTrue(channel!!.id.startsWith("habits_insistent_"))
        assertNotNull(channel.sound)
    }
}
