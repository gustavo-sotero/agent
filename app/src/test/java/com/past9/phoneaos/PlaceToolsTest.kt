package com.past9.phoneaos

import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.agent.ToolContext as Ctx
import com.past9.phoneaos.places.GeofenceAddTool
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.places.GeofenceListTool
import com.past9.phoneaos.places.GeofenceRemoveTool
import com.past9.phoneaos.places.GeofenceUpdateTool
import com.past9.phoneaos.places.PlaceListTool
import com.past9.phoneaos.places.PlaceRemoveTool
import com.past9.phoneaos.places.PlaceUpdateTool
import com.past9.phoneaos.tools.PhoneLocation
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        assertTrue(listed.contains("\"place_id\":" + placeId))
        GeofenceRemoveTool(ctx, db.places()).run(JSONObject().put("id", id), toolCtx)
        assertEquals(0, db.places().triggers().size)
    }

    private fun ctxAnswer(answer: String?, asked: MutableList<String>? = null) = object : ToolContext {
        override val agentLabel = "test"
        override suspend fun activity(text: String, meta: JSONObject) = 1L
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asked?.add(question); return answer }
        override suspend fun notify(title: String, body: String) {}
    }

    private fun fix(lat: Double = 38.8, lng: Double = -9.2) = PhoneLocation.Fix(lat, lng, 10f, 1000L, 0L, "gps")

    @Test fun placeUpdateChangesFieldsClampsRadiusAndSyncs() = runBlocking {
        val id = place()
        var syncs = 0
        val tool = PlaceUpdateTool(ctx, db.places(), locate = { fix() }, addressOf = { _, _ -> "Street 1" }, sync = { syncs++ })
        assertEquals("Updated place Home (#$id).",
            tool.run(JSONObject().put("place_id", id).put("name", "Home").put("radius_m", 9999).put("kind", "work"), toolCtx))
        val p = db.places().place(id)!!
        assertEquals("Home", p.name)
        assertEquals(500, p.radiusM)
        assertEquals("work", p.kind)
        assertEquals(1, syncs)

        val noChange = JSONObject(tool.run(JSONObject().put("place_id", id).put("name", "Home"), toolCtx))
        assertTrue(noChange.has("error"))

        assertEquals("Updated place Home (#$id).",
            tool.run(JSONObject().put("place_id", id).put("radius_m", -50), toolCtx))
        assertEquals(100, db.places().place(id)!!.radiusM)
        assertEquals(2, syncs)
    }

    @Test fun placeUpdateMovesOnlyFromCurrentLocation() = runBlocking {
        val id = place()
        var syncs = 0
        val tool = PlaceUpdateTool(ctx, db.places(), locate = { fix(1.0, 2.0) }, addressOf = { _, _ -> "New address" }, sync = { syncs++ })
        val rejected = JSONObject(tool.run(JSONObject().put("place_id", id).put("lat", 1.0), toolCtx))
        assertEquals("Coordinates can only come from the current location. Use use_current_location to move the place.", rejected.getString("error"))
        val rejectedLng = JSONObject(tool.run(JSONObject().put("place_id", id).put("lng", 1.0), toolCtx))
        assertEquals("Coordinates can only come from the current location. Use use_current_location to move the place.", rejectedLng.getString("error"))
        val rejectedAddress = JSONObject(tool.run(JSONObject().put("place_id", id).put("address", "Somewhere"), toolCtx))
        assertEquals("Coordinates can only come from the current location. Use use_current_location to move the place.", rejectedAddress.getString("error"))
        assertEquals("Casa", db.places().place(id)!!.name)
        assertEquals(38.7, db.places().place(id)!!.lat, 0.0001)
        assertEquals(0, syncs)

        assertEquals("Updated place Casa (#$id).",
            tool.run(JSONObject().put("place_id", id).put("use_current_location", true), toolCtx))
        val moved = db.places().place(id)!!
        assertEquals(1.0, moved.lat, 0.0001)
        assertEquals(2.0, moved.lng, 0.0001)
        assertEquals("New address", moved.address)
        assertEquals(1, syncs)

        val noLocation = PlaceUpdateTool(ctx, db.places(), locate = { null }, addressOf = { _, _ -> "" }, sync = {})
        assertTrue(JSONObject(noLocation.run(JSONObject().put("place_id", id).put("use_current_location", true), toolCtx)).getString("error").contains("No position"))
    }

    @Test fun placeUpdateValidatesNameAndExcludesSelfAtTheCap() = runBlocking {
        repeat(50) { place("P$it") }
        val target = db.places().places().first()
        val tool = PlaceUpdateTool(ctx, db.places(), locate = { null }, addressOf = { _, _ -> "" }, sync = {})
        assertEquals("Updated place Renewed (#${target.id}).", tool.run(JSONObject().put("place_id", target.id).put("name", "Renewed"), toolCtx))
        assertTrue(JSONObject(tool.run(JSONObject().put("place_id", target.id).put("name", " "), toolCtx)).getString("error").contains("name is required"))

        // Caps: the row being edited is excluded, a new row is still refused.
        assertEquals("50 places at most", GeofencePlan.validationError("New", 0.0, 0.0, 150, 50, 0, editing = false))
        assertNull(GeofencePlan.validationError("Renewed", 0.0, 0.0, 150, 50, 100, editing = true))
        assertEquals("100 triggers at most", GeofencePlan.triggerError("enter", "remind", "Olá", 30, 100, editing = false))
        assertNull(GeofencePlan.triggerError("enter", "remind", "Olá", 30, 100, editing = true))
    }

    @Test fun triggerAndPlaceEditingExcludeSelfAt100Triggers() = runBlocking {
        val ids = (0 until 50).map { place("P$it") }
        val target = ids.first()
        repeat(100) { i ->
            db.places().insertTrigger(GeofenceTriggerRow(placeId = target, event = "enter", action = "remind", text = "T$i"))
        }
        val add = GeofenceAddTool(ctx, db.places(), available = { true }, canEnable = { true })
        assertEquals("100 triggers at most", JSONObject(add.run(JSONObject().put("place_id", target).put("event", "enter").put("text", "More"), toolCtx)).getString("error"))
        assertEquals(100, db.places().triggers().size)

        val update = GeofenceUpdateTool(ctx, db.places(), available = { true }, canEnable = { true }, sync = {})
        val tid = db.places().triggers().first().id
        assertEquals("Updated trigger #$tid for P0.", update.run(JSONObject().put("trigger_id", tid).put("text", "Edited"), toolCtx))

        val placeUpdate = PlaceUpdateTool(ctx, db.places(), locate = { null }, addressOf = { _, _ -> "" }, sync = {})
        assertEquals("Updated place Renamed (#$target).", placeUpdate.run(JSONObject().put("place_id", target).put("name", "Renamed"), toolCtx))
    }

    @Test fun placeRemoveAsksFirstAndDeletesItsTriggers() = runBlocking {
        val id = place()
        db.places().insertTrigger(GeofenceTriggerRow(placeId = id, event = "enter", action = "remind", text = "Olá"))
        db.places().insertTrigger(GeofenceTriggerRow(placeId = id, event = "exit", action = "remind", text = "Tchau"))
        var syncs = 0
        val tool = PlaceRemoveTool(ctx, db.places(), sync = { syncs++ })
        val asked = mutableListOf<String>()
        assertEquals("approval_required: no interactive answer in a background run.", tool.run(JSONObject().put("place_id", id), ctxAnswer(null, asked)))
        assertEquals("policy_denied: the user declined.", tool.run(JSONObject().put("name", "Casa"), ctxAnswer("Decline")))
        assertNotNull(db.places().place(id))
        assertEquals(2, db.places().triggers().size)
        assertTrue(asked.single().contains("Delete place \"Casa\"?"))
        assertTrue(asked.single().contains("2 geofence triggers"))
        assertEquals("Deleted place Casa and 2 triggers.", tool.run(JSONObject().put("name", "casa"), ctxAnswer("Approve")))
        assertNull(db.places().place(id))
        assertEquals(0, db.places().triggers().size)
        assertEquals(1, syncs)
    }

    @Test fun geofenceUpdateChangesFieldsClearsHistoryAndValidates() = runBlocking {
        val id = place()
        val other = place("Trabalho")
        val tid = db.places().insertTrigger(GeofenceTriggerRow(placeId = id, event = "enter", action = "remind", text = "Olá",
            taskId = 7L, enabled = true, lastFiredAt = 1234L, lastTaskDay = "2026-01-01"))
        var syncs = 0
        val tool = GeofenceUpdateTool(ctx, db.places(), available = { true }, canEnable = { true }, sync = { syncs++ })

        // pure enabled toggle keeps history
        assertEquals("Updated trigger #$tid for Casa.", tool.run(JSONObject().put("trigger_id", tid).put("enabled", false), toolCtx))
        var t = db.places().trigger(tid)!!
        assertFalse(t.enabled)
        assertEquals(1234L, t.lastFiredAt)
        assertEquals("2026-01-01", t.lastTaskDay)
        assertEquals(7L, t.taskId)
        assertEquals(1, syncs)

        // content edit clears history
        assertEquals("Updated trigger #$tid for Trabalho.",
            tool.run(JSONObject().put("trigger_id", tid).put("place_id", other).put("text", "Voltei").put("cooldown_min", 99999).put("event", "exit").put("action", "task"), toolCtx))
        t = db.places().trigger(tid)!!
        assertEquals(other, t.placeId)
        assertEquals("exit", t.event)
        assertEquals("task", t.action)
        assertEquals("Voltei", t.text)
        assertEquals(1440, t.cooldownMin)
        assertEquals(0L, t.lastFiredAt)
        assertEquals("", t.lastTaskDay)
        assertNull(t.taskId)
        assertEquals(2, syncs)

        assertEquals("Updated trigger #$tid for Trabalho.",
            tool.run(JSONObject().put("trigger_id", tid).put("cooldown_min", -5), toolCtx))
        assertEquals(1, db.places().trigger(tid)!!.cooldownMin)
        assertEquals("event is enter or exit", JSONObject(tool.run(JSONObject().put("trigger_id", tid).put("event", "sideways"), toolCtx)).getString("error"))
        assertEquals("action is remind, task or wake", JSONObject(tool.run(JSONObject().put("trigger_id", tid).put("action", "explode"), toolCtx)).getString("error"))
        assertTrue(JSONObject(tool.run(JSONObject().put("trigger_id", tid).put("text", "x".repeat(201)), toolCtx)).getString("error").contains("text is 200 characters at most"))
        val blankText = JSONObject(tool.run(JSONObject().put("trigger_id", tid).put("text", " "), toolCtx))
        assertTrue(blankText.getString("error").contains("text is required"))
        val badPlace = JSONObject(tool.run(JSONObject().put("trigger_id", tid).put("place_id", 99999), toolCtx))
        assertEquals("No such place.", badPlace.getString("error"))
        assertTrue(badPlace.getJSONArray("candidates").toString().contains("\"name\":\"Trabalho\""))
        val nothing = JSONObject(tool.run(JSONObject().put("trigger_id", tid), toolCtx))
        assertTrue(nothing.has("error"))
    }
}
