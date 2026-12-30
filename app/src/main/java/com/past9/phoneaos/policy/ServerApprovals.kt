package com.past9.phoneaos.policy

import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

/**
 * Maps the personal server's approval records into the same shape the local Autonomy screen and tools render.
 * Server records never carry a usable local nonce or tokens into the UI; the server remains the sole authority
 * for deciding, expiring and consuming its own approvals.
 */
object ServerApprovals {
    private fun time(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(raw).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
            .getOrDefault(0L)
    }

    fun fromJson(o: JSONObject): ApprovalStore.Approval {
        val state = o.optString("state").ifBlank { "pending" }
        return ApprovalStore.Approval(
            id = o.optString("id"),
            tool = o.optString("tool"),
            action = o.optString("action"),
            actionHash = o.optString("action_hash"),
            state = state,
            nonce = "",
            createdAt = time(o.optString("created_at")),
            expiresAt = time(o.optString("expires_at")),
            decidedAt = time(o.optString("decided_at")).takeIf { it > 0 },
            consumedAt = time(o.optString("consumed_at")).takeIf { it > 0 },
            source = "server",
        )
    }

    fun list(link: ServerLink, client: ServerClient = ServerClient(), state: String? = null): List<ApprovalStore.Approval> {
        if (!link.configured) return emptyList()
        val base = link.url ?: throw IllegalStateException("server_not_configured")
        val token = link.token ?: throw IllegalStateException("server_not_configured")
        val response = client.approvals(base, token, state)
        val arr = response.optJSONArray("approvals") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { fromJson(it) } }
            .filter { state == null || it.state == state }
    }

    fun respond(link: ServerLink, id: String, decision: String, client: ServerClient = ServerClient()): JSONObject {
        if (decision != "approve" && decision != "deny") throw IllegalArgumentException("invalid_input: decision must be approve or deny")
        if (!link.configured) throw IllegalStateException("server_not_configured")
        val base = link.url ?: throw IllegalStateException("server_not_configured")
        val token = link.token ?: throw IllegalStateException("server_not_configured")
        val response = client.respondApproval(base, token, id, decision)
        val approval = response.optJSONObject("approval")
        val state = approval?.optString("state")?.takeIf { it.isNotBlank() }
            ?: response.optJSONObject("verdict")?.optString("decision")?.takeIf { it.isNotBlank() }
            ?: if (decision == "approve") "approved" else "denied"
        return JSONObject().put("id", id).put("source", "server").put("state", state)
    }
}
