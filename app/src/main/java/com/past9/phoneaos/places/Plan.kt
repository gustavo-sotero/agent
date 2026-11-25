package com.past9.phoneaos.places

import com.past9.phoneaos.data.GeofenceTriggerRow

/** What a transition means once the local rules have had their say. */
enum class Verdict { Fire, Skip }

/**
 * The geofence maths with no Android in it: testable, and identical for the receiver and the tools.
 * The 150 m default, the 100-500 m clamp and the 30 min cooldown are the numbers the plan fixes (B19).
 */
object GeofencePlan {
    const val DEFAULT_RADIUS_M = 150
    const val MIN_RADIUS_M = 100
    const val MAX_RADIUS_M = 500
    const val DEFAULT_COOLDOWN_MIN = 30
    const val MAX_PLACES = 50
    const val MAX_TRIGGERS = 100

    fun clampRadius(m: Int): Int = m.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)

    /** One fence per (place, event), so a registration while outside never fires a false exit (B20). */
    fun fenceId(placeId: Long, event: String): String = "place_${placeId}_$event"

    fun parseFenceId(id: String): Pair<Long, String>? {
        val parts = id.split('_')
        if (parts.size != 3 || parts[0] != "place") return null
        val placeId = parts[1].toLongOrNull() ?: return null
        if (parts[2] != "enter" && parts[2] != "exit") return null
        return placeId to parts[2]
    }

    fun dayKey(triggerId: Long, date: String): String = "$triggerId:$date"

    /** Fire only for an enabled trigger of this transition, outside its cooldown. */
    fun verdict(trigger: GeofenceTriggerRow, now: Long, transition: String): Verdict {
        if (!trigger.enabled) return Verdict.Skip
        if (transition != trigger.event) return Verdict.Skip
        if (trigger.lastFiredAt <= 0) return Verdict.Fire
        val cooldown = trigger.cooldownMin.coerceAtLeast(0) * 60_000L
        return if (now - trigger.lastFiredAt < cooldown) Verdict.Skip else Verdict.Fire
    }

    /** Null when the place and trigger can be saved; otherwise the sentence the tool returns. */
    fun validationError(
        name: String,
        lat: Double,
        lng: Double,
        radiusM: Int,
        placeCount: Int,
        triggerCount: Int,
    ): String? = when {
        name.isBlank() -> "name is required"
        lat !in -90.0..90.0 || lng !in -180.0..180.0 -> "location is invalid"
        radiusM !in MIN_RADIUS_M..MAX_RADIUS_M -> "radius is $MIN_RADIUS_M to $MAX_RADIUS_M m"
        placeCount >= MAX_PLACES -> "$MAX_PLACES places at most"
        triggerCount >= MAX_TRIGGERS -> "$MAX_TRIGGERS triggers at most"
        else -> null
    }
}
