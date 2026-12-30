package com.past9.phoneaos.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

/**
 * Opens a server-generated OAuth authorization URL outside the model context. Production uses the system browser
 * via [AndroidUrlOpener]; tests inject a fake. The URL is never returned to the model or written to chat/logs.
 */
interface UrlOpener {
    fun open(url: String)

    companion object {
        val Unavailable: UrlOpener = object : UrlOpener {
            override fun open(url: String) = throw IllegalStateException("url_opener_unavailable")
        }
    }
}

/** Opens a validated http(s) URL with the phone's system browser. Only the OS browser sees the OAuth URL. */
class AndroidUrlOpener(private val context: Context) : UrlOpener {
    override fun open(url: String) {
        val parsed = Uri.parse(url)
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") throw IllegalArgumentException("invalid_oauth_url")
        context.startActivity(Intent(Intent.ACTION_VIEW, parsed).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun pendingConnectionId(state: String, url: String): String {
    val basis = state.ifBlank { url }
    val digest = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray(Charsets.UTF_8))
    return "pending-" + digest.joinToString("") { "%02x".format(it) }.take(12)
}

/** Client-side room cap so the app refuses an over-cap add before touching the server. */
object RoomLimits {
    const val MAX_AGENTS = 4

    /** Agent count from a room JSON (top-level or nested under "room"/"data"); null for errors/unparseable. */
    fun agentCount(raw: String): Int? {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (obj.has("error")) return null
        val arr = obj.optJSONArray("agents")
            ?: obj.optJSONObject("room")?.optJSONArray("agents")
            ?: obj.optJSONObject("data")?.optJSONArray("agents")
            ?: return 0
        return arr.length()
    }
}

private fun listArg(input: JSONObject, key: String): org.json.JSONArray {
    input.optJSONArray(key)?.let { return it }
    val arr = org.json.JSONArray()
    input.optString(key).split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
    return arr
}

class ConnectionListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("connection_list", "List OAuth connections on the personal server (provider, scopes, status); tokens are never shown to the model or app.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/connections")
}

class ConnectionBeginTool(private val route: ServerRoute, private val opener: UrlOpener = UrlOpener.Unavailable) : Tool {
    override val spec = ToolSpec("connection_begin", "Start connecting an OAuth provider: the server generates a signed single-use OAuth URL with PKCE and the phone opens it in the system browser. Only a connection id and status are returned to the model; the URL and tokens are never shown in chat.",
        schema(listOf("provider"), "provider" to str("Provider name, e.g. google or github"), "scopes" to str("Comma-separated scopes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = route.call("POST", "/oauth/connections/start",
            JSONObject().put("provider", input.optString("provider")).put("scopes", listArg(input, "scopes")))
        if (!raw.trimStart().startsWith("{")) return raw
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
            ?: return JSONObject().put("status", "failed").put("error", "invalid_response").put("retryable", true).toString()
        if (parsed.has("error")) {
            val code = parsed.optJSONObject("error")?.optString("code")?.takeIf { it.isNotBlank() } ?: "oauth_start_failed"
            val retryable = code in setOf("rate_limited", "network_error") || code.startsWith("http_5")
            return JSONObject().put("status", "failed").put("error", code).put("retryable", retryable).toString()
        }
        val url = parsed.optString("authorizationUrl").ifBlank { parsed.optString("url") }.trim()
        val scheme = runCatching { java.net.URI(url).scheme?.lowercase() }.getOrNull()
        if (scheme != "https" && scheme != "http") {
            return JSONObject().put("status", "failed").put("error", "invalid_response").put("retryable", true).toString()
        }
        val connectionId = parsed.optString("connectionId").trim()
            .ifBlank { parsed.optString("id").trim() }
            .ifBlank { pendingConnectionId(parsed.optString("state"), url) }
        val opened = runCatching { opener.open(url) }
        return if (opened.isSuccess) {
            JSONObject().put("connectionId", connectionId).put("status", "opened").toString()
        } else {
            // Never include the opener error message: it may echo the URL.
            JSONObject().put("connectionId", connectionId).put("status", "failed").put("retryable", true).put("error", "open_failed").toString()
        }
    }
}

class ConnectionRevokeTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("connection_revoke", "Revoke and delete one OAuth connection on the personal server (revokes the provider token too).",
        schema(listOf("id"), "id" to str("Connection id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("DELETE", "/connections/${enc(input.optString("id"))}")
}

class McpClientListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("mcp_client_list", "List external MCP clients allowed to reach the personal server hub, with scopes and last use (no raw tokens).",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/mcp/clients")
}

class McpClientAddTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("mcp_client_add", "Register an external MCP client on the personal server hub with read/write/run scopes. Remote clients never see vault, system, shell, arbitrary files or phone tools.",
        schema(listOf("name"), "name" to str("Client name"), "scopes" to str("Comma-separated read:*, write:*, run:*")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/mcp/clients", JSONObject().put("name", input.optString("name")).put("scopes", listArg(input, "scopes")))
}

class McpClientRemoveTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("mcp_client_remove", "Remove one external MCP client and revoke all its tokens (effective under a minute).",
        schema(listOf("id"), "id" to str("MCP client id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("DELETE", "/mcp/clients/${enc(input.optString("id"))}")
}

class McpTokenCreateTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("mcp_token_create", "Create a scoped bearer token for an external MCP client; plaintext is shown once for the user to copy and stored hashed.",
        schema(listOf("client_id", "scopes"), "client_id" to str("MCP client id"), "scopes" to str("Comma-separated scopes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = route.call("POST", "/mcp/clients/${enc(input.optString("client_id"))}/tokens", JSONObject().put("scopes", listArg(input, "scopes")))
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
        if (parsed.has("error")) return raw
        val rec = parsed.optJSONObject("tokenRecord")
        // Hash-only storage: never return the plaintext token or a display prefix to the model.
        return JSONObject().put("created", true)
            .put("id", rec?.optString("id") ?: parsed.optString("id"))
            .put("clientId", parsed.optString("clientId").ifBlank { rec?.optString("clientId").orEmpty() })
            .put("note", "Plaintext token is not returned to the model; reveal it once in Server > Connections.")
            .toString()
    }
}

class McpTokenListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("mcp_token_list", "List MCP client tokens (hashed metadata and last use only; raw tokens are never returned after creation).",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/mcp/tokens")
}

class McpTokenRevokeTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("mcp_token_revoke", "Revoke one MCP client token immediately.",
        schema(listOf("id"), "id" to str("Token id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("DELETE", "/mcp/tokens/${enc(input.optString("id"))}")
}

class MeetingBriefPrepareTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("meeting_brief_prepare", "Prepare a cited meeting brief from people, threads, library docs, open tasks and sentinel findings. Never joins or records a call.",
        schema(listOf("meeting_id"), "meeting_id" to str("Meeting id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/meetings/${enc(input.optString("meeting_id"))}/brief/prepare")
}

class MeetingNotesUploadTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("meeting_notes_upload", "Upload consented meeting notes as text (or reference an already uploaded notes/audio file id) for redaction/extraction. Requires explicit consent; JSON/text/file-id only, so local audio paths, multipart uploads and on-device transcription are never accepted from the model and are handled only by the app's meeting screen. Retention defaults to 30 days and deleting a transcript purges media and derivatives. Never auto-records.",
        schema(listOf("meeting_id", "consent"),
            "meeting_id" to str("Meeting id"),
            "consent" to bool("Must be true: the user consented to uploading these notes"),
            "file_id" to str("Already uploaded audio/notes file id"),
            "text" to str("Optional pasted notes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!input.optBoolean("consent", false)) return "consent_required: meeting notes need explicit consent before upload."
        if (input.has("file_path") || input.has("local_transcribe")) {
            return "unsupported_argument: meeting_notes_upload accepts only notes text or an existing file_id; local audio paths, multipart uploads and on-device transcription are handled by the app's meeting screen, not the model."
        }
        val meetingId = input.optString("meeting_id")
        val fileId = input.optString("file_id").trim()
        val text = input.optString("text")
        if (fileId.isEmpty() && text.isBlank()) return "invalid_input: text or file_id is required."
        val ok = ctx.ask("APPROVAL|Upload consented meeting notes|Meeting $meetingId. Confirm the user consented to upload these notes for transcription and extraction. Sensitive topics are redacted before any model call and retention defaults to 30 days.", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "policy_denied: the user declined uploading meeting notes."
        return route.call("POST", "/meetings/${enc(meetingId)}/notes", JSONObject().put("consent", true).put("consentAt", System.currentTimeMillis()).put("fileId", fileId).put("text", text))
    }
}

class MeetingGetTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("meeting_get", "Read a meeting's brief, searchable minutes and transcript summary (with citations and suggestions).",
        schema(listOf("meeting_id"), "meeting_id" to str("Meeting id"), "include_transcript" to bool("Include transcript")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/meetings/${enc(input.optString("meeting_id"))}")
}

class MeetingFollowupDraftTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("meeting_followup_draft", "Create a follow-up draft from meeting decisions/commitments. Never sends; user reviews recipients and approves.",
        schema(listOf("meeting_id"), "meeting_id" to str("Meeting id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/meetings/${enc(input.optString("meeting_id"))}/followup-draft")
}

class RoomCreateTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("room_create", "Create a project room with a leader and up to 4 named agents (hard cap 3-4); agents work in isolated workspaces and speak only in the room channel.",
        schema(listOf("name"), "name" to str("Room name"), "objective" to str("Goal of the room"), "budget_cents" to int("Optional budget")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val body = JSONObject().put("title", input.optString("name").ifBlank { input.optString("title") }).put("objective", input.optString("objective"))
        if (input.has("budget_cents")) body.put("budgetCents", input.optInt("budget_cents"))
        return route.call("POST", "/rooms", body)
    }
}

class RoomListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("room_list", "List project rooms with agents, step status, cost and pause state.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/rooms")
}

class RoomGetTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("room_get", "Read one room's agents, tasks, messages, files and costs.",
        schema(listOf("id"), "id" to str("Room id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("GET", "/rooms/${enc(input.optString("id"))}")
}

class RoomAgentAddTool(private val route: ServerRoute, private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable) : Tool {
    companion object { const val DEFAULT_MEMORY_SCOPE = "room" }

    override val spec = ToolSpec("room_agent_add", "Add a named specialist agent to a room; the hard cap is 4 agents and expanding memory scope, model or budget needs the user's explicit approval and local platform confirmation before any change is sent.",
        schema(listOf("room_id", "name", "role"), "room_id" to str("Room id"), "name" to str("Agent name"), "role" to str("Role"), "instructions" to str("Agent instructions"), "model" to str("Model"), "memory_scope" to str("Memory scope"), "budget_cents" to int("Agent budget in cents")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val roomId = input.optString("room_id")
        val current = route.call("GET", "/rooms/${enc(roomId)}")
        val parsed = runCatching { JSONObject(current) }.getOrNull()
        if (parsed == null || parsed.has("error")) return current
        val count = RoomLimits.agentCount(current) ?: 0
        if (count >= RoomLimits.MAX_AGENTS) return "agent_cap_reached: room already has ${RoomLimits.MAX_AGENTS} agents"
        val memoryScope = input.optString("memory_scope").trim().takeIf { it.isNotEmpty() }
        val model = input.optString("model").trim().takeIf { it.isNotEmpty() }
        val budgetCents = if (input.has("budget_cents")) input.optInt("budget_cents", -1) else null
        if (budgetCents != null && budgetCents < 0) return "invalid_input: budget_cents must be a non-negative integer."
        val expands = (memoryScope != null && memoryScope != DEFAULT_MEMORY_SCOPE) || model != null || (budgetCents != null && budgetCents > 0)
        if (expands) {
            val card = "APPROVAL|Expand room agent scope, model or budget|Room ${roomId.ifBlank { "(unknown)" }}. Add agent ${input.optString("name").ifBlank { "(name)" }} with memory scope ${memoryScope ?: DEFAULT_MEMORY_SCOPE}, model ${model ?: "(default)"} and budget ${budgetCents ?: 0} cents. This expands what the agent can reach or spend."
            highRiskConfirmed(
                gate, card, listOf("Approve", "Decline"), "Expand room agent",
                listOf("Room ${roomId.ifBlank { "(unknown)" }}: memory scope ${memoryScope ?: DEFAULT_MEMORY_SCOPE}, model ${model ?: "(default)"}, budget ${budgetCents ?: 0} cents."), ctx,
            )?.let { return it }
        }
        val body = JSONObject().put("name", input.optString("name")).put("role", input.optString("role")).put("instructions", input.optString("instructions"))
        if (model != null) body.put("model", model)
        if (memoryScope != null) body.put("memoryScope", memoryScope)
        if (budgetCents != null) body.put("budgetCents", budgetCents)
        return route.call("POST", "/rooms/${enc(roomId)}/agents", body)
    }
}

class RoomAgentUpdateTool(private val route: ServerRoute, private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable) : Tool {
    override val spec = ToolSpec("room_agent_update", "Update a room agent's instructions, role, enabled state, memory scope, model or budget; scope/model/role/instructions/budget expansion requires the user's explicit approval and local platform confirmation.",
        schema(listOf("room_id", "agent_id"), "room_id" to str("Room id"), "agent_id" to str("Agent id"), "instructions" to str("New instructions"), "role" to str("Agent role"), "enabled" to bool("Enabled"), "memory_scope" to str("Memory scope"), "model" to str("Model"), "budget_cents" to int("Agent budget in cents")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val memoryScope = input.optString("memory_scope").trim().takeIf { it.isNotEmpty() }
        val model = input.optString("model").trim().takeIf { it.isNotEmpty() }
        val role = input.optString("role").trim().takeIf { it.isNotEmpty() }
        val budgetCents = if (input.has("budget_cents")) input.optInt("budget_cents", -1) else null
        if (budgetCents != null && budgetCents < 0) return "invalid_input: budget_cents must be a non-negative integer."
        val expands = input.has("instructions") || role != null || (memoryScope != null && memoryScope != RoomAgentAddTool.DEFAULT_MEMORY_SCOPE) || model != null || budgetCents != null
        if (expands) {
            val card = "APPROVAL|Expand room agent scope or permissions|Agent ${input.optString("agent_id")} in room ${input.optString("room_id")}: instructions changed=${input.has("instructions")}, role ${role ?: "unchanged"}, memory scope ${memoryScope ?: "unchanged"}, model ${model ?: "unchanged"}, budget ${budgetCents?.let { "$it cents" } ?: "unchanged"}. This expands what the agent can reach or spend."
            highRiskConfirmed(
                gate, card, listOf("Approve", "Decline"), "Expand room agent",
                listOf("Agent ${input.optString("agent_id")} in room ${input.optString("room_id")} will receive expanded instructions, role, scope or budget."), ctx,
            )?.let { return it }
        }
        val body = JSONObject()
        if (input.has("instructions")) body.put("instructions", input.optString("instructions"))
        if (role != null) body.put("role", role)
        if (input.has("enabled")) body.put("status", if (input.optBoolean("enabled")) "active" else "disabled")
        if (memoryScope != null) body.put("memoryScope", memoryScope)
        if (model != null) body.put("model", model)
        if (budgetCents != null) body.put("budgetCents", budgetCents)
        return routeCallWithApproval(route, "PATCH", "/rooms/${enc(input.optString("room_id"))}/agents/${enc(input.optString("agent_id"))}", body)
    }
}

class RoomMessageSendTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("room_message_send", "Post a message in a room channel (leader and specialists coordinate only there; specialists never message the user directly).",
        schema(listOf("room_id", "text"), "room_id" to str("Room id"), "text" to str("Message text")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/rooms/${enc(input.optString("room_id"))}/messages", JSONObject().put("text", input.optString("text")))
}

class RoomTaskAssignTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("room_task_assign", "Assign a task in a room to exactly one owner (unique owner).",
        schema(listOf("room_id", "title", "owner"), "room_id" to str("Room id"), "title" to str("Task title"), "owner" to str("Owner agent id"), "instructions" to str("Details")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val body = JSONObject().put("title", input.optString("title")).put("ownerAgentId", input.optString("owner").ifBlank { input.optString("ownerAgentId") })
            .put("description", input.optString("instructions").ifBlank { input.optString("description") })
        return route.call("POST", "/rooms/${enc(input.optString("room_id"))}/tasks", body)
    }
}

class RoomControlTool(private val route: ServerRoute, private val action: String) : Tool {
    override val spec = ToolSpec("room_$action", "${if (action == "pause") "Pause a room and cancel its running jobs (kill trees)" else if (action == "resume") "Resume a paused room" else "Cancel a room's pending and running work"}. Destructive; reports exact effect.",
        schema(listOf("room_id"), "room_id" to str("Room id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/rooms/${enc(input.optString("room_id"))}/$action")
}

class VaultItemListTool(private val route: ServerRoute, private val local: com.past9.phoneaos.vault.LocalVault) : Tool {
    override val spec = ToolSpec("vault_item_list", "List vault item metadata only (label, origin, kind, createdAt). Secrets never appear in prompts, cards, tool results, logs or backups; card data is never stored.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val localArr = org.json.JSONArray()
        local.list().forEach { m -> localArr.put(JSONObject().put("id", m.id).put("label", m.label).put("origin", m.origin).put("kind", m.kind).put("createdAt", m.createdAt)) }
        val serverArr = org.json.JSONArray()
        var serverError: JSONObject? = null
        val raw = route.call("GET", "/vault/items")
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
        if (parsed == null) {
            serverError = JSONObject().put("code", if (raw.startsWith("server_not_configured")) "server_not_configured" else "invalid_response")
        } else if (parsed.has("error")) {
            val err = parsed.optJSONObject("error")
            serverError = JSONObject().put("code", err?.optString("code")?.takeIf { it.isNotBlank() } ?: "server_error")
        } else {
            parsed.optJSONArray("items")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    // Whitelist metadata keys only: never relay unexpected secret fields from the server.
                    serverArr.put(JSONObject().put("id", o.optString("id")).put("label", o.optString("label"))
                        .put("origin", o.optString("origin")).put("kind", o.optString("kind")).put("createdAt", o.opt("createdAt") ?: ""))
                }
            }
        }
        val out = JSONObject().put("local", localArr).put("server", serverArr)
        if (serverError != null) out.put("serverError", serverError)
        return out.toString()
    }
}

/**
 * Posts one ephemeral fill. If server policy asks, the phone answers the hash-bound server approval (the phone
 * already showed its own biometric confirmation) and retries the same request presenting the approval id. Any
 * server/engine error is reduced to a failed bool; messages are never relayed to the model.
 */
private suspend fun vaultFillWithServerApproval(
    route: ServerRoute,
    body: JSONObject,
    approveServer: suspend (String) -> Boolean,
): JSONObject? {
    val raw = route.call("POST", "/vault/fill", body)
    val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (parsed.has("error")) return null
    if (!parsed.optBoolean("approvalRequired", false)) return parsed
    val approvalId = parsed.optString("approvalId").trim()
    if (approvalId.isBlank()) return null
    val approved = try { approveServer(approvalId) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { false }
    if (!approved) return null
    val retryBody = JSONObject(body.toString()).put("policyApprovalId", approvalId)
    val retryRaw = try { route.call("POST", "/vault/fill", retryBody) }
    finally { retryBody.remove("secret"); retryBody.remove("code") }
    val retry = runCatching { JSONObject(retryRaw) }.getOrNull() ?: return null
    if (retry.has("error")) return null
    return retry
}

class VaultFillTool(private val route: ServerRoute, private val local: com.past9.phoneaos.vault.LocalVault,
                    private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable,
                    private val approveServer: suspend (String) -> Boolean = { false }) : Tool {
    override val spec = ToolSpec("vault_fill", "Request a secret fill into a browser field. The model never supplies or receives the secret: the phone requires a strong platform BiometricPrompt/Keystore confirmation (and per-origin first-use consent), then an ephemeral fill grant is bound to user/device/session/origin/selector with TTL <=120s; the result is only filled true/false.",
        schema(listOf("item_id", "browser_session_id", "origin", "selector"), "item_id" to str("Vault item id (metadata only)"), "browser_session_id" to str("Browser session id"), "origin" to str("Exact target origin"), "selector" to str("CSS selector"), "ttl_seconds" to int("TTL 1-120 seconds")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!route.configured()) return "server_not_configured: no personal server is connected. Local features keep working."
        for (k in input.keys()) if (listOf("secret", "password", "value", "code", "totp", "cvv", "pan").any { k.lowercase().contains(it) }) return "forbidden: vault_fill never accepts secret values."
        val itemId = input.optString("item_id").trim()
        val origin = input.optString("origin").trim()
        val sessionId = input.optString("browser_session_id").trim()
        val selector = input.optString("selector").trim()
        if (itemId.isEmpty() || origin.isEmpty() || sessionId.isEmpty() || selector.isEmpty()) return "invalid_input: item_id, browser_session_id, origin and selector are required."
        val meta = local.list().firstOrNull { it.id == itemId } ?: return "not_found"
        if (meta.kind == "totp") return "invalid_input: use vault_totp for one-time code items."
        val canonical = com.past9.phoneaos.vault.LocalVault.originOf(origin) ?: return "invalid_input: origin must be an http(s) URL."
        if (canonical != meta.origin) return "forbidden: origin does not match the saved item origin."
        val firstUse = !local.hasConsent(canonical)
        val action = if (firstUse)
            "First use at $canonical: fill saved secret and remember consent for this exact origin. Nothing is submitted."
        else "Fill one saved secret into the selected field. Nothing is submitted."
        val label = meta.label.ifBlank { itemId }
        val outcome = gate.confirm(com.past9.phoneaos.vaultgate.BiometricConfirmRequest(
            title = "Confirm vault fill for $label",
            details = listOf("Vault item: $label", "Action: $action", "Origin: $canonical", "Field: $selector", "Requested by: ${ctx.agentLabel}"),
        ))
        if (outcome != com.past9.phoneaos.vaultgate.BiometricOutcome.APPROVED) {
            return JSONObject().put("ok", false).put("error", "biometric_denied").toString()
        }
        if (firstUse) local.grantConsent(canonical)
        val secret = local.secretForFill(itemId, canonical, confirmed = firstUse) ?: return "{\"filled\":false}"
        val ttl = input.optInt("ttl_seconds", 60).coerceIn(1, 120)
        val body = JSONObject().put("itemId", itemId).put("browserSessionId", sessionId).put("origin", canonical)
            .put("selector", selector).put("ttlSeconds", ttl).put("kind", meta.kind)
            .put("biometric", true).put("consent", true)
            .put("consentAt", java.time.Instant.now().toString())
            .put("secret", secret)
        val parsed = try { vaultFillWithServerApproval(route, body, approveServer) } finally { body.remove("secret") }
        // The secret is decrypted on the phone and relayed ephemerally; only the filled bool is ever returned.
        val failed = parsed == null || !parsed.optBoolean("filled", false)
        return JSONObject().put("filled", !failed).toString()
    }
}

private const val PAYMENT_FORBIDDEN_WORDS = "secret,password,passcode,cvv,cvc,csc,pan,card,expiry,expiration,pin,securitycode,cardnumber,credit,debit"

private val PAYMENT_ZERO_DECIMAL = setOf("JPY", "KRW", "VND", "CLP", "ISK")
private val PAYMENT_THREE_DECIMAL = setOf("BHD", "JOD", "KWD", "OMR", "TND")

/** Formats minor units for the biometric prompt according to the currency's exponent (e.g. JPY 500, USD 12.90, KWD 12.345). */
internal fun formatMinorAmount(amountMinor: Long, currency: String): String {
    val code = currency.uppercase()
    return when {
        code in PAYMENT_ZERO_DECIMAL -> amountMinor.toString()
        code in PAYMENT_THREE_DECIMAL -> "%d.%03d".format(amountMinor / 1000, amountMinor % 1000)
        else -> "%d.%02d".format(amountMinor / 100, amountMinor % 100)
    }
}

private fun paymentSecretKey(key: String): Boolean {
    val k = key.lowercase().replace("-", "").replace("_", "")
    if (k == "pan") return true
    return PAYMENT_FORBIDDEN_WORDS.split(',').any { it.isNotEmpty() && k.contains(it) }
}

/**
 * Metadata-only payment intent request. The model never supplies or receives card data/secrets; the server
 * applies policy/approval and, without a card issuer partner, answers with a manual private-form instruction only.
 */
class VaultPaymentRequestTool(private val route: ServerRoute,
                              private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable) : Tool {
    companion object { const val NAME = "vault_payment_request" }

    override val spec = ToolSpec("vault_payment_request",
        "Request a metadata-only payment intent on the personal server (merchant, amount in minor units, currency). Never accepts or returns secrets, PAN, CVV/CVC or card data and stores no card fields; requires a configured server and strong platform biometric approval on the phone. With no card issuer partner the server returns only a manual private-form instruction: the user pays on the merchant's own form, never auto-paid by the agent.",
        schema(listOf("merchant", "amount_cents"), "merchant" to str("Merchant name from the checkout page"),
            "amount_cents" to int("Positive amount in minor units, e.g. 1290 for 12.90"), "currency" to str("3-letter currency code, e.g. USD")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!route.configured()) return "server_not_configured: no personal server is connected. Local features keep working."
        if (input.keys().asSequence().any { paymentSecretKey(it) })
            return "forbidden: vault_payment_request never accepts secrets, PAN, CVV/CVC or card data; card fields are refused and never stored."
        val merchant = input.optString("merchant").trim()
        if (merchant.isEmpty()) return "invalid_input: merchant is required."
        val cents = input.optInt("amount_cents", -1)
        if (cents <= 0) return "invalid_input: amount_cents must be a positive integer."
        val currency = input.optString("currency", "USD").trim().uppercase().ifBlank { "USD" }
        if (!Regex("^[A-Z]{3}$").matches(currency)) return "invalid_input: currency must be a 3-letter code."
        val total = formatMinorAmount(cents.toLong(), currency)
        val merchantShown = merchant.take(120)
        val outcome = gate.confirm(com.past9.phoneaos.vaultgate.BiometricConfirmRequest(
            title = "Confirm payment request",
            details = listOf("Merchant: $merchantShown", "Amount: $currency $total", "Action: metadata-only payment request; no card data is stored and the agent cannot pay.", "Purpose: manual payment request on the merchant's own private form; never auto-submitted.", "Requested by: ${ctx.agentLabel}"),
        ))
        if (outcome != com.past9.phoneaos.vaultgate.BiometricOutcome.APPROVED) {
            return JSONObject().put("ok", false).put("error", "biometric_denied").toString()
        }
        val raw = route.call("POST", "/vault/payment-request", JSONObject().put("merchant", merchantShown).put("amountCents", cents).put("currency", currency).put("biometric", true))
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
        if (parsed.has("error")) return raw
        val invoice = parsed.optJSONObject("invoice")
        val out = JSONObject().put("ok", parsed.optBoolean("ok", false)).put("status", parsed.optString("status"))
            .put("approvalRequired", parsed.optBoolean("approvalRequired", true))
            .put("approvalId", parsed.optString("approvalId"))
            .put("reason", parsed.optString("reason"))
            .put("secretsAccepted", false).put("cardDataStored", false)
        if (invoice != null) {
            val safe = JSONObject().put("mode", invoice.optString("mode")).put("flow", invoice.optString("flow"))
                .put("merchant", invoice.optString("merchant")).put("amountCents", invoice.optInt("amountCents"))
                .put("currency", invoice.optString("currency")).put("total", invoice.optString("total"))
                .put("privateForm", invoice.optBoolean("privateForm")).put("manualPurchase", invoice.optBoolean("manualPurchase"))
                .put("issuerConfigured", invoice.optBoolean("issuerConfigured"))
            invoice.optString("partner").takeIf { it.isNotBlank() }?.let { safe.put("partner", it) }
            invoice.optJSONObject("authorization")?.let { a ->
                safe.put("authorization", JSONObject().put("id", a.optString("id")).put("status", a.optString("status")).put("partner", a.optString("partner")))
            }
            out.put("invoice", safe)
            if (invoice.optString("mode") == "manual" || !invoice.optBoolean("issuerConfigured", false)) {
                out.put("manualPrivateForm", true)
                out.put("instruction", "No card issuer partner is configured. No card data is stored and the agent cannot pay or submit: open the merchant's own private checkout form yourself, pay there, then confirm completion.")
            }
        }
        return out.toString()
    }
}

class VaultTotpTool(private val route: ServerRoute, private val local: com.past9.phoneaos.vault.LocalVault,
                    private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable,
                    private val approveServer: suspend (String) -> Boolean = { false }) : Tool {
    override val spec = ToolSpec("vault_totp", "Request a one-time code for a vault TOTP item. The model never supplies or receives the code: the phone requires strong platform BiometricPrompt/Keystore confirmation and per-origin first-use consent, generates the code from the encrypted seed and delivers it ephemerally to the bound browser session/origin/selector; the result is only filled true/false and the code is never stored on the server.",
        schema(listOf("item_id", "browser_session_id", "origin", "selector"), "item_id" to str("Vault TOTP item id (metadata only)"), "browser_session_id" to str("Browser session id"), "origin" to str("Exact target origin"), "selector" to str("CSS selector"), "ttl_seconds" to int("TTL 1-120 seconds"), "reason" to str("Why the code is needed")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!route.configured()) return "server_not_configured: no personal server is connected. Local features keep working."
        for (k in input.keys()) if (listOf("secret", "password", "value", "code", "totp", "otp", "cvv", "pan").any { k.lowercase().contains(it) }) return "forbidden: vault_totp never accepts secret values."
        val itemId = input.optString("item_id").trim()
        val origin = input.optString("origin").trim()
        val sessionId = input.optString("browser_session_id").trim()
        val selector = input.optString("selector").trim()
        if (itemId.isEmpty() || origin.isEmpty() || sessionId.isEmpty() || selector.isEmpty()) return "invalid_input: item_id, browser_session_id, origin and selector are required."
        val meta = local.list().firstOrNull { it.id == itemId } ?: return "not_found"
        if (meta.kind != "totp") return "invalid_input: item is not a one-time code item."
        val canonical = com.past9.phoneaos.vault.LocalVault.originOf(origin) ?: return "invalid_input: origin must be an http(s) URL."
        if (canonical != meta.origin) return "forbidden: origin does not match the saved item origin."
        val firstUse = !local.hasConsent(canonical)
        val action = if (firstUse)
            "First use at $canonical: fill a one-time code and remember consent for this exact origin. Nothing is submitted."
        else "Fill a one-time code into the selected field. Nothing is submitted."
        val label = meta.label.ifBlank { itemId }
        val outcome = gate.confirm(com.past9.phoneaos.vaultgate.BiometricConfirmRequest(
            title = "Confirm one-time code fill for $label",
            details = listOf("Vault item: $label", "Action: $action", "Origin: $canonical", "Field: $selector", "Requested by: ${ctx.agentLabel}"),
        ))
        if (outcome != com.past9.phoneaos.vaultgate.BiometricOutcome.APPROVED) {
            return JSONObject().put("ok", false).put("error", "biometric_denied").toString()
        }
        if (firstUse) local.grantConsent(canonical)
        val code = local.totp(itemId) ?: return "{\"filled\":false}"
        val ttl = input.optInt("ttl_seconds", 60).coerceIn(1, 120)
        val body = JSONObject().put("itemId", itemId).put("browserSessionId", sessionId).put("origin", canonical)
            .put("selector", selector).put("ttlSeconds", ttl).put("kind", "totp")
            .put("biometric", true).put("consent", true)
            .put("consentAt", java.time.Instant.now().toString())
            .put("code", code)
        val parsed = try { vaultFillWithServerApproval(route, body, approveServer) } finally { body.remove("code") }
        // The code is generated and delivered ephemerally on the phone path; only the filled bool is returned.
        val failed = parsed == null || !parsed.optBoolean("filled", false)
        return JSONObject().put("filled", !failed).toString()
    }
}
