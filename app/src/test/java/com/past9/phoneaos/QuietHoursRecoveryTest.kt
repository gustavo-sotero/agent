package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.system.Rearm
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.Wakes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalTime

/**
 * The crash-recovery half of quiet hours: a save that died between its write and its rearm leaves
 * `quiet_hours_rearm_pending=1`, and the next boot/update/time-change drains it through the normal rearm path.
 * The saved hours themselves are never rewritten by that drain.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class QuietHoursRecoveryTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val settings get() = App.graph(ctx).settings

    @Before fun setUp() {
        settings.setExtraNow("quiet_hours", "off")
        settings.setExtraNow("quiet_hours_rearm_pending", null)
    }

    @Test fun aCrashInterruptedSaveIsDrainedOnTheNextStart() = runBlocking {
        settings.setExtraNow("quiet_hours", "22:00-06:00")
        settings.setExtraNow("quiet_hours_rearm_pending", "1")

        Rearm.all(ctx)

        assertNull("the restart path clears the marker", settings.extra("quiet_hours_rearm_pending"))
        assertEquals(
            QuietHours(LocalTime.of(22, 0), LocalTime.of(6, 0)),
            QuietHours.parse(settings.extra("quiet_hours")),
        )
    }

    @Test fun drainingTheMarkerLeavesTheSavedHoursAlone() = runBlocking {
        // The interrupted save already committed 21:30-05:15; draining the marker must not reparse or rewrite it.
        settings.setExtraNow("quiet_hours", "21:30-05:15")
        settings.setExtraNow("quiet_hours_rearm_pending", "1")

        Wakes.rearm(ctx)

        assertNull(settings.extra("quiet_hours_rearm_pending"))
        assertEquals("21:30-05:15", settings.extra("quiet_hours"))
    }
}
