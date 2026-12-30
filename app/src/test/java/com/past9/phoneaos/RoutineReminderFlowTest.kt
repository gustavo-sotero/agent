package com.past9.phoneaos

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.ChatOnScreen
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/**
 * The routine's reminder is the alert its run posts, and it runs through the task engine rather than beside it:
 * the attempt lives in `reminder_state` under the routine's key, it repeats, it is armed again after a reboot, and
 * an answer stops it. A routine with no reminder never enters the engine at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoutineReminderFlowTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db get() = App.graph(ctx).db
    private val am = ctx.getSystemService(AlarmManager::class.java)
    private val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val minute = 60_000L

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
        ChatOnScreen.resumed = false
    }

    @After fun tearDown() { ChatOnScreen.resumed = false }

    private fun routine(reminder: String = ReminderEscalation.NORMAL, enabled: Boolean = true): Long = runBlocking {
        db.triggers().upsert(TriggerRow(name = "Bank watch", kind = "daily", spec = "07:00", prompt = "Tell me what changed.",
            enabled = enabled, reminder = reminder))
    }

    private fun setReminder(id: Long, reminder: String) = runBlocking {
        db.triggers().get(id)?.let { db.triggers().upsert(it.copy(reminder = reminder)) }
    }

    @Test fun aRoutineWithoutAReminderNeverEntersTheEscalation() {
        val id = routine(ReminderEscalation.OFF)
        runBlocking { Reminders.alertRoutine(ctx, id, "Rate changed") }
        assertNull(runBlocking { db.reminders().state(Reminders.routineKey(id)) })
    }

    @Test fun theRunAlertEscalatesLikeATask() {
        val id = routine(ReminderEscalation.NORMAL)
        runBlocking { Reminders.alertRoutine(ctx, id, "Rate changed to 11.2%") }
        val key = Reminders.routineKey(id)
        val state = runBlocking { db.reminders().state(key) }!!
        assertEquals("Rate changed to 11.2%", state.body)
        assertEquals("no attempt has been shown yet", 0, state.tries)

        runBlocking { Reminders.fire(ctx, key, state.nextAt!!) }
        val posted = shadowOf(nm).allNotifications.filter { it.extras.getString("card_key")?.startsWith("reminder:$key:") == true }.maxByOrNull { it.extras.getString("card_key").orEmpty() }!!
        assertEquals("Bank watch", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertTrue(posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Rate changed"))
        // A routine has nothing to do or complete: only the answer that ends the escalation is offered.
        assertEquals(1, posted.actions.size)
        assertEquals(ctx.getString(R.string.action_seen), posted.actions[0].title.toString())

        val after = runBlocking { db.reminders().state(key) }!!
        assertEquals(1, after.tries)
        assertTrue("the next attempt is armed", after.nextAt!! > System.currentTimeMillis())
    }

    @Test fun answeringTheAlertStopsTheWholeEscalation() {
        val id = routine()
        runBlocking { Reminders.alertRoutine(ctx, id, "Rate changed") }
        val key = Reminders.routineKey(id)
        runBlocking { Reminders.fire(ctx, key, runBlocking { db.reminders().state(key) }!!.nextAt!!) }
        runBlocking { Reminders.ack(ctx, key) }
        val row = runBlocking { db.reminders().state(key) }!!
        assertEquals(ReminderEscalation.ACK_ACKED, row.ack)
        assertNull(row.nextAt)
        assertNull("nothing is left armed", shadowOf(am).scheduledAlarms.firstOrNull {
            it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, key, 0)
        })
    }

    @Test fun aOneOffRoutineStillAlertsAfterItTurnsItselfOff() {
        val id = runBlocking {
            db.triggers().upsert(TriggerRow(name = "One-off", kind = "at", spec = "2026-07-01T09:00", prompt = "Do it.",
                reminder = ReminderEscalation.NORMAL))
        }
        runBlocking { Reminders.alertRoutine(ctx, id, "Finished") }
        // A one-off routine disables itself once it has run; that must not cancel the alert of the run it just posted.
        runBlocking { db.triggers().get(id)?.let { db.triggers().upsert(it.copy(enabled = false)) } }
        val key = Reminders.routineKey(id)
        runBlocking { Reminders.fire(ctx, key, runBlocking { db.reminders().state(key) }!!.nextAt!!) }
        assertNotNull("the alert of a finished one-off still reaches the user",
            shadowOf(nm).allNotifications.firstOrNull { it.extras.getString("card_key")?.startsWith("reminder:$key:") == true })
    }

    @Test fun aRestartKeepsTheAttemptAndTurningTheReminderOffDropsIt() {
        val id = routine()
        runBlocking { Reminders.alertRoutine(ctx, id, "Rate changed") }
        val key = Reminders.routineKey(id)
        runBlocking { Reminders.syncAll(ctx, force = true) }
        assertTrue("a reboot re-arms the routine's own attempt", shadowOf(am).scheduledAlarms.any {
            it.operation == ExactAlarms.intent(ctx, ExactAlarms.ACTION_REMINDER, key, 0)
        })
        setReminder(id, ReminderEscalation.OFF)
        runBlocking { Reminders.syncAll(ctx, force = true) }
        assertNull("turned off, the attempt is gone", runBlocking { db.reminders().state(key) })
    }
}
