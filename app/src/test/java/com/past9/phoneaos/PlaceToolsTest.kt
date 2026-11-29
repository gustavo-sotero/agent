package com.past9.phoneaos

import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.GeofenceAddTool
import com.past9.phoneaos.places.GeofenceListTool
import com.past9.phoneaos.places.GeofenceRemoveTool
import com.past9.phoneaos.places.PlaceListTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import androidx.test.core.app.ApplicationProvider
import android.content.Context

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaceToolsTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val db = App.graph(ctx).db

    private val toolCtx = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private suspend fun clear() {
        db.places().triggers().forEach { db.places().deleteTrigger(it.id) }
        db.places().places().forEach { db.places().delete(it.id) }
    }

    private suspend fun place(name: String = "Casa") =
        db.places().insert(PlaceRow(name = name, lat = 38.7, lng = -9.1, createdAt = 1))

    @Before fun setUp() = runBlocking { clear() }

    @After fun tearDown() = runBlocking { clear() }

    @Test fun withoutPlayServicesNothingIsRegistered() = runBlocking {
        val placeId = place()
        val tool = GeofenceAddTool(ctx, db.places(), available = { false }, canEnable = { true })
        val out = tool.run(JSONObject().put("place_id", placeId).put("event", "enter").put("text", "café"), toolCtx)
        assertTrue(out.contains("does not support"))
        assertEquals(0, db.places().triggers().size)
    }

    @Test fun withoutBackgroundLocationItRefuses() = runBlocking {
        val placeId = place()
        val tool = GeofenceAddTool(ctx, db.places(), available = { true }, canEnable = { false })
        val out = tool.run(JSONObject().put("place_id", placeId).put("event", "enter").put("text", "café"), toolCtx)
        assertTrue(out.contains("not allowed all the time"))
        assertEquals(0, db.places().triggers().size)
    }

    @Test fun anAllowedTriggerIsStored() = runBlocking {
        val placeId = place()
        val tool = GeofenceAddTool(ctx, db.places(), available = { true }, canEnable = { true })
        val out = tool.run(JSONObject().put("place_id", placeId).put("event", "exit").put("text", "Fechar a porta"), toolCtx)
        assertTrue(out.contains("\"event\":\"exit\""))
        assertEquals(1, db.places().triggers().size)
    }

    @Test fun listsAreCappedAndCoordinateFree() = runBlocking {
        repeat(60) { place("Casa $it") }
        val out = PlaceListTool(db.places()).run(JSONObject(), toolCtx)
        assertEquals(50, JSONObject(out).getJSONArray("places").length())
        assertFalse(out.contains("\"lat\""))
        assertFalse(out.contains("\"lng\""))
    }

    @Test fun removeDeletesTheTrigger() = runBlocking {
        val placeId = place()
        val id = db.places().insertTrigger(GeofenceTriggerRow(placeId = placeId, event = "enter", action = "remind", text = "Olá"))
        val listed = GeofenceListTool(db.places()).run(JSONObject(), toolCtx)
        assertTrue(listed.contains("Olá"))
        GeofenceRemoveTool(ctx, db.places()).run(JSONObject().put("id", id), toolCtx)
        assertEquals(0, db.places().triggers().size)
    }
}
