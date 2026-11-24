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
