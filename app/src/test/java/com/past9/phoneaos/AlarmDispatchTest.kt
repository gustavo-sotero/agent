package com.past9.phoneaos

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.remote.DeviceTools
import com.past9.phoneaos.system.ExactAlarms
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** The backlog's four alarm kinds must land in AlarmReceiver, and every lent name must keep a group. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmDispatchTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun habitActionReachesItsReceiver() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        ExactAlarms.set(ctx, ExactAlarms.ACTION_HABIT, 7L, 1_000_000L)
        val armed = shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertEquals(1, armed.count { it.operation != null && it.triggerAtMs == 1_000_000L })
    }

    @Test fun everyAlarmActionReachesItsReceiver() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        // The four kinds from before the backlog and the four it added: every one must arm an alarm whose
        // intent names AlarmReceiver and carries the action, or the broadcast would be silently dropped.
        // (What each branch does once it runs is covered by its own fire test.)
        val actions = listOf(
            ExactAlarms.ACTION_ROUTINE, ExactAlarms.ACTION_PERSON, ExactAlarms.ACTION_REMINDER, ExactAlarms.ACTION_WAKE,
            ExactAlarms.ACTION_HABIT, ExactAlarms.ACTION_FOCUS, ExactAlarms.ACTION_PLACE, ExactAlarms.ACTION_INBOX,
        )
        for ((index, action) in actions.withIndex()) {
            val at = 2_000_000L + index
            ExactAlarms.set(ctx, action, 900L + index, at)
            val armed = shadowOf(ctx.getSystemService(AlarmManager::class.java)).scheduledAlarms.filter { it.triggerAtMs == at }
            assertEquals(action, 1, armed.size)
            val intent = shadowOf(armed.single().operation).savedIntent
            assertEquals(action, intent.action)
            assertEquals(android.content.ComponentName(ctx, com.past9.phoneaos.system.AlarmReceiver::class.java), intent.component)
            assertEquals(900L + index, intent.getLongExtra("id", -1L))
        }
    }

    @Test fun everyLentToolHasAGroup() {
        assertEquals(emptyList<String>(), DeviceTools.LENT.filter { DeviceTools.groupOf(it) == null })
        // The new place_ names must not steal the existing lent tool's group.
        assertEquals("browser", DeviceTools.groupOf("place_whatsapp_call"))
    }

    @Test fun backlogNamesKeepTheirGroups() {
        assertEquals("phone", DeviceTools.groupOf("habit_list"))
        assertEquals("location", DeviceTools.groupOf("place_add"))
        assertEquals("location", DeviceTools.groupOf("place_list"))
        assertEquals("location", DeviceTools.groupOf("geofence_add"))
        assertEquals("notifications", DeviceTools.groupOf("inbox_list"))
    }
}
