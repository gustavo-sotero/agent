package com.past9.phoneaos.agent

/**
 * Pre-check before a routine wakes the model. The script's last stdout JSON line may say
 * {"wakeAgent": false} to skip the turn; a broken, timed-out or invalid answer fails open (wakes).
 */
object RoutinePredicate {
    const val MAX_SCRIPT = 8_000
    const val TIMEOUT_SECONDS = 60

    /** Explicit validation instead of silently truncating a predicate script. Null when acceptable. */
    fun validateScript(script: String): String? =
        if (script.length > MAX_SCRIPT) "predicate_too_long: predicate script is ${script.length} characters; maximum is $MAX_SCRIPT. Shorten it and save again." else null

    sealed class Decision { object Wake : Decision(); data class Skip(val reason: String = "") : Decision(); data class WakeOnError(val why: String) : Decision() }

    fun decide(ok: Boolean, lastJson: String?, error: String? = null): Decision {
        if (!ok) return Decision.WakeOnError(error ?: "predicate failed")
        if (lastJson.isNullOrBlank()) return Decision.WakeOnError("predicate printed no JSON")
        val o = runCatching { org.json.JSONObject(lastJson) }.getOrNull() ?: return Decision.WakeOnError("predicate JSON is invalid")
        if (!o.has("wakeAgent")) return Decision.WakeOnError("predicate JSON has no wakeAgent")
        return if (o.optBoolean("wakeAgent", true)) Decision.Wake else Decision.Skip(o.optString("reason"))
    }
}
