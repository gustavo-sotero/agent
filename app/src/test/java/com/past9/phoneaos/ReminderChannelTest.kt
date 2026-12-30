package com.past9.phoneaos

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.Reminders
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

/** Channel identity is immutable, so each intensity and sound pair gets its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderChannelTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val nm = ctx.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun show(id: Long, intensity: String) {
        Reminders.show(ctx, id, "Pills", "Take them", ReminderEscalation.rule(intensity), 1, ReminderEscalation.rule(intensity).maxTries)
    }

    @Test fun eachIntensityHasItsOwnChannel() {
        show(1, ReminderEscalation.GENTLE)
        show(2, ReminderEscalation.NORMAL)
        show(3, ReminderEscalation.INSISTENT)
        assertNotNull("gentle=${nm.notificationChannels.map { it.id }} all=${shadowOf(nm).allNotifications.map { it.channelId }}", nm.getNotificationChannel("reminders_gentle_soft"))
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, nm.getNotificationChannel("reminders_gentle_soft")!!.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, nm.getNotificationChannel("reminders_normal_default")!!.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, nm.getNotificationChannel("reminders_insistent_default_r2")!!.importance)
    }

    @Test fun existingChannelImportanceIsNeverChanged() {
        nm.createNotificationChannel(android.app.NotificationChannel("reminders_normal_default", "old", NotificationManager.IMPORTANCE_MIN))
        show(1, ReminderEscalation.NORMAL)
        assertEquals(NotificationManager.IMPORTANCE_MIN, nm.getNotificationChannel("reminders_normal_default")!!.importance)
    }

    @Test fun legacyChannelIsNotWritten() {
        show(1, ReminderEscalation.NORMAL)
        assertNull(nm.getNotificationChannel(Reminders.CHANNEL))
    }

    @Test fun insistentPostsHeadsUpOnSdk34WithoutFullScreenPermission() {
        // Robolectric grants no full-screen app op on sdk 34: the reminder must still be posted.
        show(1, ReminderEscalation.INSISTENT)
        val posted = shadowOf(nm).allNotifications.single { it.channelId == "reminders_insistent_default_r2" }
        assertNotNull(posted)
        assertNull(posted.fullScreenIntent)
    }

    @Test fun insistentUsesThePlainChannelWithoutPolicyAccess() {
        assertFalse(nm.isNotificationPolicyAccessGranted)
        show(1, ReminderEscalation.INSISTENT)
        assertNotNull(nm.getNotificationChannel("reminders_insistent_default_r2"))
        assertNull(nm.getNotificationChannel("reminders_insistent_default_r2_dnd"))
    }

    /** Two sources of the same alarm sound overlapped; the ring service is now the only one. */
    @Test fun insistentChannelHasNoSoundSoOnlyTheRingPlays() {
        show(1, ReminderEscalation.INSISTENT)
        assertNull(nm.getNotificationChannel("reminders_insistent_default_r2")!!.sound)
        show(2, ReminderEscalation.NORMAL)
        assertNotNull("a normal reminder still relies on the channel sound", nm.getNotificationChannel("reminders_normal_default")!!.sound)
    }

    /** While it rings, Stop is the first action, so it is reachable in the collapsed shade. */
    @Test fun ringingNotificationOffersStopFirstAndDoesNotAlertAgain() {
        val rule = ReminderEscalation.rule(ReminderEscalation.INSISTENT)
        val n = Reminders.buildNotification(ctx, 7, "Pills", "Take them", rule, 1, rule.maxTries, ringing = true)
        assertEquals(3, n.actions.size)
        assertEquals(ctx.getString(R.string.action_stop), n.actions.first().title.toString())
        assertTrue(n.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }
}
