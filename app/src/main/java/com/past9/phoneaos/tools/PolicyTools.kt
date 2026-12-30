package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.policy.ApprovalStore
import com.past9.phoneaos.policy.PolicyDocument
import com.past9.phoneaos.policy.PolicyGate
import com.past9.phoneaos.policy.PolicyModel
import com.past9.phoneaos.policy.PolicyRequest
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.policy.ServerApprovals
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.vaultgate.BiometricGate
import org.json.JSONArray
import org.json.JSONObject

/** Reads the app-owned autonomy policy and pause flags. Available offline; never changes anything. */
class PolicyGetTool(private val store: PolicyStore) : Tool {
    override val spec = ToolSpec("policy_get", "Read the autonomy policy (allow/ask/deny rules, caps, quiet hours, approval TTL) and which scopes are paused. Local and read-only.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = JSONObject()
        .put("policy", JSONObject(store.rawJson()))
        .put("paused", store.pausedJson())
        .toString()
}

/** Validates and writes the autonomy policy after explicit user confirmation; the model can never self-approve. */
class PolicySetTool(private val store: PolicyStore, private val push: (suspend (PolicyDocument) -> String)? = null, private val gate: BiometricGate = BiometricGate.Unavailable) : Tool {
    override val spec = ToolSpec("policy_set", "Change the autonomy policy (rules with scope, tool, action, decision allow/ask/deny, limits, quiet_hours, approval_ttl_s). Requires the user's explicit approval and local platform confirmation; a version conflict is reported, never overwritten silently.",
        schema(listOf("policy"), "policy" to str("Full policy JSON object {version?, rules:[...]}"), "expected_version" to str("Optional expected current version; mismatch returns conflict")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = input.optString("policy").ifBlank { return "invalid_input: policy JSON is required." }
        val expected = input.optString("expected_version").toIntOrNull()
        val parsed = PolicyModel.parse(raw)
        if (parsed is PolicyModel.Parsed.Invalid) return "${parsed.code}: ${parsed.message}"
        val doc = (parsed as PolicyModel.Parsed.Ok).doc
        if (expected != null && store.document().version != expected) return "conflict: the policy changed; read policy_get and try again."
        highRiskConfirmed(
            gate,
            "APPROVAL|Change autonomy policy|Version ${doc.version} with ${doc.rules.size} rule(s).",
            listOf("Approve", "Decline"),
            "Change autonomy policy",
            listOf("Policy version ${doc.version} with ${doc.rules.size} rule(s)."),
            ctx,
        )?.let { return "$it Policy unchanged." }
        val next = PolicyDocument(doc.version.coerceAtLeast(store.document().version + 1), doc.rules.toList())
        val saved = store.save(PolicyStore.toJson(next).toString(), expectedVersion = expected)
        if (saved.isFailure) return saved.exceptionOrNull()?.message ?: "invalid_policy"
        val pushed = push?.invoke(next)
        return JSONObject().put("saved", true).put("version", next.version).put("server", pushed ?: "not_configured").toString()
    }
}

class ApprovalListTool(
    private val approvals: ApprovalStore,
    private val serverLink: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
) : Tool {
    override val spec = ToolSpec("approval_list", "List pending or decided approvals (local and, when linked, the personal server) with their exact redacted action and source. Never returns tokens or secrets.",
        schema(emptyList(), "state" to enumOf("Filter by state", "pending", "approved", "denied", "expired", "consumed")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val state = input.optString("state").takeIf { it.isNotBlank() }
        val arr = JSONArray()
        approvals.list(state).forEach { a -> arr.put(approvalJson(a)) }
        val out = JSONObject().put("approvals", arr)
        val link = serverLink
        if (link?.configured == true) {
            runCatching { ServerApprovals.list(link, client, state) }.fold(
                { list -> list.forEach { arr.put(approvalJson(it)) } },
                { e -> out.put("serverError", e.message ?: "server_approvals_unavailable") },
            )
        }
        return out.toString()
    }

    private fun approvalJson(a: ApprovalStore.Approval): JSONObject = JSONObject()
        .put("id", a.id).put("tool", a.tool).put("action", a.action).put("state", a.state)
        .put("expiresAt", a.expiresAt).put("source", a.source)
}

class ApprovalRespondTool(
    private val approvals: ApprovalStore,
    private val serverLink: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
) : Tool {
    override val spec = ToolSpec("approval_respond", "Approve or deny one pending approval by id (local first, otherwise the linked personal server). Needs the user's explicit answer; expired or already-decided approvals never execute.",
        schema(listOf("id", "decision"), "id" to str("Approval id"), "decision" to enumOf("Decision", "approve", "deny")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("id"); val decision = input.optString("decision")
        if (id.isBlank()) return "invalid_input: id is required."
        if (decision != "approve" && decision != "deny") return "invalid_input: decision must be approve or deny."
        val ok = ctx.ask("APPROVAL|Respond to approval $id|Decision: $decision", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "The user did not confirm."
        val local = approvals.respond(id, decision)
        if (local.isSuccess) {
            val a = local.getOrThrow()
            return JSONObject().put("id", a.id).put("state", a.state).put("source", a.source).toString()
        }
        val message = local.exceptionOrNull()?.message ?: "error"
        // Only an id unknown locally may be delegated to the personal server; an expired/already-decided local
        // approval must stay a local failure instead of being looked up remotely.
        val link = serverLink
        if (link?.configured == true && message.startsWith("not_found")) {
            return runCatching { ServerApprovals.respond(link, id, decision, client).toString() }
                .getOrElse { e -> e.message ?: "server_approvals_unavailable" }
        }
        return message
    }
}

class AgentPauseTool(
    private val store: PolicyStore,
    private val sync: (suspend (String, String?, Boolean) -> String)? = null,
    private val gate: BiometricGate = BiometricGate.Unavailable,
) : Tool {
    override val spec = ToolSpec("agent_pause", "Immediately pause the agent globally, or one scope (agent, routine, tool) by id. Kill switch is checked outside the model; needs user confirmation and local platform confirmation.",
        schema(listOf("scope"), "scope" to enumOf("What to pause", "global", "agent", "routine", "tool"), "id" to str("Scope id when not global")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val scope = input.optString("scope").ifBlank { "global" }
        if (scope !in setOf("global", "agent", "routine", "tool")) return "invalid_input: unknown scope."
        val id = input.optString("id").takeIf { it.isNotBlank() }
        highRiskConfirmed(
            gate,
            "APPROVAL|Pause $scope${id?.let { " $it" } ?: ""}|The agent will stop starting work in this scope.",
            listOf("Approve", "Decline"),
            "Pause agent scope",
            listOf("Pause $scope${id?.let { " $it" } ?: ""}."),
            ctx,
        )?.let { return it }
        store.pause(scope, id)
        val server = sync?.invoke(scope, id, true)
        return JSONObject().put("paused", scope).put("id", id ?: "").apply { if (server != null) put("server", server) }.toString()
    }
}

class AgentResumeTool(
    private val store: PolicyStore,
    private val sync: (suspend (String, String?, Boolean) -> String)? = null,
    private val gate: BiometricGate = BiometricGate.Unavailable,
) : Tool {
    override val spec = ToolSpec("agent_resume", "Resume a paused scope after the user's confirmation and local platform confirmation; resume is audited.",
        schema(listOf("scope"), "scope" to enumOf("What to resume", "global", "agent", "routine", "tool"), "id" to str("Scope id when not global")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val scope = input.optString("scope").ifBlank { "global" }
        if (scope !in setOf("global", "agent", "routine", "tool")) return "invalid_input: unknown scope."
        val id = input.optString("id").takeIf { it.isNotBlank() }
        highRiskConfirmed(
            gate,
            "APPROVAL|Resume $scope${id?.let { " $it" } ?: ""}|The agent may start work in this scope again.",
            listOf("Approve", "Decline"),
            "Resume agent scope",
            listOf("Resume $scope${id?.let { " $it" } ?: ""}."),
            ctx,
        )?.let { return it }
        store.resume(scope, id)
        val server = sync?.invoke(scope, id, false)
        return JSONObject().put("resumed", scope).put("id", id ?: "").apply { if (server != null) put("server", server) }.toString()
    }
}

class ActivityReportTool(
    private val store: PolicyStore,
    private val gate: PolicyGate,
    private val localWeekly: (suspend () -> JSONObject)? = null,
    private val serverActivity: (suspend () -> JSONObject?)? = null,
    private val serverLink: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
) : Tool {
    override val spec = ToolSpec("activity_report", "Report the local and linked-server autonomy state: policy version, paused scopes and a weekly summary (local AgentLog counts and server activity counts, with sources; no secrets).",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = PolicyStore.toJson(store.document())
        val out = JSONObject().put("policyVersion", p.optInt("version")).put("rules", p.optJSONArray("rules")?.length() ?: 0)
            .put("paused", store.pausedJson()).put("gate", gate.check(PolicyRequest("activity_report", "read", external = false)).decision)
        val sources = JSONArray().put("local")
        runCatching { localWeekly?.invoke() }.getOrNull()?.let { out.put("local", it) }
        val fetchServer: (suspend () -> JSONObject?)? = serverActivity ?: serverLink?.takeIf { it.configured }?.let { link ->
            val now = System.currentTimeMillis()
            val block: suspend () -> JSONObject? = { client.activity(link.url!!, link.token!!, now - 7L * 24 * 60 * 60 * 1000, now) }
            block
        }
        if (fetchServer != null) {
            runCatching { fetchServer() }.fold(
                { result -> if (result != null) { out.put("server", result); sources.put("server") } },
                { e -> out.put("serverUnavailable", e.message ?: e.javaClass.simpleName) },
            )
        }
        out.put("sources", sources)
        return out.toString()
    }
}
