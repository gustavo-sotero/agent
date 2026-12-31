package com.past9.phoneaos.policy

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.ZonedDateTime

/**
 * Daily policy usage counters persisted beside the policy document. Caps are evaluated before a gated action runs
 * (jobs_per_day checks "already done today", money/tokens/messages check "already spent"), then the counters are
 * incremented once the action is allowed or approved. They reset when the local day changes.
 */
class PolicyUsageMeter(private val settings: SettingsStore, private val clock: () -> ZonedDateTime = { ZonedDateTime.now() }) {
    private fun today(): String = clock().toLocalDate().toString()

    private fun root(): JSONObject {
        val day = today()
        val o = runCatching { JSONObject(settings.extra(KEY) ?: "{}") }.getOrElse { JSONObject() }
        if (o.optString("day") != day) return JSONObject().put("day", day).put("tools", JSONObject())
        if (!o.has("tools")) o.put("tools", JSONObject())
        return o
    }

    @Synchronized fun usage(tool: String): PolicyUsage {
        val t = root().optJSONObject("tools")?.optJSONObject(tool) ?: return PolicyUsage()
        return PolicyUsage(
            moneyCents = t.optInt("moneyCents"),
            tokens = t.optInt("tokens"),
            messages = t.optInt("messages"),
            jobsToday = t.optInt("jobsToday"),
        )
    }

    @Synchronized fun record(tool: String, input: JSONObject) {
        val o = root()
        val tools = o.optJSONObject("tools") ?: JSONObject().also { o.put("tools", it) }
        val t = tools.optJSONObject(tool) ?: JSONObject().also { tools.put(tool, it) }
        t.put("moneyCents", t.optInt("moneyCents") + moneyCents(input))
        t.put("tokens", t.optInt("tokens") + tokens(input))
        t.put("messages", t.optInt("messages") + messages(tool, input))
        t.put("jobsToday", t.optInt("jobsToday") + 1)
        settings.setExtra(KEY, o.toString())
    }

    @Synchronized fun setUsage(tool: String, usage: PolicyUsage) {
        val o = root()
        val tools = o.optJSONObject("tools") ?: JSONObject().also { o.put("tools", it) }
        tools.put(tool, JSONObject().put("moneyCents", usage.moneyCents).put("tokens", usage.tokens)
            .put("messages", usage.messages).put("jobsToday", usage.jobsToday))
        settings.setExtra(KEY, o.toString())
    }

    /** Usage including what this action would add, so caps are checked before overspending. Jobs check prior count. */
    fun projected(tool: String, input: JSONObject): PolicyUsage {
        val u = usage(tool)
        return PolicyUsage(u.moneyCents + moneyCents(input), u.tokens + tokens(input), u.messages + messages(tool, input), u.jobsToday)
    }

    private fun longValue(input: JSONObject, keys: List<String>): Int {
        for (k in keys) {
            if (!input.has(k)) continue
            val v = input.opt(k)
            val n = when (v) {
                is Number -> v.toLong()
                is String -> v.trim().toLongOrNull()
                else -> null
            }
            if (n != null && n > 0) return n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        return 0
    }

    private fun moneyCents(input: JSONObject): Int = longValue(input, listOf("amount_cents", "amountCents", "price_cents", "priceCents", "money_cents", "moneyCents", "total_cents", "totalCents"))
    private fun tokens(input: JSONObject): Int = longValue(input, listOf("tokens", "token_count", "tokenCount"))

    private fun messages(tool: String, input: JSONObject): Int {
        val action = input.optString("action").lowercase()
        val t = tool.lowercase()
        val sending = Regex("(^|_)(send|message|email|sms|notify|post|reply|invite|publish)(_|$)").containsMatchIn(t) ||
            action in setOf("send", "message", "email", "sms", "notify", "post", "reply", "invite", "publish")
        return if (sending) 1 else 0
    }

    private companion object { const val KEY = "autonomy_usage" }
}

/**
 * Central local policy enforcement used by the agent's tool wrappers and background runs. Pause flags win first
 * (global, scope/target, tool), then the policy document decides. With no matching rule, actions are allowed so the
 * agent works autonomously by default; explicit ask/deny rules still prompt, refuse or (in background runs) record a
 * pending approval instead of silently running. Fail closed on parse errors and unreadable policy.
 */
class PolicyEnforcer(
    private val settings: SettingsStore,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
    val meter: PolicyUsageMeter = PolicyUsageMeter(settings, clock),
    private val audit: suspend (tool: String, decision: String, code: String, message: String, rule: String?, scope: String, target: String?) -> Unit = { _, _, _, _, _, _, _ -> },
) {
    private val store = PolicyStore(settings)
    private val gate = PolicyGate(store, clock)
    private val approvals = ApprovalStore(settings)

    suspend fun check(
        tool: String,
        input: JSONObject,
        ctx: ToolContext,
        scope: String,
        target: String?,
        routineName: String? = null,
        pausedAliases: List<Pair<String, String>> = emptyList(),
        controlExempt: Boolean = true,
        interactive: Boolean = true,
    ): String? {
        if (controlExempt && tool in CONTROL_TOOLS) return null

        // Parse errors fail closed: a corrupted policy must not silently become "no rules".
        val parsed = PolicyModel.parse(store.rawJson())
        if (parsed is PolicyModel.Parsed.Invalid) {
            val msg = "${parsed.code}: ${parsed.message}"
            notifyAudit(tool, "deny", "invalid_policy", msg, null, scope, target)
            return refusal("invalid_policy", "The autonomy policy could not be read; the action was refused. $msg", tool, null, scope, target)
        }
        val doc = (parsed as PolicyModel.Parsed.Ok).doc

        // Kill switch flags: global, this scope/target, any alias (routine name, main agent for helpers), and the tool.
        val kill = when {
            store.paused("global") -> "The agent is paused."
            target != null && store.paused(scope, target) -> "That $scope is paused."
            pausedAliases.any { (s, id) -> store.paused(s, id) } -> "That $scope is paused."
            routineName != null && store.paused("routine", routineName) -> "That routine is paused."
            store.paused("tool", tool) -> "That tool is paused."
            else -> null
        }
        if (kill != null) {
            notifyAudit(tool, "deny", "kill_switch", kill, "kill_switch", scope, target)
            return refusal("kill_switch", kill, tool, "kill_switch", scope, target)
        }
        // Default-allow evaluation happens in PolicyModel; no shortcut is needed here.
        val action = input.optString("action").trim()
        val req = PolicyRequest(tool = tool, action = action, scope = scope, target = target, external = externalTool(tool))
        val outcome = gate.check(req, meter.projected(tool, input))
        return when (outcome.decision) {
            "allow" -> {
                meter.record(tool, input)
                null
            }
            "deny" -> {
                val code = when {
                    outcome.ruleId == "kill_switch" -> "kill_switch"
                    outcome.reason.startsWith("Limit exceeded", true) -> "limit_exceeded"
                    outcome.reason.startsWith("Quiet hours", true) -> "quiet_hours"
                    else -> "policy_denied"
                }
                notifyAudit(tool, "deny", code, outcome.reason, outcome.ruleId, scope, target)
                refusal(code, outcome.reason, tool, outcome.ruleId, scope, target)
            }
            else -> askForApproval(tool, input, ctx, req, outcome, scope, target, interactive)
        }
    }

    private suspend fun askForApproval(
        tool: String,
        input: JSONObject,
        ctx: ToolContext,
        req: PolicyRequest,
        outcome: PolicyOutcome,
        scope: String,
        target: String?,
        interactive: Boolean,
    ): String? {
        val safe = approvals.redacted(input)
        val summary = safe.toString().let { if (it.length > 400) it.take(400) + "…" else it }
        val created = approvals.create(tool, safe, outcome.approvalTtlS)
        val prompt = "APPROVAL|Autonomy policy asks before $tool|$summary"
        val answer = if (!interactive) null else try {
            ctx.ask(prompt, listOf("Approve", "Decline"))
        } catch (e: CancellationException) { throw e }
        if (answer == null) {
            val pending = created.getOrNull()?.let { " Pending approval ${it.id}." } ?: ""
            val msg = "The autonomy policy requires the user's approval before $tool; nobody is available to answer in this run.$pending"
            notifyAudit(tool, "ask", "approval_required", msg, outcome.ruleId, scope, target)
            return refusal("approval_required", msg, tool, outcome.ruleId, scope, target)
        }
        val rec = created.getOrNull()
        if (answer != "Approve") {
            rec?.let { runCatching { approvals.respond(it.id, "deny") } }
            val msg = "The user declined to approve $tool."
            notifyAudit(tool, "ask", "policy_denied", msg, outcome.ruleId, scope, target)
            return refusal("policy_denied", msg, tool, outcome.ruleId, scope, target)
        }
        if (rec != null) {
            val responded = approvals.respond(rec.id, "approve")
            if (responded.isFailure) {
                val msg = responded.exceptionOrNull()?.message ?: "approval_expired: approval expired"
                notifyAudit(tool, "ask", "approval_expired", msg, outcome.ruleId, scope, target)
                return refusal("approval_expired", msg, tool, outcome.ruleId, scope, target)
            }
            if (!approvals.consume(rec.id, safe)) {
                val msg = "approval_expired: the grant could not be consumed (expired or already used)."
                notifyAudit(tool, "ask", "approval_expired", msg, outcome.ruleId, scope, target)
                return refusal("approval_expired", msg, tool, outcome.ruleId, scope, target)
            }
        }
        notifyAudit(tool, "approved", "allowed", outcome.reason, outcome.ruleId, scope, target)
        meter.record(tool, input)
        return null
    }

    private suspend fun notifyAudit(tool: String, decision: String, code: String, message: String, rule: String?, scope: String, target: String?) {
        try {
            audit(tool, decision, code, message, rule, scope, target)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Auditing must never change the policy outcome.
        }
    }

    private fun externalTool(tool: String): Boolean = tool !in INTERNAL_TOOLS

    companion object {
        /** Policy management tools stay callable while the kill switch is on (so the user can resume/approve). */
        val CONTROL_TOOLS = setOf(
            "policy_get", "policy_set", "agent_pause", "agent_resume",
            "approval_list", "approval_respond", "activity_report",
        )

        private val INTERNAL_TOOLS = setOf(
            "now", "memory_search", "memory_get", "memory_save", "memory_update", "task_list", "task_add", "task_update", "task_delete",
            "goal_create", "goal_update", "goal_delete", "skill_find", "skill_read", "skill_save", "ask_user", "notify_user", "report",
        )

        /**
         * Classification allowlist of tools with no side effects on the user's accounts, files, money or other people.
         * The default is autonomous for every tool; this list documents the read-only subset and drives parity checks.
         * Explicit policy deny/ask rules still apply to these read-only tools.
         */
        val READ_ONLY_TOOLS = setOf(
            // Local computation and display: no account, file, money or third-party side effects.
            "now", "time_until", "web_search", "web_fetch", "ask_user", "request_api_key", "notify_user", "report",
            "voice_note", "send_file", "selfcheck_ping", "phone_logs",
            // Internal orchestration/coordination tools have no external effect themselves; any work they hand
            // off still runs behind the policy gate, and agent_unpin asks its own explicit user confirmation.
            "delegate", "escalation_triage", "request_approval", "browser_handoff", "agent_pin", "agent_unpin",
            "helpers_status", "agents_pinned",
            // Browser reads and local screen/device reads (tools with their own consent prompt keep that prompt).
            "browser_read", "browser_look", "site_catalog", "phone_files",
            "screen_status", "screen_look", "screen_wait", "screen_skill_list",
            "files_pick", "location_get", "phone_location", "photos_recent",
            "android_apps", "apps_connected", "apps_find_tools", "notifications_read", "notifications_wait_code",
            // Settings/status and planning/proposal reads or cards.
            "settings_status", "open_settings", "task_breakdown", "plan_day", "plan_show",
            "card_guide", "card_list", "card_show", "webapp_guide", "webapp_list",
            // Local memory, tasks, calendar, routines, habits, focus, cards and settings:
            "memory_search", "memory_get", "task_list", "calendar_read",
            "skill_find", "skill_read", "routine_list", "wake_list", "workflow_list",
            "habit_list", "focus_status", "webhook_list",
            // Server/connections reads.
            "browser_session_list", "channel_list", "channel_status",
            "library_get", "library_search", "library_share_list",
            "mail_identity_get", "mail_inbox", "mail_thread_list", "mail_thread_get", "mail_draft_list",
            "watch_topic_list", "watch_topic_evidence", "receipt_list", "receipt_get",
            "subscription_list", "obligation_list", "policy_get", "approval_list", "activity_report",
            "connection_list", "mcp_client_list", "mcp_server_list", "mcp_token_list", "vault_item_list", "vault_local_list",
            "room_list", "room_get", "meeting_get", "crm_deal_list", "crm_pipeline_summary",
            // Local lists, people, places, inbox, machines and PayPal read-only queries.
            "list_lists", "list_items", "person_list", "person_get", "place_list", "geofence_list", "inbox_list",
            "machine_list", "machine_job_status", "machine_handoff_status",
            "paypal_get_invoice", "paypal_list_invoices", "paypal_get_order", "paypal_list_transactions", "paypal_recent",
        )

        fun isReadOnlyTool(tool: String): Boolean = tool in READ_ONLY_TOOLS

        fun refusal(code: String, message: String, tool: String? = null, rule: String? = null, scope: String? = null, target: String? = null): String {
            val err = JSONObject().put("code", code).put("message", message)
            if (tool != null) err.put("tool", tool)
            if (rule != null) err.put("rule", rule)
            if (scope != null) err.put("scope", scope)
            if (target != null) err.put("target", target)
            return JSONObject().put("ok", false).put("denied", true).put("error", err).toString()
        }
    }
}

/** Wraps one tool so every call from any agent path (loop, MCP/subscription, routine, helper) passes the policy gate. */
class PolicyGuardedTool(private val inner: Tool, private val enforcer: PolicyEnforcer) : Tool {
    override val spec = inner.spec
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val routineId = ctx.policyRoutineId
        val isRoutine = routineId != null || ctx.agentLabel == "routine"
        val scope = if (isRoutine) "routine" else "agent"
        val target = if (isRoutine) routineId?.toString() ?: ctx.policyTarget else ctx.policyTarget
        val aliases = buildList {
            if (isRoutine) {
                ctx.policyRoutineName?.let { add("routine" to it) }
            } else if (target != null && target != "main") {
                add("agent" to "main")
            }
        }
        return enforcer.check(spec.name, input, ctx, scope, target, ctx.policyRoutineName, aliases) ?: inner.run(input, ctx)
    }
}
