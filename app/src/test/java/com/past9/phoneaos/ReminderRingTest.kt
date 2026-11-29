package com.past9.phoneaos

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.system.ChatOnScreen
import com.past9.phoneaos.triggers.ReminderDnd
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.triggers.ReminderRingService
import com.past9.phoneaos.triggers.Reminders
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The ring is bounded and leaves the phone as it found it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderRingTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private val am = ctx.getSystemService(AudioManager::class.java)

    @Before fun setUp() {
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit().clear().commit()
        ChatOnScreen.resumed = false
    }

    @After fun tearDown() { ChatOnScreen.resumed = false }

    private fun intent(id: Long) = Intent(ctx, ReminderRingService::class.java)
        .putExtra(ReminderRingService.EXTRA_TASK, id)
        .putExtra(ReminderRingService.EXTRA_ATTEMPT, 1)
        .putExtra(ReminderRingService.EXTRA_MAX, 5)

    @Test fun channelGetsBypassDndOnlyWhenAccessIsGranted() {
        // Robolectric grants no policy access: the plain channel is used and nothing claims a bypass.
        val id = Reminders.channelId(ctx, ReminderEscalation.rule(ReminderEscalation.INSISTENT))
        assertEquals("reminders_insistent_default_r2", id)
        assertNotNull(nm.getNotificationChannel(id))
        assertFalse(nm.getNotificationChannel(id)!!.canBypassDnd())
        assertNull(nm.getNotificationChannel("reminders_insistent_default_r2_dnd"))
    }

    /** The profile picks the tone: the phone's notification sound unless the reminder asked for its alarm. */
    @Test fun defaultAndSoftUseThePhoneNotificationTone() {
        val notification = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        assertEquals(notification, Reminders.soundUri(ctx, ReminderEscalation.SOUND_DEFAULT))
        assertEquals(notification, Reminders.soundUri(ctx, ReminderEscalation.SOUND_SOFT))
    }

    @Test fun alarmUsesThePhoneAlarmTone() {
        val alarm = RingtoneManager.getActualDefaultRingtoneUri(ctx, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        assertEquals(alarm, Reminders.soundUri(ctx, ReminderEscalation.SOUND_ALARM))
        // The two profiles are genuinely different tones, not one renamed.
        assertNotEquals(Reminders.soundUri(ctx, ReminderEscalation.SOUND_DEFAULT), Reminders.soundUri(ctx, ReminderEscalation.SOUND_ALARM))
    }

    @Test fun ringIsSkippedWhenTheAppIsOnScreen() {
        // The user is looking at the app: the reminder is posted, counted and armed, but it must not ring.
        ChatOnScreen.resumed = true
        val controller = Robolectric.buildService(ReminderRingService::class.java, intent(11)).create()
        val service = controller.get()
        service.onStartCommand(intent(11), 0, 0)
        assertTrue("ring skipped while the app is on screen", shadowOf(service).isStoppedBySelf)
        service.onDestroy()
    }

    /** A process killed mid-ring leaves the prefs value behind; the next sync puts the stream back. */
    @Test fun staleVolumeFromAKilledRingIsRestored() {
        val p = ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE)
        p.edit().putInt(ReminderDnd.VOLUME_KEY, 2).commit()
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        kotlinx.coroutines.runBlocking { Reminders.syncAll(ctx) }
        assertEquals(2, am.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals(-1, p.getInt(ReminderDnd.VOLUME_KEY, -1))
    }

    /** A value the user chose after the crash is theirs; the stale record is only forgotten. */
    @Test fun staleVolumeIsNotImposedOnAUserChange() {
        val p = ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE)
        p.edit().putInt(ReminderDnd.VOLUME_KEY, 1).commit()
        val user = am.getStreamMaxVolume(AudioManager.STREAM_ALARM) - 1
        am.setStreamVolume(AudioManager.STREAM_ALARM, user, 0)
        kotlinx.coroutines.runBlocking { Reminders.syncAll(ctx) }
        assertEquals(user, am.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals(-1, p.getInt(ReminderDnd.VOLUME_KEY, -1))
    }

    /**
     * A record left by a killed ring is not put back over a volume the user has set since: the ring
     * that finds the stream away from the raised maximum takes the stream's own value, so the phone
     * comes back to what the person chose, and the stale record is dropped.
     */
    @Test fun staleVolumeIsNotImposedByTheNextRing() {
        val p = ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE)
        p.edit().putInt(ReminderDnd.VOLUME_KEY, 2).commit()
        val user = am.getStreamMaxVolume(AudioManager.STREAM_ALARM) - 1
        am.setStreamVolume(AudioManager.STREAM_ALARM, user, 0)
        val ring = intent(13).putExtra(ReminderRingService.EXTRA_SOUND, ReminderEscalation.SOUND_DEFAULT)
        val controller = Robolectric.buildService(ReminderRingService::class.java, ring).create()
        controller.get().onStartCommand(ring, 0, 0)
        assertEquals("the ring raised the stream", am.getStreamMaxVolume(AudioManager.STREAM_ALARM), am.getStreamVolume(AudioManager.STREAM_ALARM))
        controller.get().onDestroy()
        assertEquals("the user's volume stands", user, am.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals("the stale record is gone", -1, p.getInt(ReminderDnd.VOLUME_KEY, -1))
    }

    /** A `soft` ring never moves the stream, so it leaves a record it did not write alone. */
    @Test fun softRingLeavesTheUsersVolumeAlone() {
        val p = ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE)
        p.edit().putInt(ReminderDnd.VOLUME_KEY, 2).commit()
        val user = am.getStreamMaxVolume(AudioManager.STREAM_ALARM) - 1
        am.setStreamVolume(AudioManager.STREAM_ALARM, user, 0)
        val ring = intent(13).putExtra(ReminderRingService.EXTRA_SOUND, ReminderEscalation.SOUND_SOFT)
        val controller = Robolectric.buildService(ReminderRingService::class.java, ring).create()
        controller.get().onStartCommand(ring, 0, 0)
        assertEquals("a soft ring does not raise the stream", user, am.getStreamVolume(AudioManager.STREAM_ALARM))
        controller.get().onDestroy()
        assertEquals("the user's volume stands", user, am.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals("the stale record is gone", -1, p.getInt(ReminderDnd.VOLUME_KEY, -1))
    }

    /**
     * A locked phone's full-screen launch is not the user answering, so it must not cut the ring: the
     * notification's full-screen intent carries a mark, the activity reads it, and the mark keeps that
     * one launch from stopping the sound. No test in this suite starts an Activity, so the wiring that
     * carries the mark is checked where it lives.
     */
    @Test fun fullScreenLaunchIsMarkedSoItDoesNotSilenceTheRing() {
        val reminders = java.io.File("src/main/java/com/past9/phoneaos/triggers/Reminders.kt").readText()
        val main = java.io.File("src/main/java/com/past9/phoneaos/MainActivity.kt").readText()
        assertTrue("the full-screen intent carries the mark", reminders.contains("putExtra(MainActivity.EXTRA_FSI, true)"))
        assertTrue("the activity reads the mark as it handles the intent", main.contains("fsiLaunch = i.getBooleanExtra(EXTRA_FSI, false)"))
        assertTrue("that launch leaves the ring running", main.contains("if (!fsiLaunch) com.past9.phoneaos.triggers.ReminderRingService.stop(this)"))
        assertTrue("the mark never survives the pause", Regex("onPause\\(\\)[\\s\\S]{0,400}fsiLaunch = false").containsMatchIn(main))
    }

    @Test fun ringServiceStopsAtTheEndOfTheRing() {
        val controller = Robolectric.buildService(ReminderRingService::class.java, intent(7)).create()
        val service = controller.get()
        service.onStartCommand(intent(7), 0, 0)
        val looper = shadowOf(android.os.Looper.getMainLooper())
        // The foreground entry succeeded, so from here only the ring length can stop it.
        looper.idleFor(ReminderDnd.RING_MS - 1_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        org.junit.Assert.assertFalse("still ringing before the ring length", shadowOf(service).isStoppedBySelf)
        looper.idleFor(2_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        org.junit.Assert.assertTrue("stopped by its own timer", shadowOf(service).isStoppedBySelf)
        service.onDestroy()
    }

    @Test fun ringServiceRestoresVolumeAndFilterOnStop() {
        am.setStreamVolume(AudioManager.STREAM_ALARM, 4, 0)
        ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).edit()
            .putInt(ReminderDnd.PREV_FILTER, NotificationManager.INTERRUPTION_FILTER_ALL).commit()
        runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) }
        val controller = Robolectric.buildService(ReminderRingService::class.java, intent(9)).create()
        val service = controller.get()
        service.onStartCommand(intent(9), 0, 0)
        service.onDestroy()
        assertEquals(4, am.getStreamVolume(AudioManager.STREAM_ALARM))
        assertEquals(-1, ctx.getSharedPreferences("reminders", Context.MODE_PRIVATE).getInt(ReminderDnd.PREV_FILTER, -1))
        // The lift is undone with the ring: the phone is back on the filter it had before.
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, nm.currentInterruptionFilter)
    }
}
