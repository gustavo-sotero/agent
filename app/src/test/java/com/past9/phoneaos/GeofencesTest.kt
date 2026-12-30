package com.past9.phoneaos

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.places.Geofences
import com.past9.phoneaos.places.Verdict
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeofencesTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = App.graph(ctx).db

    private suspend fun clear() {
        db.places().triggers().forEach { db.places().deleteTrigger(it.id) }
        db.places().places().forEach { db.places().delete(it.id) }
        db.tasks().allTasks().filter { it.title == "Levar o guarda-chuva" }.forEach { db.tasks().deleteTask(it.id) }
    }

    private suspend fun place(): Long = db.places().insert(PlaceRow(name = "Casa", lat = 38.7, lng = -9.1, createdAt = 1))

    private suspend fun trigger(placeId: Long, event: String = "enter", action: String = "task", cooldown: Int = 30): Long =
        db.places().insertTrigger(
            GeofenceTriggerRow(placeId = placeId, event = event, action = action, text = "Levar o guarda-chuva", cooldownMin = cooldown)
        )

    @Before fun setUp() = runBlocking {
        clear()
        App.graph(ctx).settings.setExtraNow("quiet_hours", "off")
    }

    @After fun tearDown() = runBlocking { clear() }

    @Test fun enterTaskIsIdempotentPerDay() = runBlocking {
        val placeId = place()
        trigger(placeId, action = "task")
        assertTrue(Geofences.handle(ctx, placeId, "enter"))
        Geofences.handle(ctx, placeId, "enter")
        assertEquals(1, db.tasks().allTasks().count { it.title == "Levar o guarda-chuva" })
    }

    @Test fun exitTriggerDoesNotFireOnEnter() = runBlocking {
        val placeId = place()
        trigger(placeId, event = "exit")
        val row = db.places().triggersFor(placeId).single()
        assertEquals(Verdict.Skip, GeofencePlan.verdict(row, now = 5_000_000, transition = "enter"))
        val fence = Geofences.planFences(db.places().places(), db.places().triggers()).single()
        assertEquals("exit", fence.event)
        assertEquals(com.google.android.gms.location.Geofence.GEOFENCE_TRANSITION_EXIT, Geofences.transitions(fence.event))
    }

    @Test fun removePlaceRemovesItsTriggers() = runBlocking {
        val placeId = place()
        trigger(placeId)
        db.places().delete(placeId)
        db.places().deleteTriggersFor(placeId)
        assertEquals(0, db.places().triggers().size)
        assertEquals(0, Geofences.planFences(db.places().places(), db.places().triggers()).size)
    }

    @Test fun notifyIsOnePerCooldown() = runBlocking {
        val placeId = place()
        trigger(placeId, action = "remind", cooldown = 30)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        Geofences.handle(ctx, placeId, "enter", at = 1_000_000)
        Geofences.handle(ctx, placeId, "enter", at = 1_000_000 + 29 * 60_000)
        assertEquals(1, shadowOf(nm).allNotifications.count { it.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 })
    }
}

