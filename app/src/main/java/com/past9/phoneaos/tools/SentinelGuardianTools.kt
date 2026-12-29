package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.server.ServerException
import org.json.JSONObject
import java.net.URLEncoder

class WatchTopicCreateTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("watch_topic_create", "Create a read-only topic sentinel on the personal server: collects sources on schedule without a model, stores hashed snapshots and only wakes the agent for relevant cited changes within budget/frequency/quiet hours. Local watcher_save scripts keep working without a server.",
        schema(listOf("name", "objective", "sources"), "name" to str("Short name"), "objective" to str("What change matters"), "sources" to str("Comma-separated http(s) URLs or RSS feeds, or a JSON array"), "schedule" to str("Schedule, e.g. every 60 minutes"), "filters" to str("Optional filter keywords"), "max_per_day" to int("Max alerts per day"), "budget_cents" to int("Optional budget in non-negative integer minor units (cents)"), "budget" to str("Alias for budget_cents: non-negative integer minor units (cents)"), "quiet_hours" to str("Optional quiet hours HH:MM-HH:MM"), "timezone" to str("Timezone for quiet hours, default UTC")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val body = JSONObject()
        input.optString("name").takeIf { it.isNotBlank() }?.let { body.put("name", it) }
        input.optString("objective").takeIf { it.isNotBlank() }?.let { body.put("objective", it) }
        val sources = org.json.JSONArray()
        input.optJSONArray("sources")?.let { arr -> for (i in 0 until arr.length()) sources.put(arr.getString(i)) }
            ?: input.optString("sources").split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { sources.put(it) }
        if (sources.length() == 0) return "invalid_input: sources must contain at least one URL or feed."
        body.put("sources", sources)
        input.optString("schedule").takeIf { it.isNotBlank() }?.let { body.put("schedule", it) }
        input.optString("filters").takeIf { it.isNotBlank() }?.let { raw ->
            body.put("filters", JSONObject().put("keywords", raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }))
        }
        if (input.has("max_per_day")) body.put("maxPerDay", input.optInt("max_per_day").coerceAtLeast(1))
        val budgetKey = listOf("budget_cents", "budgetCents", "budget").firstOrNull { input.has(it) }
        if (budgetKey != null) {
            val raw = input.opt(budgetKey)
            val cents: Long? = when (raw) {
                is Number -> raw.toDouble().let { d -> if (d.isFinite() && d >= 0 && d == Math.floor(d)) d.toLong() else null }
                is String -> raw.trim().toLongOrNull()?.takeIf { it >= 0 }
                else -> null
            }
            if (cents == null) return "invalid_input: budget must be a non-negative integer in minor units (cents)."
            if (cents > Int.MAX_VALUE) return "invalid_input: budget is too large."
            body.put("budgetCents", cents.toInt())
        }
        val quiet = input.optString("quiet_hours").takeIf { it.isNotBlank() }
        if (quiet != null) {
            val parts = quiet.split('-').map { it.trim() }
            if (parts.size != 2 || !Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(parts[0]) || !Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(parts[1]))
                return "invalid_input: quiet_hours must be HH:MM-HH:MM."
            body.put("quietHours", JSONObject().put("start", parts[0]).put("end", parts[1]).put("timezone", input.optString("timezone").ifBlank { "UTC" }))
        }
        return route.call("POST", "/watch-topics", body)
    }
}

class WatchTopicListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("watch_topic_list", "List topic sentinels with schedule, pause state, budget and last evidence summary.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/watch-topics")
}

class WatchTopicPauseTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("watch_topic_pause", "Pause or resume one topic sentinel by id; pausing stops scheduling.",
        schema(listOf("id", "paused"), "id" to str("Topic id"), "paused" to bool("True pauses, false resumes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/watch-topics/${URLEncoder.encode(input.optString("id"), "UTF-8")}/${if (input.optBoolean("paused", true)) "pause" else "resume"}")
}

class WatchTopicDeleteTool(private val route: ServerRoute, private val onForgotten: (String) -> Unit = {}) : Tool {
    override val spec = ToolSpec("watch_topic_delete", "Forget a topic sentinel: deletes the topic, snapshots, evidence and derivatives. Destructive; requires the user's explicit confirmation and reports the exact effect.",
        schema(listOf("id"), "id" to str("Topic id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("id"); if (id.isBlank()) return "invalid_input: id is required."
        val ok = ctx.ask("APPROVAL|Delete topic sentinel $id|Its snapshots, evidence and derivatives will be removed permanently.", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "policy_denied: the user declined."
        val raw = route.call("DELETE", "/watch-topics/${URLEncoder.encode(id, "UTF-8")}")
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
        if (parsed != null && !parsed.has("error") && parsed.optBoolean("ok", true)) runCatching { onForgotten(id) }
        return raw
    }
}

class WatchTopicEvidenceTool(
    private val route: ServerRoute,
    private val cachedSync: ((String) -> List<com.past9.phoneaos.server.WatchEvidenceRecord>)? = null,
) : Tool {
    override val spec = ToolSpec("watch_topic_evidence", "Read a topic sentinel's evidence timeline with mandatory citations (source, url, time, sha256, digest) and diffs. Falls back to cited watch_evidence sync cache when the live route is unavailable.",
        schema(listOf("id"), "id" to str("Topic id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("id").trim()
        if (id.isEmpty()) return "invalid_input: id is required."
        val raw = route.call("GET", "/watch-topics/${URLEncoder.encode(id, "UTF-8")}/evidence")
        val cached = runCatching { cachedSync?.invoke(id).orEmpty() }.getOrDefault(emptyList())
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
        if (parsed == null || parsed.has("error")) {
            if (cached.isEmpty()) return raw
            return JSONObject().put("evidence", org.json.JSONArray(cached.map { it.toJson() }))
                .put("source", "sync_cache").put("cited", true).toString()
        }
        if (cached.isNotEmpty()) {
            val arr = parsed.optJSONArray("evidence") ?: org.json.JSONArray().also { parsed.put("evidence", it) }
            val seen = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id") }.toMutableSet()
            cached.filter { it.id !in seen }.forEach { arr.put(it.toJson()) }
        }
        return parsed.toString()
    }
}

class ReceiptListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("receipt_list", "List receipts extracted from mail/library on the personal server, each with source and confidence. No bank connection.",
        schema(emptyList(), "limit" to int("Max receipts, default 20")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/receipts?limit=${input.optInt("limit", 20).coerceIn(1, 100)}")
}

class ReceiptGetTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("receipt_get", "Read one receipt with its source reference and confidence.",
        schema(listOf("id"), "id" to str("Receipt id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/receipts/${URLEncoder.encode(input.optString("id"), "UTF-8")}")
}

class SubscriptionListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("subscription_list", "List detected subscriptions with price history and renewal dates; financial details are encrypted and retained 24 months.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/subscriptions")
}

class SubscriptionUpdateTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("subscription_update", "Correct a subscription (name, price, currency, cadence, next renewal) and keep price history; conflicting or low-confidence extraction needs user confirmation first.",
        schema(listOf("id"), "id" to str("Subscription id"), "name" to str("Display name"), "price_cents" to int("Price in cents"), "currency" to str("ISO currency"), "next_charge_at" to str("Next charge date ISO"), "status" to str("active, cancelled or trial")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val body = JSONObject()
        val name = input.optString("name").ifBlank { input.optString("merchant") }
        if (name.isNotBlank()) body.put("merchant", name).put("name", name)
        if (input.has("price_cents")) body.put("amountCents", input.optInt("price_cents"))
        if (input.has("amountCents")) body.put("amountCents", input.optInt("amountCents"))
        if (input.has("currency")) body.put("currency", input.optString("currency"))
        if (input.has("next_charge_at")) body.put("renewalAt", input.optString("next_charge_at"))
        if (input.has("renewalAt")) body.put("renewalAt", input.optString("renewalAt"))
        if (input.has("billing_cycle")) body.put("billingCycle", input.optString("billing_cycle"))
        if (input.has("status")) body.put("status", input.optString("status"))
        return route.call("PATCH", "/subscriptions/${URLEncoder.encode(input.optString("id"), "UTF-8")}", body)
    }
}

class SubscriptionCancelTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("subscription_cancel", "Request cancellation of a subscription. Requires explicit user approval and runs through server policy; handles the server's two-phase approval grant and never performs a purchase or sends a payment.",
        schema(listOf("id"), "id" to str("Subscription id"), "reason" to str("Optional cancellation reason")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String =
        subscriptionRequest(route, input, ctx, "cancel", "Cancel subscription", "This only requests cancellation through the server policy gate and a remote browser job; nothing is cancelled without approval.")
}

class SubscriptionDisputeTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("subscription_dispute", "Request a dispute of a subscription charge. Requires explicit user approval, server policy and an approved remote browser job; handles the server's two-phase approval grant and never touches bank credentials.",
        schema(listOf("id"), "id" to str("Subscription id"), "reason" to str("Optional dispute reason")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String =
        subscriptionRequest(route, input, ctx, "dispute", "Dispute subscription", "This only requests a dispute through the server policy gate and an approved remote browser job; nothing is submitted without approval.")
}

private suspend fun subscriptionRequest(route: ServerRoute, input: JSONObject, ctx: ToolContext, kind: String, label: String, prompt: String): String {
    val id = input.optString("id").trim(); if (id.isBlank()) return "invalid_input: id is required."
    val answer = ctx.ask("APPROVAL|$label $id|$prompt", listOf("Approve", "Decline"))
    if (answer != "Approve") return if (answer == null) "approval_required: no interactive answer in a background run." else "policy_denied: the user declined."
    val path = "/subscriptions/${URLEncoder.encode(id, "UTF-8")}/$kind"
    val body = JSONObject().put("idempotencyKey", "$kind-$id").put("kind", kind)
    input.optString("reason").takeIf { it.isNotBlank() }?.let { body.put("reason", it) }
    val first = route.call("POST", path, body)
    val parsed = runCatching { JSONObject(first) }.getOrNull() ?: return first
    if (!parsed.optBoolean("approvalRequired", false)) return first
    val approvalId = parsed.optString("approvalId").trim()
    if (approvalId.isBlank()) return first
    val responded = route.respondApproval(approvalId, "approve")
    if (responded.isFailure) return "approval_failed: ${responded.exceptionOrNull()?.message ?: "could not answer approval"}"
    val retry = JSONObject(body.toString()).put("grantId", approvalId)
    parsed.optString("actionHash").takeIf { it.isNotBlank() }?.let { retry.put("approvedActionHash", it) }
    return route.call("POST", path, retry)
}

class ObligationListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("obligation_list", "List obligations (trial, renewal, warranty) with due dates, source and confidence.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/obligations")
}

class ObligationAckTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("obligation_ack", "Acknowledge one obligation as handled (idempotent).",
        schema(listOf("id"), "id" to str("Obligation id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/obligations/${URLEncoder.encode(input.optString("id"), "UTF-8")}/ack")
}

class ObligationSnoozeTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("obligation_snooze", "Snooze one obligation until a later time (idempotent).",
        schema(listOf("id", "until"), "id" to str("Obligation id"), "until" to str("ISO date/time to snooze until")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/obligations/${URLEncoder.encode(input.optString("id"), "UTF-8")}/snooze", JSONObject().put("until", input.optString("until")))
}
