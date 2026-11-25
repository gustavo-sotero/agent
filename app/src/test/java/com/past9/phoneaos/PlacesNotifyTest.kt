package com.past9.phoneaos

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.Geofences
import com.past9.phoneaos.system.ExactAlarms
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlacesNotifyTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = App.graph(ctx).db

    private suspend fun clear() {
        db.places().triggers().forEach { db.places().deleteTrigger(it.id) }
        db.places().places().forEach { db.places().delete(it.id) }
    }

    @Before fun setUp() = runBlocking {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        clear()
    }

    @After fun tearDown() = runBlocking { clear() }

    @Test fun laterArmsTheRepostAlarmAndDoneDoesNot() = runBlocking {
        val placeId = db.places().insert(PlaceRow(name = "Casa", lat = 38.7, lng = -9.1, createdAt = 1))
        val triggerId = db.places().insertTrigger(
            GeofenceTriggerRow(placeId = placeId, event = "enter", action = "remind", text = "Levar o guarda-chuva")
        )
        val am = ctx.getSystemService(AlarmManager::class.java)
        Geofences.done(ctx, triggerId)
        assertEquals(0, shadowOf(am).scheduledAlarms.size)
        Geofences.later(ctx, triggerId)
        assertTrue(shadowOf(am).scheduledAlarms.any { it.triggerAtTime > System.currentTimeMillis() })
    }

    @Test fun notificationIdHasItsOwnRange() {
        assertEquals(500_007, Geofences.notificationId(7))
        assertEquals(0, shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.size)
    }
}
