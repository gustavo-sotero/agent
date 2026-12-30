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
import java.time.Instant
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
        // Most tests fire at the wall clock; keep the default quiet window out of their way and spell it
        // out only in the tests about quiet hours.
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        App.graph(ctx).settings.setExtraNow("quiet_mode", null)
        runBlocking { clear() }
    }

    @After fun tearDown() = runBlocking {
        clear()
        App.graph(ctx).settings.setExtraNow("quiet_hours", null)
        App.graph(ctx).settings.setExtraNow("quiet_mode", null)
    }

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
        urgent: Boolean = false,
    ): Long = db.habits().insert(
        HabitRow(
            title = "Stretch",
            frequency = frequency,
            daysOfWeek = days,
            perWeek = perWeek,
            preferredTime = preferred,
            reminderIntensity = intensity,
            urgent = urgent,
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

    @Test fun anIgnoredReminderStillRingsTomorrow() = runBlocking {
        val id = habit(preferred = "08:00")
        val today8 = LocalDate.now(zone).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        HabitReminders.fire(ctx, id, today8)
        // Nobody tapped: the chain must continue on the next applicable day instead of ending today.
        val tomorrow = LocalDate.now(zone).plusDays(1).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue("alarms=${shadowOf(am).scheduledAlarms.map { it.triggerAtTime }} today8=$today8 tomorrow=$tomorrow now=${System.currentTimeMillis()}",
            alarms(id).any { it.triggerAtTime == tomorrow })
    }

    @Test fun aTapAfterMidnightStaysOnTheRemindersDay() = runBlocking {
        val id = habit()
        val yesterday = LocalDate.now(zone).minusDays(1)
        HabitReminders.ack(ctx, id, "done", date = yesterday.toString())
        val marks = db.habits().checkinsSince("0000-01-01").filter { it.habitId == id }
        assertEquals(listOf(yesterday.toString()), marks.map { it.date })
        assertTrue(alarms(id).isNotEmpty())
    }

    @Test fun insistentHasItsOwnChannelWithSound() = runBlocking {
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
        val id = habit(intensity = "insistent")
        HabitReminders.fire(ctx, id, System.currentTimeMillis())
        val channel = nm.getNotificationChannel("habits_insistent_default")
        assertNotNull(channel)
        assertTrue(channel!!.id.startsWith("habits_insistent_"))
        assertNotNull(channel.sound)
    }

    /** B2: target > 1 counts against the target and names the unit; target <= 1 uses the simple due card copy. */
    @Test fun theBodyCountsAgainstTheTargetAndNamesTheUnit() = runBlocking {
        nm.cancelAll()
        val water = db.habits().insert(HabitRow(title = "Água", frequency = "daily", preferredTime = "08:00",
            windowEnd = "22:00", everyMin = 120, dailyTarget = 8, unit = "copos", createdAt = 1))
        val pages = db.habits().insert(HabitRow(title = "Ler", frequency = "daily", preferredTime = "08:00",
            dailyTarget = 1, unit = "páginas", createdAt = 2))
        HabitReminders.fire(ctx, water, todayAt(8))
        HabitReminders.fire(ctx, pages, todayAt(8))
        val waterText = habitNote(water)!!.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
        val pagesText = habitNote(pages)!!.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString()
        assertTrue(waterText, waterText.contains("0 of 8") && waterText.contains("copos") && waterText.contains("gua"))
        assertTrue(pagesText, pagesText.contains("Ler") && !pagesText.contains("0 of 1"))
    }

    private fun habitNote(id: Long) = shadowOf(nm).allNotifications.filter {
        it.extras.getString("card_key")?.startsWith("habit:$id:") == true
    }.maxByOrNull { it.extras.getString("card_key").orEmpty() }

    private fun todayAt(hour: Int, minute: Int = 0): Long =
        LocalDate.now(zone).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    /** B2: every slot of the window is its own alert, and the alert carries the day's progress. */
    @Test fun aWindowPostsAtEachSlotWithProgress() = runBlocking {
        nm.cancelAll()
        val id = db.habits().insert(HabitRow(title = "Água", frequency = "daily", preferredTime = "08:00",
            windowEnd = "22:00", everyMin = 120, dailyTarget = 8, unit = "copos", createdAt = 1))
        HabitReminders.fire(ctx, id, todayAt(8))
        val first = habitNote(id)
        assertNotNull(first)
        assertTrue(first!!.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("0 of 8"))
        HabitReminders.ack(ctx, id, "partial", LocalDate.now(zone).toString(), delta = 1)
        HabitReminders.fire(ctx, id, todayAt(10))
        val second = habitNote(id)
        assertNotNull(second)
        assertTrue(second!!.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("1 of 8"))
    }

    /** B2: a day whose target is already met posts nothing, even when its next slot fires. */
    @Test fun aReachedDayPostsNothing() = runBlocking {
        val id = habit(preferred = "08:00")
        val day = LocalDate.now(zone)
        db.habits().upsertCheckin(com.past9.phoneaos.data.HabitCheckinRow(habitId = id, date = day.toString(),
            state = "done", count = 1, at = 1))
        nm.cancelAll()
        HabitReminders.fire(ctx, id, todayAt(10))
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
    }

    /** B2: two ignored slots stretch the gap; one answer puts the cadence back. */
    @Test fun ignoredSlotsDoubleTheGapAndAnAnswerResetsIt() = runBlocking {
        val id = db.habits().insert(HabitRow(title = "Água", frequency = "daily", preferredTime = "08:00",
            windowEnd = "22:00", everyMin = 120, dailyTarget = 8, createdAt = 1))
        HabitReminders.fire(ctx, id, todayAt(8))
        HabitReminders.fire(ctx, id, todayAt(10))
        HabitReminders.fire(ctx, id, todayAt(12))
        // Two in a row unanswered: after 12, skip 14 and ring at 16.
        assertTrue(alarms(id).map { it.triggerAtTime }.toString(), alarms(id).any { it.triggerAtTime == todayAt(16) })
        HabitReminders.ack(ctx, id, "partial", LocalDate.now(zone).toString(), delta = 1)
        val row = db.habits().habit(id)!!
        val expected = com.past9.phoneaos.habits.HabitSchedule.nextSlot(
            row, java.time.ZonedDateTime.now(zone), LocalDate.now(zone),
            com.past9.phoneaos.habits.HabitMark("partial", 1), com.past9.phoneaos.triggers.QuietState(),
        )!!.toInstant().toEpochMilli()
        assertTrue(alarms(id).any { it.triggerAtTime == expected })
    }

    /** B2: snooze is one exact instant, not the next grid slot. */
    @Test fun snoozeArmsTheInstantItPromises() = runBlocking {
        val id = habit(preferred = "08:00")
        HabitReminders.snooze(ctx, id, minutes = 30)
        val armed = alarms(id).single().triggerAtTime
        val expected = System.currentTimeMillis() + 30 * 60_000L
        assertTrue(kotlin.math.abs(armed - expected) < 5_000L)
    }

    /** B2: "Silence today" leaves no alarm for the rest of the day. */
    @Test fun silenceTodayClearsTheRestOfTheDay() = runBlocking {
        val id = habit(preferred = "08:00")
        HabitReminders.syncAll(ctx, force = true)
        HabitReminders.silence(ctx, id)
        assertTrue(alarms(id).isEmpty())
        HabitReminders.syncAll(ctx, force = true)
        // Re-arming after a silence skips today and points at tomorrow.
        val tomorrow = LocalDate.now(zone).plusDays(1).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue(alarms(id).any { it.triggerAtTime == tomorrow })
    }

    /** The urgent promise: an insistent habit under Do Not Disturb gets the twin channel that pierces it. */
    @Test fun anUrgentInsistentHabitBypassesDndWhenPolicyAccessIsGranted() = runBlocking {
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
        val id = habit(intensity = "insistent", urgent = true)
        HabitReminders.fire(ctx, id, System.currentTimeMillis())
        val channel = nm.getNotificationChannel("habits_insistent_default_dnd")
        assertNotNull(channel)
        assertTrue(channel!!.canBypassDnd())
    }

    /** Without the policy grant the system would ignore the flag, so the plain channel stays the honest answer. */
    @Test fun anUrgentHabitWithoutPolicyAccessKeepsThePlainChannel() = runBlocking {
        val id = habit(intensity = "insistent", urgent = true)
        HabitReminders.fire(ctx, id, System.currentTimeMillis())
        assertNull(nm.getNotificationChannel("habits_insistent_default_dnd"))
        val plain = nm.getNotificationChannel("habits_insistent_default")
        assertNotNull(plain)
        assertFalse(plain!!.canBypassDnd())
    }

    /** Urgency is a promise only the insistent profile can keep; a normal habit honors quiet hours. */
    @Test fun urgencyNeverEscapesANonInsistentHabit() = runBlocking {
        shadowOf(nm).setNotificationPolicyAccessGranted(true)
        val id = habit(intensity = "normal", urgent = true)
        HabitReminders.fire(ctx, id, System.currentTimeMillis())
        assertNull(nm.getNotificationChannel("habits_insistent_default_dnd"))
    }

    /**
     * D3: a single-slot habit keeps one notification id, so the quiet-update flag must be per day. The first post of
     * a day alerts, a later post the same day updates quietly, and the next day alerts again.
     */
    @Test fun aSingleSlotHabitAlertsAgainTheNextDay() = runBlocking {
        val id = habit(preferred = "08:00")
        fun onlyAlertOnce(): Boolean =
            habitNote(id)!!.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0

        HabitReminders.fire(ctx, id, todayAt(8))
        assertFalse("the day's first post must alert", onlyAlertOnce())
        HabitReminders.fire(ctx, id, todayAt(8))
        assertTrue("a later post the same day updates quietly", onlyAlertOnce())

        val tomorrow = LocalDate.now(zone).plusDays(1).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        HabitReminders.fire(ctx, id, tomorrow)
        assertFalse("the next day must alert again", onlyAlertOnce())
    }

    /**
     * D7: once a times-per-week habit has met its quota, the rest of the week stays quiet and the next reminder is
     * the first slot of the following week.
     */
    @Test fun aTimesPerWeekHabitStopsAfterItsQuotaAndResumesNextWeek() = runBlocking {
        val id = habit(frequency = "times_per_week", perWeek = 1, preferred = "08:00")
        val today = LocalDate.now(zone)
        HabitReminders.ack(ctx, id, "done", today.toString())
        nm.cancelAll()
        HabitReminders.fire(ctx, id, todayAt(10))
        assertTrue("no reminder once the week's quota is met", shadowOf(nm).allNotifications.isEmpty())
        val nextMonday = today.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY))
        assertTrue(
            alarms(id).map { it.triggerAtTime }.toString(),
            alarms(id).any { it.triggerAtTime == nextMonday.atTime(8, 0).atZone(zone).toInstant().toEpochMilli() },
        )
    }

    /** A reminder inside quiet hours is armed only when the habit promised to break through them. */
    @Test fun anUrgentHabitArmsTheQuietSlotOthersSkip() = runBlocking {
        // Spelled out rather than inherited: the point of the test is this window, not the default one.
        App.graph(ctx).settings.setExtraNow("quiet_hours", "23:00-07:00")
        val urgent = habit(intensity = "insistent", preferred = "06:00", urgent = true)
        val plain = habit(intensity = "insistent", preferred = "06:00")
        HabitReminders.syncAll(ctx, force = true)
        val at = alarms(urgent).single().triggerAtTime
        assertEquals(6, Instant.ofEpochMilli(at).atZone(zone).hour)
        assertEquals(0, alarms(plain).size)
    }

    /** "Silence everything" also holds back the urgent habit whose 06:00 slot would otherwise be armed. */
    @Test fun inSilenceEverythingModeAnUrgentHabitDoesNotArmTheQuietSlot() = runBlocking {
        App.graph(ctx).settings.setExtraNow("quiet_hours", "23:00-07:00")
        App.graph(ctx).settings.setExtraNow("quiet_mode", "all")
        val id = habit(intensity = "insistent", preferred = "06:00", urgent = true)
        HabitReminders.syncAll(ctx, force = true)
        assertEquals(0, alarms(id).size)
    }

    /** A stale alarm armed before the mode changed must not post inside the window in ALL mode; it points at the next loud slot. */
    @Test fun inSilenceEverythingModeAStaleUrgentFireInsideQuietIsDroppedAndArmsTheNextLoudSlot() = runBlocking {
        App.graph(ctx).settings.setExtraNow("quiet_hours", "23:00-07:00")
        App.graph(ctx).settings.setExtraNow("quiet_mode", "all")
        val id = db.habits().insert(HabitRow(title = "Stretch", frequency = "daily", preferredTime = "06:00",
            windowEnd = "08:00", everyMin = 60, reminderIntensity = "insistent", urgent = true, createdAt = 1))
        HabitReminders.fire(ctx, id, todayAt(6))
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
        assertTrue(alarms(id).map { Instant.ofEpochMilli(it.triggerAtTime).atZone(zone).toString() }.toString(),
            alarms(id).any { it.triggerAtTime == todayAt(7) })
    }

    /** Outside the window an urgent insistent habit still posts an alarm in ALL mode. */
    @Test fun inSilenceEverythingModeAnUrgentHabitPostsAsAnAlarmOutsideTheWindow() = runBlocking {
        // Pick a one-hour quiet window that excludes both the wall-clock hour and 08:00 so the gate (which
        // evaluates quiet against the current wall time) always allows this test's 08:00 urgent post.
        val nowHour = java.time.LocalTime.now(zone).hour
        val h = (0..20).first { it != nowHour && it + 1 != nowHour && (it + 1 < 8 || it > 8) }
        App.graph(ctx).settings.setExtraNow("quiet_hours", String.format(java.util.Locale.ROOT, "%02d:00-%02d:00", h, h + 1))
        App.graph(ctx).settings.setExtraNow("quiet_mode", "all")
        val id = habit(intensity = "insistent", preferred = "08:00", urgent = true)
        HabitReminders.fire(ctx, id, todayAt(8))
        val posted = habitNote(id)
        assertNotNull(posted)
        assertEquals(androidx.core.app.NotificationCompat.CATEGORY_ALARM, posted!!.category)
        assertEquals(androidx.core.app.NotificationCompat.PRIORITY_HIGH, posted.priority)
    }
}
