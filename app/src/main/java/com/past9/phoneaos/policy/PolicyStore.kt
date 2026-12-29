package com.past9.phoneaos.policy

import com.past9.phoneaos.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Owner of the autonomy policy on the phone: the source of truth is the user's app, versioned, and mirrored to the
 * personal server (when configured) with optimistic concurrency. Also keeps the local kill-switch flags, evaluated
 * outside the model before tools and background work.
 */
class PolicyStore(private val settings: SettingsStore) {
    fun document(): PolicyDocument = when (val p = PolicyModel.parse(settings.extra(KEY))) {
        is PolicyModel.Parsed.Ok -> p.doc
        is PolicyModel.Parsed.Invalid -> PolicyDocument(0, emptyList())
    }

    fun rawJson(): String = settings.extra(KEY) ?: "{\"version\":0,\"rules\":[]}"

    /** Current daily usage counters for [tool] so policy callers that do not pass usage still see real caps. */
    fun usageFor(tool: String): PolicyUsage = PolicyUsageMeter(settings).usage(tool)

    /** Validates and saves a new document; a stale version is refused with [Result.failure] carrying a code. */
    fun save(json: String, expectedVersion: Int? = null): Result<PolicyDocument> {
        when (val p = PolicyModel.parse(json)) {
            is PolicyModel.Parsed.Invalid -> return Result.failure(IllegalArgumentException("${p.code}: ${p.message}"))
            is PolicyModel.Parsed.Ok -> {
                if (expectedVersion != null && p.doc.version != expectedVersion) return Result.failure(IllegalArgumentException("conflict: policy version changed"))
                settings.setExtra(KEY, json)
                return Result.success(p.doc)
            }
        }
    }

    fun saveVersioned(rules: List<PolicyRule>): PolicyDocument {
        val next = PolicyDocument(document().version + 1, rules)
        settings.setExtra(KEY, toJson(next).toString())
        return next
    }

    fun paused(scope: String, id: String? = null): Boolean {
        val o = runCatching { JSONObject(settings.extra(PAUSE) ?: "{}") }.getOrDefault(JSONObject())
        if (o.optBoolean("global", false)) return true
        val arr = o.optJSONArray(scope) ?: return false
        return (0 until arr.length()).any { arr.optString(it) == (id ?: "") }
    }

    /** Every pause flag currently set: global plus the paused ids per scope, for read-only status and UI. */
    fun pausedJson(): JSONObject {
        val o = runCatching { JSONObject(settings.extra(PAUSE) ?: "{}") }.getOrDefault(JSONObject())
        return JSONObject().put("global", o.optBoolean("global", false))
            .put("agent", o.optJSONArray("agent") ?: JSONArray())
            .put("routine", o.optJSONArray("routine") ?: JSONArray())
            .put("tool", o.optJSONArray("tool") ?: JSONArray())
    }

    fun pause(scope: String, id: String? = null) {
        val o = runCatching { JSONObject(settings.extra(PAUSE) ?: "{}") }.getOrDefault(JSONObject())
        if (scope == "global") o.put("global", true)
        else {
            val arr = o.optJSONArray(scope) ?: JSONArray()
            if ((0 until arr.length()).none { arr.optString(it) == (id ?: "") }) arr.put(id ?: "")
            o.put(scope, arr)
        }
        settings.setExtra(PAUSE, o.toString())
    }

    fun resume(scope: String, id: String? = null) {
        val o = runCatching { JSONObject(settings.extra(PAUSE) ?: "{}") }.getOrDefault(JSONObject())
        if (scope == "global") o.put("global", false)
        else {
            val arr = o.optJSONArray(scope) ?: JSONArray()
            val keep = JSONArray()
            for (i in 0 until arr.length()) if (arr.optString(i) != (id ?: "")) keep.put(arr.optString(i))
            o.put(scope, keep)
        }
        settings.setExtra(PAUSE, o.toString())
    }

    companion object {
        private const val KEY = "autonomy_policy"
        private const val PAUSE = "autonomy_pauses"

        fun toJson(doc: PolicyDocument): JSONObject {
            val rules = JSONArray()
            for (r in doc.rules) {
                val o = JSONObject().put("id", r.id).put("scope", r.scope).put("decision", r.decision)
                r.target?.let { o.put("target", it) }; r.tool?.let { o.put("tool", it) }; r.action?.let { o.put("action", it) }
                r.limits?.let { l ->
                    val lo = JSONObject()
                    l.moneyCents?.let { lo.put("money_cents", it) }; l.tokens?.let { lo.put("tokens", it) }
                    l.messages?.let { lo.put("messages", it) }; l.jobsPerDay?.let { lo.put("jobs_per_day", it) }
                    o.put("limits", lo)
                }
                r.quietHours?.let { q -> o.put("quiet_hours", JSONObject().put("start", q.start).put("end", q.end).put("timezone", q.timezone)) }
                o.put("approval_ttl_s", r.approvalTtlS); o.put("on_timeout", r.onTimeout)
                rules.put(o)
            }
            return JSONObject().put("version", doc.version).put("rules", rules)
        }
    }
}
