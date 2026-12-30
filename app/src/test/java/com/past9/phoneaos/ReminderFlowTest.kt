package com.past9.phoneaos

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.ReminderStateRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.ChatOnScreen
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** The four answers, their effect on state, and the reboot path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderFlowTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val am = ctx.getSystemService(AlarmManager::class.java)
    private val minute = 60_000L

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
        ChatOnScreen.resumed = false
    }

    @After fun tearDown() { ChatOnScreen.resumed = false }

    private fun task(reminder: String = ReminderEscalation.NORMAL, due: Long = System.currentTimeMillis() - minute, urgent: Boolean = false): Long = runBlocking {
        db.tasks().insertTask(TaskRow(title = "Pills", owner = "user", dueAt = due, reminder = reminder, urgent = urgent, createdAt = due, updatedAt = due))
    }

    private fun fired(reminder: String = ReminderEscalation.NORMAL): Pair<Long, Long> {
        val due = System.currentTimeMillis() - minute
        val id = task(reminder, due)
        runBlocking { Reminders.fire(ctx, id, due) }
        return id to due
    }

    @Test fun ackLeavesStatusTodoAndStopsAttempts() {
        val (id, _) = fired()
        assertEquals("todo", runBlocking { db.tasks().task(id) }!!.status)
        runBlocking { Reminders.ack(ctx, id) }
        assertEquals("todo", runBlocking { db.tasks().task(id) }!!.status)
        val row = runBlocking { db.reminders().state(id) }!!
        assertEquals(ReminderEscalation.ACK_ACKED, row.ack)
        assertNull(row.nextAt)
        assertEquals(0, shadowOf(am).scheduledAlarms.count { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, id, 0) })
    }

    /** Stop only ends the sound: the task stays open and the escalation stays armed. */
    @Test fun stoppingTheRingKeepsTheTaskOpenAndTheEscalationArmed() {
        val (id, _) = fired(ReminderEscalation.INSISTENT)
        runBlocking { Reminders.ringStopped(ctx, id) }
        assertEquals("todo", runBlocking { db.tasks().task(id) }!!.status)
        val row = runBlocking { db.reminders().state(id) }!!
        assertEquals(ReminderEscalation.ACK_PENDING, row.ack)
        assertNotNull(row.nextAt)
        // The shape goes back to the four answers, and the platform is told not to alert again.
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val posted = shadowOf(nm).allNotifications.filter { it.extras.getString("card_key")?.startsWith("reminder:$id:") == true }.last()
        assertEquals(3, posted.actions.size)
        assertNull("silent repost: no sound", posted.sound)
        assertNull("silent repost: no vibration", posted.vibrate)
        assertEquals("silent repost: no defaults", 0, posted.defaults)
    }

    /**
     * The app is on screen: the reminder is posted, counted and armed, but it must not ring, so the
     * notification keeps its plain dismissible shape with the four answers.
     */
    @Test fun fireWhileTheAppIsOnScreenPostsAPlainNotification() {
        ChatOnScreen.resumed = true
        val (id, _) = fired(ReminderEscalation.INSISTENT)
        assertEquals("todo", runBlocking { db.tasks().task(id) }!!.status)
        assertNotNull("the attempt is still armed", runBlocking { db.reminders().state(id) }!!.nextAt)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val posted = shadowOf(nm).allNotifications.first { it.extras.getString("card_key")?.startsWith("reminder:$id:") == true }
        assertEquals(3, posted.actions.size)
        assertEquals(ctx.getString(R.string.action_start), posted.actions[0].title.toString())
        assertFalse(posted.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)
    }

    /**
     * The in-app test button schedules a reminder while the app is on screen, and the one ring it asks
     * for must ring anyway: a test nobody hears proves nothing.
     */
    @Test fun aRingAskedForByTheTestButtonIsHeardWhileTheAppIsOnScreen() {
        ChatOnScreen.resumed = true
        val due = System.currentTimeMillis() - minute
        val id = task(ReminderEscalation.INSISTENT, due)
        Reminders.requestRing(ctx, id)
        runBlocking { Reminders.fire(ctx, id, due) }
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val posted = shadowOf(nm).allNotifications.first { it.extras.getString("card_key")?.startsWith("reminder:$id:") == true }
        assertEquals(3, posted.actions.size)
        assertEquals(ctx.getString(R.string.action_stop), posted.actions.first().title?.toString())
    }

    @Test fun startSetsDoingAndSchedulesCheckInIn25Minutes() {
        val (id, _) = fired(ReminderEscalation.INSISTENT)
        val now = System.currentTimeMillis()
        runBlocking { Reminders.start(ctx, id) }
        assertEquals("doing", runBlocking { db.tasks().task(id) }!!.status)
        val row = runBlocking { db.reminders().state(id) }!!
        assertEquals(ReminderEscalation.PHASE_CHECKIN, row.phase)
        assertEquals(ReminderEscalation.ACK_STARTED, row.ack)
        assertTrue(row.nextAt!! >= now + 24 * minute && row.nextAt!! <= now + 26 * minute)
    }

    @Test fun doneSetsDoneAndClearsState() {
        val (id, _) = fired()
        runBlocking { Reminders.finish(ctx, id) }
        assertEquals("done", runBlocking { db.tasks().task(id) }!!.status)
        assertNull(runBlocking { db.reminders().state(id) })
    }

    @Test fun laterPushesDueByOneHour() {
        val (id, _) = fired()
        val now = System.currentTimeMillis()
        runBlocking { Reminders.later(ctx, id) }
        val due = runBlocking { db.tasks().task(id) }!!.dueAt!!
        assertTrue(due >= now + 59 * minute && due <= now + 61 * minute)
        assertNull(runBlocking { db.reminders().state(id) })
    }

    @Test fun receiverIsIdempotentOnDoubleDelivery() {
        val (id, _) = fired()
        runBlocking { Reminders.ack(ctx, id) }
        val once = runBlocking { db.reminders().state(id) }!!
        runBlocking { Reminders.ack(ctx, id) }
        val twice = runBlocking { db.reminders().state(id) }!!
        assertEquals(once.ack, twice.ack)
        assertEquals(once.tries, twice.tries)
        assertEquals(once.nextAt, twice.nextAt)
        assertEquals("todo", runBlocking { db.tasks().task(id) }!!.status)
    }

    @Test fun aRebootRestoresOnePendingAttempt() {
        val due = System.currentTimeMillis() - minute
        val id = task(ReminderEscalation.NORMAL, due)
        runBlocking { db.reminders().put(ReminderStateRow(taskId = id, dueAt = due, tries = 1, nextAt = System.currentTimeMillis() + 10 * minute, lastFiredAt = due)) }
        runBlocking { Reminders.syncAll(ctx, force = true) }
        val alarm = shadowOf(am).scheduledAlarms.filter { it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, id, 0) }
        assertEquals(1, alarm.size)
        assertNotNull(runBlocking { db.reminders().state(id) })
    }

    @Test fun silenceEverythingModeDefersAnUrgentReminderWithoutSpendingATry() {
        val now = java.time.ZonedDateTime.now()
        val start = now.minusHours(1).toLocalTime().withSecond(0).withNano(0)
        val end = now.plusHours(1).toLocalTime().withSecond(0).withNano(0)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "$start-$end")
        App.graph(ctx).settings.setExtraNow("quiet_mode", "all")
        val due = now.toInstant().toEpochMilli() - minute
        val id = task(ReminderEscalation.INSISTENT, due, urgent = true)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        nm.cancelAll()
        runBlocking { Reminders.fire(ctx, id, due) }
        val row = runBlocking { db.reminders().state(id) }!!
        assertEquals("the attempt was not shown, so no try is spent", 0, row.tries)
        val expected = com.past9.phoneaos.triggers.QuietHours(start, end).nextLoud(now).toInstant().toEpochMilli()
        assertEquals(expected, row.nextAt)
        assertEquals("nothing may be posted during the window", 0, shadowOf(nm).allNotifications.size)
    }

    @Test fun urgentInsistentStillFiresInLetUrgentThroughMode() {
        val now = java.time.ZonedDateTime.now()
        val start = now.minusHours(1).toLocalTime().withSecond(0).withNano(0)
        val end = now.plusHours(1).toLocalTime().withSecond(0).withNano(0)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "$start-$end")
        App.graph(ctx).settings.setExtraNow("quiet_mode", "urgent")
        val due = now.toInstant().toEpochMilli() - minute
        val id = task(ReminderEscalation.INSISTENT, due, urgent = true)
        runBlocking { Reminders.fire(ctx, id, due) }
        val row = runBlocking { db.reminders().state(id) }!!
        assertEquals("the attempt was shown", 1, row.tries)
    }

    @Test fun silenceEverythingDefersARoutineReminderToo() {
        val now = java.time.ZonedDateTime.now()
        val start = now.minusHours(1).toLocalTime().withSecond(0).withNano(0)
        val end = now.plusHours(1).toLocalTime().withSecond(0).withNano(0)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "$start-$end")
        App.graph(ctx).settings.setExtraNow("quiet_mode", "all")
        val triggerId = runBlocking {
            db.triggers().upsert(com.past9.phoneaos.data.TriggerRow(name = "Night routine", kind = "daily", spec = "02:00",
                prompt = "Check in", reminder = ReminderEscalation.INSISTENT, urgent = true))
        }
        val key = Reminders.routineKey(triggerId)
        val due = now.toInstant().toEpochMilli() - minute
        runBlocking { db.reminders().put(ReminderStateRow(taskId = key, dueAt = due, nextAt = due, updatedAt = due)) }
        runBlocking { Reminders.fire(ctx, key, due) }
        val row = runBlocking { db.reminders().state(key) }!!
        assertEquals(0, row.tries)
        val expected = com.past9.phoneaos.triggers.QuietHours(start, end).nextLoud(now).toInstant().toEpochMilli()
        assertEquals(expected, row.nextAt)
    }
}
