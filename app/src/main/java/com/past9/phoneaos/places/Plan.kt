package com.past9.phoneaos.places

import com.past9.phoneaos.data.GeofenceTriggerRow

/** What a transition means once the local rules have had their say. */
enum class Verdict { Fire, Skip }

/**
 * The geofence maths with no Android in it: testable, and identical for the receiver, the tools and the editor.
 * The 150 m default, the 100-500 m clamp and the 30 min cooldown are the numbers the plan fixes (B19); the text and
 * cooldown bounds are shared so `place_add`/`geofence_add` cannot write outside what the editor accepts.
 */
object GeofencePlan {
    const val DEFAULT_RADIUS_M = 150
    const val MIN_RADIUS_M = 100
    const val MAX_RADIUS_M = 500
    const val DEFAULT_COOLDOWN_MIN = 30
    const val MIN_COOLDOWN_MIN = 1
    const val MAX_COOLDOWN_MIN = 1_440
    const val MAX_PLACES = 50
    const val MAX_TRIGGERS = 100
    const val MAX_NAME = 80
    const val MAX_ADDRESS = 300
    const val MAX_TRIGGER_TEXT = 200
    val KINDS = setOf("home", "work", "custom")
    val EVENTS = setOf("enter", "exit")
    val ACTIONS = setOf("remind", "task", "wake")

    fun clampRadius(m: Int): Int = m.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)
    fun clampCooldown(m: Int): Int = m.coerceIn(MIN_COOLDOWN_MIN, MAX_COOLDOWN_MIN)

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

    /** A place name or address past its bound: the editor and the tools say the same sentence. */
    fun textError(name: String, address: String): String? = when {
        name.isBlank() -> "name is required"
        name.trim().length > MAX_NAME -> "name is $MAX_NAME characters at most"
        address.trim().length > MAX_ADDRESS -> "address is $MAX_ADDRESS characters at most"
        else -> null
    }

    /**
     * Null when the place and trigger can be saved; otherwise the sentence the tool returns. [editing] excludes the
     * row being changed from the cap, so the 50th place and the 100th trigger stay editable. An optional address is
     * checked with the same 300-character bound.
     */
    fun validationError(
        name: String,
        lat: Double,
        lng: Double,
        radiusM: Int,
        placeCount: Int,
        triggerCount: Int,
        address: String = "",
        editing: Boolean = false,
    ): String? = when {
        name.isBlank() -> "name is required"
        name.trim().length > MAX_NAME -> "name is $MAX_NAME characters at most"
        address.trim().length > MAX_ADDRESS -> "address is $MAX_ADDRESS characters at most"
        lat !in -90.0..90.0 || lng !in -180.0..180.0 -> "location is invalid"
        radiusM !in MIN_RADIUS_M..MAX_RADIUS_M -> "radius is $MIN_RADIUS_M to $MAX_RADIUS_M m"
        !editing && placeCount >= MAX_PLACES -> "$MAX_PLACES places at most"
        !editing && triggerCount >= MAX_TRIGGERS -> "$MAX_TRIGGERS triggers at most"
        else -> null
    }

    /** One trigger's bounds, shared by the sheet and `geofence_add`; [editing] keeps the 100th trigger editable. */
    fun triggerError(event: String, action: String, text: String, cooldownMin: Int, triggerCount: Int, editing: Boolean = false): String? = when {
        event !in EVENTS -> "event is enter or exit"
        action !in ACTIONS -> "action is remind, task or wake"
        text.isBlank() -> "text is required"
        text.trim().length > MAX_TRIGGER_TEXT -> "text is $MAX_TRIGGER_TEXT characters at most"
        cooldownMin !in MIN_COOLDOWN_MIN..MAX_COOLDOWN_MIN -> "cooldown is $MIN_COOLDOWN_MIN to $MAX_COOLDOWN_MIN minutes"
        !editing && triggerCount >= MAX_TRIGGERS -> "$MAX_TRIGGERS triggers at most"
        else -> null
    }
}
