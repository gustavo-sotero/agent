package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import org.json.JSONObject
import java.net.URLEncoder

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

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

class ConnectionBeginTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("connection_begin", "Start connecting an OAuth provider: returns a server-generated signed single-use OAuth URL with PKCE to open in the system browser. The token exchange happens server-side and is never shown in chat.",
        schema(listOf("provider"), "provider" to str("Provider name, e.g. google or github"), "scopes" to str("Comma-separated scopes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/oauth/connections/start", JSONObject().put("provider", input.optString("provider")).put("scopes", listArg(input, "scopes")))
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
    override val spec = ToolSpec("mcp_token_create", "Create a scoped bearer token for an external MCP client; plaintext is shown once for the user to copy in Settings > Server > Connections and stored hashed. The plaintext is never returned to the model or written to chat/logs/files; the app holds it in memory only for up to 5 minutes for the one-time reveal.",
        schema(listOf("client_id", "scopes"), "client_id" to str("MCP client id"), "scopes" to str("Comma-separated scopes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = route.call("POST", "/mcp/clients/${enc(input.optString("client_id"))}/tokens", JSONObject().put("scopes", listArg(input, "scopes")))
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
        if (parsed.has("error")) return raw
        val rec = parsed.optJSONObject("tokenRecord")
        val id = rec?.optString("id")?.takeIf { it.isNotBlank() } ?: parsed.optString("id")
        val clientId = parsed.optString("clientId").ifBlank { rec?.optString("clientId").orEmpty() }
        val plaintext = parsed.optString("token").takeIf { it.isNotBlank() }
        if (plaintext != null) com.past9.phoneaos.server.McpTokenReveal.stage(plaintext, id, clientId)
        return JSONObject().put("created", true)
            .put("id", id)
            .put("clientId", clientId)
            .put("tokenPrefix", rec?.optString("tokenPrefix")?.ifBlank { plaintext?.take(12) }.orEmpty())
            .put("plaintextStored", false)
            .put("revealAvailable", plaintext != null)
            .put("revealTtlSeconds", com.past9.phoneaos.server.McpTokenReveal.TTL_MS / 1000)
            .put("note", if (plaintext != null)
                "Plaintext token was not returned to the model, chat, turns or logs and is not saved. It is held in memory only and shown once in Settings > Server > Connections for up to 5 minutes; copy it there now. If it is lost, create a new token and revoke the old one."
            else "The server did not return a one-time plaintext token; create another token to reveal it once in Settings > Server > Connections.")
            .toString()
    }
}

class McpTokenListTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("mcp_token_list", "List MCP client tokens as masked metadata only (id, client, prefix, scopes, last use, revoked); raw tokens and hashes are never returned.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = route.call("GET", "/mcp/tokens")
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return raw
        if (parsed.has("error")) return raw
        val arr = parsed.optJSONArray("tokens") ?: return raw
        val out = org.json.JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val prefix = o.optString("tokenPrefix").let { if (it.length > 16) it.take(12) + "…" else it }
            val scopes = org.json.JSONArray()
            o.optJSONArray("scopes")?.let { s -> for (j in 0 until s.length()) scopes.put(s.optString(j)) }
            out.put(JSONObject().put("id", o.optString("id")).put("clientId", o.optString("clientId"))
                .put("label", o.optString("label")).put("tokenPrefix", prefix).put("scopes", scopes)
                .put("lastUsedAt", o.optString("lastUsedAt")).put("revokedAt", o.optString("revokedAt"))
                .put("createdAt", o.optString("createdAt")))
        }
        return JSONObject().put("tokens", out).toString()
    }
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
    override val spec = ToolSpec("meeting_notes_upload", "Upload consented meeting notes metadata for transcription/redaction/extraction. Requires explicit consent; retention defaults to 30 days and deleting a transcript purges media and derivatives. Never auto-records.",
        schema(listOf("meeting_id", "consent"), "meeting_id" to str("Meeting id"), "consent" to bool("Must be true: the user consented to uploading these notes"), "file_id" to str("Uploaded audio/notes file id"), "text" to str("Optional pasted notes")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!input.optBoolean("consent", false)) return "consent_required: meeting notes need explicit consent before upload."
        val ok = ctx.ask("APPROVAL|Upload consented meeting notes|Meeting ${input.optString("meeting_id")}. Confirm the user consented to upload these notes for transcription and extraction. Sensitive topics are redacted before any model call and retention defaults to 30 days.", listOf("Approve", "Decline"))
        if (ok != "Approve") return if (ok == null) "approval_required: no interactive answer in a background run." else "policy_denied: the user declined uploading meeting notes."
        return route.call("POST", "/meetings/${enc(input.optString("meeting_id"))}/notes", JSONObject().put("consent", true).put("consentAt", System.currentTimeMillis()).put("fileId", input.optString("file_id")).put("text", input.optString("text")))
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
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/rooms", JSONObject(input.toString()))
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

class RoomAgentAddTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("room_agent_add", "Add a named specialist agent to a room; the hard cap is 4 agents and expanding scope or cost needs user approval.",
        schema(listOf("room_id", "name", "role"), "room_id" to str("Room id"), "name" to str("Agent name"), "role" to str("Role"), "instructions" to str("Agent instructions"), "model" to str("Model"), "memory_scope" to str("Memory scope")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/rooms/${enc(input.optString("room_id"))}/agents", JSONObject(input.toString()))
}

class RoomAgentUpdateTool(private val route: ServerRoute) : Tool {
    override val spec = ToolSpec("room_agent_update", "Update a room agent's role, instructions, enabled state or budget; role/instructions/scope/model/cost changes require the user's explicit approval on the phone, and the server's two-phase approval grant is answered and retried with its grant id.",
        schema(listOf("room_id", "agent_id"), "room_id" to str("Room id"), "agent_id" to str("Agent id"), "role" to enumOf("Agent role", "leader", "specialist"), "instructions" to str("New instructions"), "enabled" to bool("Enabled"), "memory_scope" to str("Memory scope"), "model" to str("Model"), "budget_cents" to int("Optional budget in integer cents")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val roomId = input.optString("room_id").trim(); val agentId = input.optString("agent_id").trim()
        if (roomId.isEmpty() || agentId.isEmpty()) return "invalid_input: room_id and agent_id are required."
        val role = input.optString("role").trim()
        if (role.isNotEmpty() && role !in setOf("leader", "specialist")) return "invalid_input: role must be leader or specialist."
        val expanding = input.has("memory_scope") || input.has("model") || input.has("budget_cents") || input.has("budgetCents") ||
            role.isNotEmpty() || input.has("instructions")
        var asked = false
        if (expanding) {
            val ok = ctx.ask("APPROVAL|Approve room agent update|Agent $agentId in room $roomId: role/instructions/scope/model/budget changes need your explicit approval.", listOf("Approve", "Decline"))
            if (ok != "Approve") return if (ok == null) "approval_required: room agent update needs the user." else "policy_denied: the user declined."
            asked = true
        }
        val path = "/rooms/${enc(roomId)}/agents/${enc(agentId)}"
        val body = JSONObject(input.toString())
        val first = route.call("PATCH", path, body)
        val parsed = runCatching { JSONObject(first) }.getOrNull() ?: return first
        if (!parsed.optBoolean("approvalRequired", false)) return first
        val approvalId = parsed.optString("approvalId").trim()
        if (approvalId.isBlank()) return first
        if (!asked) {
            val ok = ctx.ask("APPROVAL|Approve room agent update|The server requires your approval for agent $agentId in room $roomId.", listOf("Approve", "Decline"))
            if (ok != "Approve") return if (ok == null) "approval_required: the server requires user approval for this room agent update." else "policy_denied: the user declined."
        }
        val responded = route.respondApproval(approvalId, "approve")
        if (responded.isFailure) return "approval_failed: ${responded.exceptionOrNull()?.message ?: "could not answer approval"}"
        val retry = JSONObject(body.toString()).put("grantId", approvalId)
        parsed.optString("actionHash").takeIf { it.isNotBlank() }?.let { retry.put("approvedActionHash", it) }
        return route.call("PATCH", path, retry)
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
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/rooms/${enc(input.optString("room_id"))}/tasks", JSONObject(input.toString()))
}

class RoomControlTool(private val route: ServerRoute, private val action: String) : Tool {
    override val spec = ToolSpec("room_$action", "${if (action == "pause") "Pause a room and cancel its running jobs (kill trees)" else if (action == "resume") "Resume a paused room" else "Cancel a room's pending and running work"}. Destructive; reports exact effect.",
        schema(listOf("room_id"), "room_id" to str("Room id")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String = route.call("POST", "/rooms/${enc(input.optString("room_id"))}/$action")
}

/** Whitelists one server vault item response to metadata only, never ciphertext/nonce or secret-like fields. */
private fun serverVaultMetadata(o: JSONObject): JSONObject? {
    val id = o.optString("id").trim()
    if (id.isEmpty()) return null
    val label = o.optString("label").trim()
    val rawOrigin = o.optString("origin").trim()
    val origin = com.past9.phoneaos.vault.LocalVault.originOf(rawOrigin) ?: rawOrigin
    val kind = o.optString("kind").trim().ifBlank { "unknown" }
    val algorithm = o.optString("algorithm").trim()
    return JSONObject().put("id", id).put("label", label).put("origin", origin).put("kind", kind)
        .put("algorithm", algorithm)
        .put("createdAt", o.opt("createdAt") ?: "")
        .apply { if (o.has("updatedAt")) put("updatedAt", o.opt("updatedAt") ?: "") }
        .put("source", "server").put("secretOnPhone", false).put("fillable", false)
        .put("reason", "server_metadata_only")
        .put("note", "Server keeps ciphertext/nonce metadata only and cannot decrypt it; this phone has no secret for it. Add the secret on this phone to fill or use TOTP.")
}

private suspend fun fetchServerVaultItems(route: ServerRoute): Pair<List<JSONObject>, String?> {
    if (!route.configured()) return emptyList<JSONObject>() to "not_configured"
    val raw = route.call("GET", "/vault/items")
    val parsed = runCatching { JSONObject(raw) }.getOrNull()
    if (parsed == null) return emptyList<JSONObject>() to "unavailable"
    if (parsed.has("error")) return emptyList<JSONObject>() to (parsed.optJSONObject("error")?.optString("code")?.ifBlank { "server_error" } ?: "server_error")
    val arr = parsed.optJSONArray("items") ?: return emptyList<JSONObject>() to null
    val out = ArrayList<JSONObject>(arr.length())
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        serverVaultMetadata(o)?.let { out += it }
    }
    return out to null
}

private suspend fun serverVaultItem(route: ServerRoute, itemId: String): JSONObject? =
    fetchServerVaultItems(route).first.firstOrNull { it.optString("id") == itemId }

private fun serverOnlyFillRefusal(itemId: String, kind: String): String = JSONObject()
    .put("filled", false)
    .put("error", "secret_not_on_phone")
    .put("message", "Item $itemId is only server-side ciphertext metadata (${kind.ifBlank { "unknown" }}); the secret is not on this phone, so it cannot be filled or used for TOTP. Add the secret on this phone and retry. Nothing was sent to the server.")
    .toString()

class VaultItemListTool(private val route: ServerRoute, private val local: com.past9.phoneaos.vault.LocalVault) : Tool {
    override val spec = ToolSpec("vault_item_list", "List vault item metadata only (label, origin, kind, createdAt, source). Local items are fillable/TOTP on this phone after biometrics; server-listed items are ciphertext metadata only and cannot be filled/TOTP from this phone unless the secret is also stored on the phone. Secrets never appear in prompts, cards, tool results, logs or backups; card data is never stored.",
        schema(emptyList()))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val localArr = org.json.JSONArray()
        val localById = local.list().associateBy { it.id }
        localById.values.forEach { m ->
            localArr.put(JSONObject().put("id", m.id).put("label", m.label).put("origin", m.origin).put("kind", m.kind)
                .put("createdAt", m.createdAt).put("source", "local").put("secretOnPhone", true).put("fillable", true)
                .put("totp", m.kind == "totp"))
        }
        val (serverItems, serverStatus) = fetchServerVaultItems(route)
        val serverArr = org.json.JSONArray()
        serverItems.forEach { item ->
            val localMatch = localById[item.optString("id")]
            val sameOrigin = localMatch != null && localMatch.origin == item.optString("origin")
            if (sameOrigin) {
                item.put("secretOnPhone", true).put("fillable", true)
                    .put("reason", "local_secret_available")
                    .put("note", "The secret for this server metadata item is also stored on this phone under the same id; fill/TOTP uses the local copy after biometrics.")
            }
            serverArr.put(item)
        }
        return JSONObject().put("local", localArr).put("server", serverArr)
            .put("serverConfigured", route.configured() && serverStatus == null)
            .apply { serverStatus?.let { put("serverStatus", it) } }
            .toString()
    }
}

class VaultFillTool(private val route: ServerRoute, private val local: com.past9.phoneaos.vault.LocalVault,
                    private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable) : Tool {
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
        val localMeta = local.list().firstOrNull { it.id == itemId }
        if (localMeta == null) {
            val serverItem = serverVaultItem(route, itemId) ?: return "not_found"
            val serverOrigin = serverItem.optString("origin")
            val requested = com.past9.phoneaos.vault.LocalVault.originOf(origin) ?: return "invalid_input: origin must be an http(s) URL."
            val savedOrigin = com.past9.phoneaos.vault.LocalVault.originOf(serverOrigin)
            if (savedOrigin == null || requested != savedOrigin) return "forbidden: origin does not match the saved item origin."
            val serverKind = serverItem.optString("kind")
            if (serverKind == "totp") return "invalid_input: use vault_totp for one-time code items."
            return serverOnlyFillRefusal(itemId, serverKind)
        }
        val meta = localMeta
        if (meta.kind == "totp") return "invalid_input: use vault_totp for one-time code items."
        val canonical = com.past9.phoneaos.vault.LocalVault.originOf(origin) ?: return "invalid_input: origin must be an http(s) URL."
        if (canonical != meta.origin) return "forbidden: origin does not match the saved item origin."
        val firstUse = !local.hasConsent(canonical)
        val action = if (firstUse)
            "First use at $canonical: fill saved secret and remember consent for this exact origin. Nothing is submitted."
        else "Fill one saved secret into the selected field. Nothing is submitted."
        val outcome = com.past9.phoneaos.vaultgate.biometricRequest(
            kind = "use", itemId = itemId, itemName = meta.label.ifBlank { itemId }, action = action,
            host = canonical, fields = listOf(selector), requester = ctx.agentLabel,
        ).let { req -> gate.confirm(req) }
        if (outcome != com.past9.phoneaos.vaultgate.BiometricOutcome.APPROVED) {
            return if (outcome == com.past9.phoneaos.vaultgate.BiometricOutcome.UNAVAILABLE) "approval_required: biometric confirmation is unavailable on this phone or in a background run." else "{\"filled\":false}"
        }
        if (firstUse) local.grantConsent(canonical)
        val secret = local.secretForFill(itemId, canonical, confirmed = firstUse) ?: return "{\"filled\":false}"
        val ttl = input.optInt("ttl_seconds", 60).coerceIn(1, 120)
        val body = JSONObject().put("itemId", itemId).put("browserSessionId", sessionId).put("origin", canonical)
            .put("selector", selector).put("ttlSeconds", ttl).put("kind", meta.kind)
            .put("biometric", true).put("consent", true)
            .put("consentAt", java.time.Instant.now().toString())
            .put("secret", secret)
        val raw = route.call("POST", "/vault/fill", body)
        // The secret is decrypted on the phone and relayed ephemerally; only the filled bool is ever returned.
        body.remove("secret")
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
        val failed = parsed == null || parsed.has("error") || !parsed.optBoolean("filled", false)
        return JSONObject().put("filled", !failed).toString()
    }
}

private const val PAYMENT_FORBIDDEN_WORDS = "secret,password,passcode,cvv,cvc,csc,pan,card,expiry,expiration,pin,securitycode,cardnumber,credit,debit"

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
        val total = "%d.%02d".format(cents / 100, cents % 100)
        val outcome = gate.confirm(com.past9.phoneaos.vaultgate.biometricRequest(
            kind = "payment", itemId = "payment-intent:$merchant", itemName = merchant.take(80),
            action = "Approve a metadata-only payment request; no card data is stored and the agent cannot pay.",
            merchant = merchant.take(120), amount = total, currency = currency,
            purpose = "Manual payment request on the merchant's own private form; never auto-submitted.",
            requester = ctx.agentLabel,
        ))
        if (outcome != com.past9.phoneaos.vaultgate.BiometricOutcome.APPROVED) {
            return if (outcome == com.past9.phoneaos.vaultgate.BiometricOutcome.UNAVAILABLE) "approval_required: biometric confirmation is unavailable on this phone or in a background run." else "policy_denied: the user declined the payment request."
        }
        val raw = route.call("POST", "/vault/payment-request", JSONObject().put("merchant", merchant.take(200)).put("amountCents", cents).put("currency", currency).put("biometric", true))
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
                    private val gate: com.past9.phoneaos.vaultgate.BiometricGate = com.past9.phoneaos.vaultgate.BiometricGate.Unavailable) : Tool {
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
        val localMeta = local.list().firstOrNull { it.id == itemId }
        if (localMeta == null) {
            val serverItem = serverVaultItem(route, itemId) ?: return "not_found"
            val serverOrigin = serverItem.optString("origin")
            val requested = com.past9.phoneaos.vault.LocalVault.originOf(origin) ?: return "invalid_input: origin must be an http(s) URL."
            val savedOrigin = com.past9.phoneaos.vault.LocalVault.originOf(serverOrigin)
            if (savedOrigin == null || requested != savedOrigin) return "forbidden: origin does not match the saved item origin."
            val serverKind = serverItem.optString("kind")
            if (serverKind.isNotBlank() && serverKind != "unknown" && serverKind != "totp") return "invalid_input: item is not a one-time code item."
            return serverOnlyFillRefusal(itemId, serverKind)
        }
        val meta = localMeta
        if (meta.kind != "totp") return "invalid_input: item is not a one-time code item."
        val canonical = com.past9.phoneaos.vault.LocalVault.originOf(origin) ?: return "invalid_input: origin must be an http(s) URL."
        if (canonical != meta.origin) return "forbidden: origin does not match the saved item origin."
        val firstUse = !local.hasConsent(canonical)
        val action = if (firstUse)
            "First use at $canonical: fill a one-time code and remember consent for this exact origin. Nothing is submitted."
        else "Fill a one-time code into the selected field. Nothing is submitted."
        val outcome = gate.confirm(com.past9.phoneaos.vaultgate.biometricRequest(
            kind = "use", itemId = itemId, itemName = meta.label.ifBlank { itemId }, action = action,
            host = canonical, fields = listOf(selector), requester = ctx.agentLabel,
        ))
        if (outcome != com.past9.phoneaos.vaultgate.BiometricOutcome.APPROVED) {
            return if (outcome == com.past9.phoneaos.vaultgate.BiometricOutcome.UNAVAILABLE) "approval_required: biometric confirmation is unavailable on this phone or in a background run." else "{\"filled\":false}"
        }
        if (firstUse) local.grantConsent(canonical)
        val code = local.totp(itemId) ?: return "{\"filled\":false}"
        val ttl = input.optInt("ttl_seconds", 60).coerceIn(1, 120)
        val body = JSONObject().put("itemId", itemId).put("browserSessionId", sessionId).put("origin", canonical)
            .put("selector", selector).put("ttlSeconds", ttl).put("kind", "totp")
            .put("biometric", true).put("consent", true)
            .put("consentAt", java.time.Instant.now().toString())
            .put("code", code)
        val raw = route.call("POST", "/vault/fill", body)
        // The code is generated and delivered ephemerally on the phone path; only the filled bool is returned.
        body.remove("code")
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
        val failed = parsed == null || parsed.has("error") || !parsed.optBoolean("filled", false)
        return JSONObject().put("filled", !failed).toString()
    }
}
