package com.past9.phoneaos.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.R
import com.past9.phoneaos.system.Channels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** B7: obsolete legacy channels go, catalog/active/posted channels stay, cleanup is idempotent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChannelCleanupTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val nm get() = ctx.getSystemService(NotificationManager::class.java)

    @Test fun removesLegacyChannelsKeepsCatalogActiveAndPosted() {
        Channels.ensureAll(ctx)
        listOf("reminders", "reminders_status", "reminders_insistent_high", "habits_insistent_high").forEach {
            nm.createNotificationChannel(NotificationChannel(it, it, NotificationManager.IMPORTANCE_DEFAULT))
        }
        val active = "active_custom_channel"
        val posted = "posted_custom_channel"
        nm.createNotificationChannel(NotificationChannel(active, active, NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(posted, posted, NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(77, Notification.Builder(ctx, posted).setSmallIcon(android.R.drawable.ic_dialog_info).build())
        Channels.cleanup(ctx, setOf(active))
        assertNull(nm.getNotificationChannel("reminders"))
        assertNull(nm.getNotificationChannel("reminders_status"))
        assertNull(nm.getNotificationChannel("reminders_insistent_high"))
        assertNull(nm.getNotificationChannel("habits_insistent_high"))
        listOf("messages", "work", "focus", "inbox", "places", "morning", "people", "phoneaos_groups", active, posted).forEach {
            assertNotNull("kept $it", nm.getNotificationChannel(it))
        }
        assertEquals(0, Channels.cleanup(ctx, setOf(active)))
        nm.cancel(77)
    }

    @Test fun dynamicChannelsArePrivateAndImmutableImportance() {
        nm.createNotificationChannel(NotificationChannel("reminders_normal_soft", "old", NotificationManager.IMPORTANCE_MIN))
        val rule = com.past9.phoneaos.triggers.ReminderEscalation.rule(com.past9.phoneaos.triggers.ReminderEscalation.NORMAL, com.past9.phoneaos.triggers.ReminderEscalation.SOUND_SOFT)
        val id = com.past9.phoneaos.triggers.Reminders.channelId(ctx, rule)
        assertEquals("reminders_normal_soft", id)
        assertEquals(NotificationManager.IMPORTANCE_MIN, nm.getNotificationChannel(id)!!.importance)
        val fresh = com.past9.phoneaos.triggers.Reminders.channelId(ctx, com.past9.phoneaos.triggers.ReminderEscalation.rule(com.past9.phoneaos.triggers.ReminderEscalation.GENTLE))
        assertEquals(Notification.VISIBILITY_PRIVATE, nm.getNotificationChannel(fresh)!!.lockscreenVisibility)
    }
}
