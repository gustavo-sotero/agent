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
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerException
import com.past9.phoneaos.server.ServerLink
import org.json.JSONArray
import org.json.JSONObject

private fun serverTarget(server: ServerLink?): Pair<String, String>? {
    if (server?.configured != true) return null
    return (server.url ?: return null) to (server.token ?: return null)
}

/** Pushes the app-owned policy with optimistic concurrency (If-Match on the server's current version). */
object ServerPolicySync {
    suspend fun push(link: ServerLink, doc: PolicyDocument, client: ServerClient = ServerClient()): String {
        if (!link.configured) return "not_configured"
        val base = link.url ?: return "not_configured"
        val token = link.token ?: return "not_configured"
        return try {
            val remote = client.getPolicy(base, token)
            val remoteVersion = remote.optInt("version", 0)
            val rules = PolicyStore.toJson(doc).optJSONArray("rules") ?: JSONArray()
            val saved = client.putPolicy(base, token, remoteVersion + 1, rules, remoteVersion)
            "synced:${saved.optInt("version", remoteVersion + 1)}"
        } catch (e: ServerException) {
            if (e.code.contains("conflict")) "conflict: ${e.message}" else "server_error: ${e.code}: ${e.message}"
        } catch (e: Exception) {
            "server_unavailable: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}

/** Reads the app-owned autonomy policy and pause flags. Available offline; never changes anything. */
class PolicyGetTool(private val store: PolicyStore, private val server: ServerLink? = null, private val client: ServerClient = ServerClient()) : Tool {
    override val spec = ToolSpec("policy_get", "Read the autonomy policy (allow/ask/deny rules, caps, quiet hours, approval TTL) and which scopes are paused. Local and read-only; also reports the server policy when connected.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val out = JSONObject()
            .put("policy", JSONObject(store.rawJson()))
            .put("paused", JSONObject().put("global", store.paused("global")))
        val target = serverTarget(server)
        if (target != null) {
            val (base, token) = target
            val remote = runCatching { client.getPolicy(base, token) }
            out.put("server", remote.getOrNull() ?: JSONObject().put("error", remote.exceptionOrNull()?.message ?: "unavailable"))
        } else out.put("server", JSONObject().put("status", "not_configured"))
        return out.toString()
    }
}

/** Validates and writes the autonomy policy after explicit user confirmation; the model can never self-approve. */
class PolicySetTool(private val store: PolicyStore, private val push: (suspend (PolicyDocument) -> String)? = null) : Tool {
    override val spec = ToolSpec("policy_set", "Change the autonomy policy (rules with scope, tool, action, decision allow/ask/deny, limits, quiet_hours, approval_ttl_s). Requires the user's explicit approval; a version conflict is reported, never overwritten silently.",
        schema(listOf("policy"), "policy" to str("Full policy JSON object {version?, rules:[...]}"), "expected_version" to str("Optional expected current version; mismatch returns conflict")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = input.optString("policy").ifBlank { return "invalid_input: policy JSON is required." }
        val expected = input.optString("expected_version").toIntOrNull()
        val parsed = PolicyModel.parse(raw)
        if (parsed is PolicyModel.Parsed.Invalid) return "${parsed.code}: ${parsed.message}"
        val doc = (parsed as PolicyModel.Parsed.Ok).doc
        if (expected != null && store.document().version != expected) return "conflict: the policy changed; read policy_get and try again."
        val ok = ctx.ask("APPROVAL|Change autonomy policy|Version ${doc.version} with ${doc.rules.size} rule(s).", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run; policy unchanged." else "policy_denied: the user declined the policy change."
        val next = PolicyDocument(doc.version.coerceAtLeast(store.document().version + 1), doc.rules.toList())
        val saved = store.save(PolicyStore.toJson(next).toString(), expectedVersion = expected)
        if (saved.isFailure) return saved.exceptionOrNull()?.message ?: "invalid_policy"
        val pushed = push?.invoke(next)
        return JSONObject().put("saved", true).put("version", next.version).put("server", pushed ?: "not_configured").toString()
    }
}

class ApprovalListTool(
    private val approvals: ApprovalStore,
    private val server: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
) : Tool {
    override val spec = ToolSpec("approval_list", "List pending or decided approvals with their exact redacted action, locally and on the connected server. Never returns tokens or secrets.",
        schema(emptyList(), "state" to enumOf("Filter by state", "pending", "approved", "denied", "expired", "consumed")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val state = input.optString("state").takeIf { it.isNotBlank() }
        val arr = JSONArray()
        approvals.list(state).forEach { a ->
            arr.put(JSONObject().put("id", a.id).put("tool", a.tool).put("action", a.action).put("state", a.state)
                .put("expiresAt", a.expiresAt).put("source", "local"))
        }
        val out = JSONObject().put("approvals", arr)
        val target = serverTarget(server)
        if (target != null) {
            val (base, token) = target
            val remote = runCatching { client.approvals(base, token, state) }
            val list = remote.getOrNull()?.optJSONArray("approvals")
            if (list != null) {
                for (i in 0 until list.length()) {
                    val o = list.optJSONObject(i) ?: continue
                    arr.put(JSONObject().put("id", o.optString("id")).put("tool", o.optString("tool"))
                        .put("action", o.optString("action")).put("state", o.optString("state"))
                        .put("scope", o.optString("scope")).put("expiresAt", o.optLong("expires_at"))
                        .put("source", "server"))
                }
            } else out.put("serverError", remote.exceptionOrNull()?.message ?: "unavailable")
        }
        return out.toString()
    }
}

class ApprovalRespondTool(
    private val approvals: ApprovalStore,
    private val server: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
) : Tool {
    override val spec = ToolSpec("approval_respond", "Approve or deny one pending approval by id, locally or on the connected server. Needs the user's explicit answer; expired or already-decided approvals never execute.",
        schema(listOf("id", "decision"), "id" to str("Approval id"), "decision" to enumOf("Decision", "approve", "deny")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.optString("id"); val decision = input.optString("decision")
        val ok = ctx.ask("APPROVAL|Respond to approval $id|Decision: $decision", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "The user did not confirm."
        val local = approvals.list().firstOrNull { it.id == id }
        if (local != null) {
            val r = approvals.respond(id, decision)
            return r.fold({ JSONObject().put("id", it.id).put("state", it.state).put("source", "local").toString() }, { it.message ?: "error" })
        }
        val target = serverTarget(server)
        if (target != null) {
            val (base, token) = target
            return try {
                val res = client.respondApproval(base, token, id, decision)
                val approval = res.optJSONObject("approval")
                JSONObject().put("id", id).put("state", approval?.optString("state") ?: "recorded")
                    .put("decision", res.optJSONObject("verdict")?.optString("decision") ?: decision)
                    .put("source", "server").toString()
            } catch (e: ServerException) { "server_error: ${e.code}: ${e.message}" }
        }
        return approvals.respond(id, decision).fold({ it.state }, { it.message ?: "error" })
    }
}

class AgentPauseTool(
    private val store: PolicyStore,
    private val server: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
) : Tool {
    override val spec = ToolSpec("agent_pause", "Immediately pause the agent globally, or one scope (agent, routine, tool) by id, locally and on the connected server. Kill switch is checked outside the model; needs user confirmation.",
        schema(listOf("scope"), "scope" to enumOf("What to pause", "global", "agent", "routine", "tool"), "id" to str("Scope id when not global")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val scope = input.optString("scope").ifBlank { "global" }
        if (scope !in setOf("global", "agent", "routine", "tool")) return "invalid_input: unknown scope."
        val id = input.optString("id").takeIf { it.isNotBlank() }
        val ok = ctx.ask("APPROVAL|Pause $scope${id?.let { " $it" } ?: ""}|The agent will stop starting work in this scope.", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "The user declined."
        store.pause(scope, id)
        val out = JSONObject().put("paused", scope).put("id", id ?: "")
        val target = serverTarget(server)
        if (target != null) {
            val (base, token) = target
            out.put("server", when {
                scope == "global" || (scope in setOf("agent", "routine") && id != null) ->
                    runCatching { client.pause(base, token, scope, id); "paused" }.getOrElse {
                        val e = it as? ServerException
                        e?.let { se -> "server_error: ${se.code}: ${se.message}" } ?: "server_unavailable: ${it.message}"
                    }
                else -> "unsupported_scope: $scope is enforced on the phone"
            })
        }
        return out.toString()
    }
}

class AgentResumeTool(
    private val store: PolicyStore,
    private val server: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
) : Tool {
    override val spec = ToolSpec("agent_resume", "Resume a paused scope locally and on the connected server after the user's confirmation; resume is audited.",
        schema(listOf("scope"), "scope" to enumOf("What to resume", "global", "agent", "routine", "tool"), "id" to str("Scope id when not global")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val scope = input.optString("scope").ifBlank { "global" }
        if (scope !in setOf("global", "agent", "routine", "tool")) return "invalid_input: unknown scope."
        val id = input.optString("id").takeIf { it.isNotBlank() }
        val ok = ctx.ask("APPROVAL|Resume $scope${id?.let { " $it" } ?: ""}|The agent may start work in this scope again.", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "The user declined."
        store.resume(scope, id)
        val out = JSONObject().put("resumed", scope).put("id", id ?: "")
        val target = serverTarget(server)
        if (target != null) {
            val (base, token) = target
            out.put("server", when {
                scope == "global" || (scope in setOf("agent", "routine") && id != null) ->
                    runCatching { client.resume(base, token, scope, id); "resumed" }.getOrElse {
                        val e = it as? ServerException
                        e?.let { se -> "server_error: ${se.code}: ${se.message}" } ?: "server_unavailable: ${it.message}"
                    }
                else -> "unsupported_scope: $scope is enforced on the phone"
            })
        }
        return out.toString()
    }
}

class ActivityReportTool(
    private val store: PolicyStore,
    private val gate: PolicyGate,
    private val server: ServerLink? = null,
    private val client: ServerClient = ServerClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : Tool {
    override val spec = ToolSpec("activity_report", "Report the local autonomy state (policy version, paused scopes, gate decision) and the connected server's weekly activity summary (no secrets).",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val p = PolicyStore.toJson(store.document())
        val out = JSONObject().put("policyVersion", p.optInt("version")).put("rules", p.optJSONArray("rules")?.length() ?: 0)
            .put("paused", store.paused("global")).put("gate", gate.check(PolicyRequest("activity_report", "read", external = false)).decision)
        val target = serverTarget(server)
        if (target != null) {
            val (base, token) = target
            val to = clock()
            val from = to - 7L * 24 * 60 * 60 * 1000
            val res = runCatching { client.activity(base, token, from, to) }
            out.put("server", res.getOrNull() ?: JSONObject().put("error", res.exceptionOrNull()?.message ?: "unavailable"))
        } else out.put("server", JSONObject().put("status", "not_configured"))
        return out.toString()
    }
}
