package com.past9.phoneaos.policy

import org.json.JSONObject
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Source-of-truth policy model (minimal schema): allow/ask/deny rules scoped global/agent/routine/tool,
 * caps, quiet hours, approval TTL and timeout. Evaluation lives outside the model: the most specific
 * matching rule wins and an unknown/external action defaults to ask. Fail closed on parse errors.
 */
data class PolicyLimits(val moneyCents: Int? = null, val tokens: Int? = null, val messages: Int? = null, val jobsPerDay: Int? = null)
data class QuietHours(val start: String, val end: String, val timezone: String)
data class PolicyRule(
    val id: String,
    val scope: String,
    val target: String? = null,
    val tool: String? = null,
    val action: String? = null,
    val decision: String,
    val limits: PolicyLimits? = null,
    val quietHours: QuietHours? = null,
    val approvalTtlS: Int = 900,
    val onTimeout: String = "deny",
)
data class PolicyDocument(val version: Int = 0, val rules: List<PolicyRule> = emptyList())
data class PolicyRequest(val tool: String, val action: String = "", val scope: String = "global", val target: String? = null, val external: Boolean = true)
data class PolicyUsage(val moneyCents: Int = 0, val tokens: Int = 0, val messages: Int = 0, val jobsToday: Int = 0)
data class PolicyOutcome(val decision: String, val ruleId: String?, val reason: String, val approvalTtlS: Int = 900, val onTimeout: String = "deny")

object PolicyModel {
    val SCOPES = setOf("global", "agent", "routine", "tool")
    val DECISIONS = setOf("allow", "ask", "deny")
    val ON_TIMEOUT = setOf("deny", "cancel")

    sealed class Parsed { data class Ok(val doc: PolicyDocument) : Parsed(); data class Invalid(val code: String, val message: String) : Parsed() }

    fun parse(raw: String?): Parsed {
        if (raw.isNullOrBlank()) return Parsed.Ok(PolicyDocument(0, emptyList()))
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return Parsed.Invalid("invalid_policy", "Policy is not valid JSON.")
        val version = if (o.has("version")) o.optInt("version", -1) else 0
        if (version < 0) return Parsed.Invalid("invalid_policy", "version must be a non-negative integer.")
        val arr = o.optJSONArray("rules") ?: return Parsed.Invalid("invalid_policy", "rules must be an array.")
        val rules = mutableListOf<PolicyRule>(); val ids = HashSet<String>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: return Parsed.Invalid("invalid_policy", "Rule $i is not an object.")
            val id = r.optString("id").trim()
            if (id.isEmpty() || !ids.add(id)) return Parsed.Invalid("invalid_policy", "Rule $i needs a unique id.")
            val scope = r.optString("scope")
            if (scope !in SCOPES) return Parsed.Invalid("invalid_policy", "Rule $id has invalid scope.")
            val dec = r.optString("decision")
            if (dec !in DECISIONS) return Parsed.Invalid("invalid_policy", "Rule $id has invalid decision.")
            if (scope in setOf("agent", "routine") && r.optString("target").isBlank()) return Parsed.Invalid("invalid_policy", "Rule $id scope $scope needs target.")
            if (scope == "tool" && r.optString("target").isBlank() && r.optString("tool").isBlank()) return Parsed.Invalid("invalid_policy", "Rule $id tool scope needs tool or target.")
            var limits: PolicyLimits? = null
            val l = r.optJSONObject("limits")
            if (l != null) {
                fun cap(k: String): Int? {
                    if (!l.has(k)) return null
                    val v = l.optInt(k, -1)
                    return if (v < 0) -1 else v
                }
                val money = cap("money_cents"); val tokens = cap("tokens"); val messages = cap("messages"); val jobs = cap("jobs_per_day")
                if (listOf(money, tokens, messages, jobs).any { it == -1 }) return Parsed.Invalid("invalid_policy", "Rule $id has a negative limit.")
                limits = PolicyLimits(money, tokens, messages, jobs)
            }
            var quiet: QuietHours? = null
            val q = r.optJSONObject("quiet_hours")
            if (q != null) {
                val s = q.optString("start"); val e = q.optString("end"); val z = q.optString("timezone")
                if (!validClock(s) || !validClock(e)) return Parsed.Invalid("invalid_policy", "Rule $id quiet_hours must be HH:MM.")
                if (runCatching { ZoneId.of(z) }.isFailure) return Parsed.Invalid("invalid_policy", "Rule $id quiet_hours timezone is invalid.")
                quiet = QuietHours(s, e, z)
            }
            val ttl = if (r.has("approval_ttl_s")) r.optInt("approval_ttl_s", -1) else 900
            if (ttl !in 60..86400) return Parsed.Invalid("invalid_policy", "Rule $id approval_ttl_s must be 60-86400.")
            val onTimeout = if (r.has("on_timeout")) r.optString("on_timeout") else "deny"
            if (onTimeout !in ON_TIMEOUT) return Parsed.Invalid("invalid_policy", "Rule $id on_timeout must be deny or cancel.")
            rules += PolicyRule(id, scope, r.optString("target").takeIf { it.isNotBlank() }, r.optString("tool").takeIf { it.isNotBlank() }, r.optString("action").takeIf { it.isNotBlank() }, dec, limits, quiet, ttl, onTimeout)
        }
        return Parsed.Ok(PolicyDocument(version, rules))
    }

    private fun validClock(s: String) = Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(s)

    private fun specificity(r: PolicyRule, req: PolicyRequest): Int? {
        val toolMatches = r.tool == null || r.tool == req.tool
        val actionMatches = r.action == null || r.action == req.action
        if (!toolMatches || !actionMatches) return null
        val targetMatches = when (r.scope) {
            "global" -> r.target == null || r.target == req.scope || req.scope == "global"
            else -> r.target == null || (req.target != null && r.target == req.target)
        }
        if (!targetMatches) return null
        if (r.scope != "global" && r.scope != req.scope && r.tool == null && r.target == null) return null
        if (r.scope == "tool" && r.tool == null && r.target == null) return null
        return when {
            r.tool != null && r.action != null -> 4
            r.tool != null -> 3
            r.scope != "global" -> 2
            else -> 1
        }
    }

    private fun inQuiet(q: QuietHours, now: ZonedDateTime): Boolean {
        val zone = runCatching { ZoneId.of(q.timezone) }.getOrNull() ?: return false
        val t = now.withZoneSameInstant(zone).toLocalTime()
        val s = LocalTime.parse(q.start); val e = LocalTime.parse(q.end)
        if (s == e) return false
        return if (s < e) !t.isBefore(s) && t.isBefore(e) else !t.isBefore(s) || t.isBefore(e)
    }

    private fun overCap(l: PolicyLimits?, u: PolicyUsage): Boolean = l != null &&
        ((l.moneyCents != null && u.moneyCents > l.moneyCents) || (l.tokens != null && u.tokens > l.tokens) ||
            (l.messages != null && u.messages > l.messages) || (l.jobsPerDay != null && u.jobsToday >= l.jobsPerDay))

    fun evaluate(doc: PolicyDocument, req: PolicyRequest, usage: PolicyUsage = PolicyUsage(), now: ZonedDateTime = ZonedDateTime.now(), globalUsage: PolicyUsage = usage): PolicyOutcome {
        // Global-scope caps apply across every tool, even when a more specific rule decides the action.
        val globalCap = doc.rules.filter { it.scope == "global" && it.limits != null && specificity(it, req) != null }
            .maxByOrNull { specificity(it, req) ?: 1 }
        if (globalCap != null && overCap(globalCap.limits, globalUsage)) {
            return PolicyOutcome("deny", globalCap.id, "Limit exceeded.", globalCap.approvalTtlS, globalCap.onTimeout)
        }
        val best = doc.rules.mapNotNull { r -> specificity(r, req)?.let { r to it } }.maxByOrNull { it.second }?.first
            ?: return if (req.external) PolicyOutcome("ask", null, "No rule matches an external action; default is ask.")
        else PolicyOutcome("allow", null, "No rule matches an internal tool; allowed.")
        if (overCap(best.limits, if (best.scope == "global") globalUsage else usage)) return PolicyOutcome("deny", best.id, "Limit exceeded.", best.approvalTtlS, best.onTimeout)
        if (best.quietHours != null && inQuiet(best.quietHours, now)) return PolicyOutcome("deny", best.id, "Quiet hours.", best.approvalTtlS, best.onTimeout)
        return PolicyOutcome(best.decision, best.id, "Matched rule ${best.id}.", best.approvalTtlS, best.onTimeout)
    }
}
