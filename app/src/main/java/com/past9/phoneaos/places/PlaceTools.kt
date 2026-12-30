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

private fun placeCandidates(rows: List<PlaceRow>): JSONArray = JSONArray(rows.map { JSONObject().put("id", it.id).put("name", it.name) })

private sealed interface PlaceTarget {
    data class Found(val place: PlaceRow) : PlaceTarget
    data class Missing(val json: String) : PlaceTarget
}

private suspend fun resolvePlace(dao: PlaceDao, input: JSONObject): PlaceTarget {
    val all = dao.places()
    if (input.has("place_id") && !input.isNull("place_id")) {
        val id = input.optLong("place_id", -1L)
        return all.firstOrNull { it.id == id }?.let { PlaceTarget.Found(it) }
            ?: PlaceTarget.Missing(JSONObject().put("error", "no place with id ${input.opt("place_id")}")
                .put("candidates", placeCandidates(all)).toString())
    }
    val name = input.optString("name").trim()
    if (name.isBlank()) return PlaceTarget.Missing(JSONObject().put("error", "which place?")
        .put("candidates", placeCandidates(all)).toString())
    val matches = all.filter { it.name.trim().equals(name, ignoreCase = true) }
    return when {
        matches.size == 1 -> PlaceTarget.Found(matches.single())
        matches.isEmpty() -> PlaceTarget.Missing(JSONObject().put("error", "no place called $name")
            .put("candidates", placeCandidates(all.filter { it.name.contains(name, true) }.ifEmpty { all })).toString())
        else -> PlaceTarget.Missing(JSONObject().put("error", "$name matches ${matches.size} places")
            .put("candidates", placeCandidates(matches)).toString())
    }
}

class PlaceUpdateTool(
    private val context: Context,
    private val dao: PlaceDao? = null,
    private val locate: suspend () -> com.past9.phoneaos.tools.PhoneLocation.Fix? = { PhoneLocationTool(context).current() },
    private val addressOf: suspend (Double, Double) -> String = { lat, lng -> PlaceAddress.of(context, lat, lng) },
    private val sync: suspend () -> Unit = { Geofences.syncNow(context) },
) : Tool {
    override val spec = ToolSpec("place_update",
        "Changes a saved place: its name, radius (100-500 m) or kind. To move it, pass use_current_location: true; coordinates come only from the phone's current position.",
        schema(listOf("place_id"), "place_id" to int("from place_list"), "name" to str("The place's current name (or the new name when place_id is not given)"),
            "new_name" to str("The new name when renaming"), "radius_m" to int("100 to 500"),
            "kind" to str("home, work or custom"), "use_current_location" to com.past9.phoneaos.agent.bool("Move the place to the phone's current position")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = dao ?: App.graph(context).db.places()
        if (input.has("lat") || input.has("lng") || input.has("address")) {
            return JSONObject().put("error", "Coordinates can only come from the current location. Use use_current_location to move the place.").toString()
        }
        val place = when (val t = resolvePlace(db, input)) {
            is PlaceTarget.Found -> t.place
            is PlaceTarget.Missing -> return t.json
        }
        val newName = if (input.has("new_name")) input.optString("new_name").trim()
            else if (input.has("name") && !place.name.trim().equals(input.optString("name").trim(), ignoreCase = true)) input.optString("name").trim()
            else null
        if (newName != null && newName.isBlank()) return JSONObject().put("error", "name is required").toString()
        val newRadius = if (input.has("radius_m")) GeofencePlan.clampRadius(input.optInt("radius_m", place.radiusM)) else place.radiusM
        val newKind = if (input.has("kind")) input.optString("kind").trim().ifBlank { "custom" }.let { if (it in GeofencePlan.KINDS) it else "custom" } else place.kind
        val relocate = input.optBoolean("use_current_location", false)
        if (newName == null && newRadius == place.radiusM && newKind == place.kind && !relocate) {
            return JSONObject().put("error", "nothing to update").put("candidates", placeCandidates(listOf(place))).toString()
        }
        val lat: Double
        val lng: Double
        val address: String
        if (relocate) {
            val fix = locate() ?: return JSONObject().put("error", "No position yet: turn location on and try again.").toString()
            lat = fix.lat
            lng = fix.lng
            address = PlaceStore.cappedAddress(addressOf(fix.lat, fix.lng))
        } else {
            lat = place.lat
            lng = place.lng
            address = place.address
        }
        val name = newName ?: place.name
        val error = GeofencePlan.validationError(name, lat, lng, newRadius, db.places().size, db.triggers().size, address, editing = true)
        if (error != null) return JSONObject().put("error", error).toString()
        val updated = place.copy(name = name, lat = lat, lng = lng, radiusM = newRadius, kind = newKind, address = address)
        db.update(updated)
        sync()
        return "Updated place $name (#${place.id})."
    }
}

class PlaceRemoveTool(
    private val context: Context,
    private val dao: PlaceDao? = null,
    private val sync: suspend () -> Unit = { Geofences.syncNow(context) },
) : Tool {
    override val spec = ToolSpec("place_remove", "Deletes a saved place and all its geofence triggers. This cannot be undone, so it asks first.",
        schema(listOf("place_id"), "place_id" to int("from place_list"), "name" to str("The place's name")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val db = dao ?: App.graph(context).db.places()
        val place = when (val t = resolvePlace(db, input)) {
            is PlaceTarget.Found -> t.place
            is PlaceTarget.Missing -> return t.json
        }
        val count = db.triggersFor(place.id).size
        val answer = ctx.ask("APPROVAL|Delete place \"${place.name}\"?|Also removes its $count geofence triggers. This cannot be undone.", listOf("Approve", "Decline"))
            ?: return "approval_required: no interactive answer in a background run."
        if (answer != "Approve") return "policy_denied: the user declined."
        db.deleteTriggersFor(place.id)
        db.delete(place.id)
        sync()
        return "Deleted place ${place.name} and $count triggers."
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
                .put("last_task_day", t.lastTaskDay).put("place_id", t.placeId)
                .put("task_id", t.taskId ?: JSONObject.NULL))
        }
        return JSONObject().put("triggers", items).toString()
    }
}

class GeofenceUpdateTool(
    private val context: Context,
    private val dao: PlaceDao,
    private val available: (Context) -> Boolean = Geofences::available,
    private val canEnable: (Context) -> Boolean = Geofences::canEnable,
    private val sync: suspend () -> Unit = { Geofences.syncNow(context) },
) : Tool {
    override val spec = ToolSpec("geofence_update",
        "Changes one place trigger: which place, enter or exit, remind/task/wake, its text, cooldown (1-1440 min) or enabled. Any content or place change clears its firing history.",
        schema(listOf("trigger_id"), "trigger_id" to int("from geofence_list"), "place_id" to int("Move the trigger to this place"),
            "event" to str("enter or exit"), "action" to str("remind, task or wake"), "text" to str("What to say or do"),
            "cooldown_min" to int("1 to 1440"), "enabled" to com.past9.phoneaos.agent.bool("True turns the trigger on, false off")))

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!available(context)) return JSONObject().put("error", "This phone does not support geofences.").toString()
        if (!canEnable(context)) return JSONObject().put("error", "Location is not allowed all the time, so geofences stay off.").toString()
        val triggerId = if (input.has("trigger_id")) input.optLong("trigger_id", -1L) else input.optLong("id", -1L)
        val trigger = dao.trigger(triggerId) ?: return JSONObject().put("error", "No such trigger.").toString()
        val hasPlace = input.has("place_id") && !input.isNull("place_id")
        val hasEvent = input.has("event")
        val hasAction = input.has("action")
        val hasText = input.has("text")
        val hasCooldown = input.has("cooldown_min")
        val hasEnabled = input.has("enabled")
        if (!hasPlace && !hasEvent && !hasAction && !hasText && !hasCooldown && !hasEnabled) {
            return JSONObject().put("error", "nothing to update")
                .put("candidates", JSONArray().put(JSONObject().put("id", trigger.id).put("text", trigger.text))).toString()
        }
        val newPlaceId = if (hasPlace) input.optLong("place_id", -1L) else trigger.placeId
        if (hasPlace) {
            if (dao.place(newPlaceId) == null) {
                return JSONObject().put("error", "No such place.").put("candidates", placeCandidates(dao.places())).toString()
            }
        }
        val newEvent = if (hasEvent) input.optString("event").trim() else trigger.event
        val newAction = if (hasAction) input.optString("action").trim() else trigger.action
        val newText = if (hasText) input.optString("text").trim() else trigger.text
        val newCooldown = if (hasCooldown) GeofencePlan.clampCooldown(input.optInt("cooldown_min", trigger.cooldownMin)) else trigger.cooldownMin
        val newEnabled = if (hasEnabled) input.optBoolean("enabled") else trigger.enabled
        val error = GeofencePlan.triggerError(newEvent, newAction, newText, newCooldown, dao.triggers().size - 1, editing = true)
        if (error != null) return JSONObject().put("error", error).toString()
        val contentChanged = newPlaceId != trigger.placeId || newEvent != trigger.event || newAction != trigger.action ||
            newText != trigger.text || newCooldown != trigger.cooldownMin
        val updated = trigger.copy(
            placeId = newPlaceId,
            event = newEvent,
            action = newAction,
            text = newText,
            cooldownMin = newCooldown,
            enabled = newEnabled,
            lastFiredAt = if (contentChanged) 0L else trigger.lastFiredAt,
            lastTaskDay = if (contentChanged) "" else trigger.lastTaskDay,
            taskId = if (contentChanged) null else trigger.taskId,
        )
        dao.updateTrigger(updated)
        sync()
        val placeName = dao.place(updated.placeId)?.name.orEmpty()
        return "Updated trigger #${trigger.id} for $placeName."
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
