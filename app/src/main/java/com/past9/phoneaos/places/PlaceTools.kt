package com.past9.phoneaos.places

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceDao
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.tools.PhoneLocationTool
import org.json.JSONArray
import org.json.JSONObject

/** Places and their fences, from the chat. Never a coordinate in a list response. */

class PlaceAddTool(private val context: Context) : Tool {
    override val spec = ToolSpec("place_add",
        "Saves a place to be reminded about, using the phone's current position. Radius defaults to 150 m and is clamped to 100-500.",
        schema(listOf("name"), "name" to str("Home, Work, the gym"), "radius_m" to int("100 to 500, default 150"),
            "kind" to str("home, work or custom")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!Geofences.available(context)) return JSONObject().put("error", "This phone does not support geofences.").toString()
        val name = input.optString("name").trim()
        val dao = App.graph(context).db.places()
        val existing = dao.places()
        val radius = GeofencePlan.clampRadius(input.optInt("radius_m", GeofencePlan.DEFAULT_RADIUS_M))
        val fix = PhoneLocationTool(context).current()
            ?: return JSONObject().put("error", "No position yet: turn location on and try again.").toString()
        val kind = input.optString("kind").ifBlank { "custom" }.let { if (it in GeofencePlan.KINDS) it else "custom" }
        val address = PlaceStore.cappedAddress(PlaceAddress.of(context, fix.lat, fix.lng))
        val error = GeofencePlan.validationError(name, fix.lat, fix.lng, radius, existing.size, 0, address)
        if (error != null) return JSONObject().put("error", error).toString()
        val id = dao.insert(PlaceRow(name = name, lat = fix.lat, lng = fix.lng, radiusM = radius, kind = kind, address = address, createdAt = System.currentTimeMillis()))
        Geofences.syncNow(context)
        return JSONObject().put("id", id).put("name", name).put("radius_m", radius).put("kind", kind).toString()
    }
}

class PlaceListTool(private val dao: PlaceDao) : Tool {
    override val spec = ToolSpec("place_list", "Lists the saved places, capped at 50, with no coordinates.", schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val items = JSONArray()
        dao.places().take(GeofencePlan.MAX_PLACES).forEach { p ->
            items.put(JSONObject().put("id", p.id).put("name", p.name).put("radius_m", p.radiusM).put("kind", p.kind))
        }
        return JSONObject().put("places", items).toString()
    }
}

class GeofenceAddTool(
    private val context: Context,
    private val dao: PlaceDao,
    private val available: (Context) -> Boolean = Geofences::available,
    private val canEnable: (Context) -> Boolean = Geofences::canEnable,
) : Tool {
    override val spec = ToolSpec("geofence_add",
        "Adds a trigger to a saved place: entering or leaving, a reminder, a task or a wake.",
        schema(listOf("place_id", "event", "text"), "place_id" to int("from place_list"), "event" to str("enter or exit"),
            "action" to str("remind, task or wake; default remind"), "text" to str("what to say or do"),
            "cooldown_min" to int("default 30")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!available(context)) return JSONObject().put("error", "This phone does not support geofences.").toString()
        if (!canEnable(context)) return JSONObject().put("error", "Location is not allowed all the time, so geofences stay off.").toString()
        val placeId = input.optLong("place_id", -1)
        val place = dao.place(placeId) ?: return JSONObject().put("error", "No such place.").toString()
        if (dao.triggers().size >= GeofencePlan.MAX_TRIGGERS) {
            return JSONObject().put("error", "${GeofencePlan.MAX_TRIGGERS} triggers at most").toString()
        }
        val event = input.optString("event", "enter").let { if (it == "exit") "exit" else "enter" }
        val action = input.optString("action", "remind").let { if (it in GeofencePlan.ACTIONS) it else "remind" }
        val text = input.optString("text").trim()
        val cooldown = input.optInt("cooldown_min", GeofencePlan.DEFAULT_COOLDOWN_MIN)
        // The same bounds the trigger sheet enforces: text ≤200 and a 1-1440 minute cooldown.
        val error = GeofencePlan.triggerError(event, action, text, cooldown, dao.triggers().size)
        if (error != null) return JSONObject().put("error", error).toString()
        val id = dao.insertTrigger(GeofenceTriggerRow(placeId = place.id, event = event, action = action, text = text, cooldownMin = cooldown))
        Geofences.syncNow(context)
        return JSONObject().put("id", id).put("place_id", place.id).put("event", event).put("action", action).toString()
    }
}

class GeofenceListTool(private val dao: PlaceDao) : Tool {
    override val spec = ToolSpec("geofence_list", "Lists the place triggers, capped at 100, with no coordinates.", schema(emptyList()))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val names = dao.places().associate { it.id to it.name }
        val items = JSONArray()
        dao.triggers().take(GeofencePlan.MAX_TRIGGERS).forEach { t ->
            items.put(JSONObject().put("id", t.id).put("place", names[t.placeId].orEmpty()).put("event", t.event)
                .put("action", t.action).put("text", t.text).put("enabled", t.enabled).put("cooldown_min", t.cooldownMin)
                .put("last_task_day", t.lastTaskDay))
        }
        return JSONObject().put("triggers", items).toString()
    }
}

class GeofenceRemoveTool(private val context: Context, private val dao: PlaceDao) : Tool {
    override val spec = ToolSpec("geofence_remove", "Removes one place trigger.", schema(listOf("id"), "id" to int("from geofence_list")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optLong("id", -1)
        val trigger = dao.trigger(id) ?: return JSONObject().put("error", "No such trigger.").toString()
        dao.deleteTrigger(trigger.id)
        Geofences.syncNow(context)
        return JSONObject().put("removed", id).toString()
    }
}
