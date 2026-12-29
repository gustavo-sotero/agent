package com.past9.phoneaos.server

import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import org.json.JSONObject

/**
 * Pulls server-authored commands (sync entity `command`) and acknowledges them exactly once. A command is executed
 * only while unexpired and not already seen; the acknowledgement is idempotent on the server by commandId. When no
 * server is configured this does nothing, so the phone keeps working entirely offline.
 */
class CommandPoller(
    private val settings: SettingsStore,
    private val client: ServerClient = ServerClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val execute: suspend (Command) -> String,
) {
    data class Command(val commandId: String, val routineId: String?, val prompt: String, val dueAt: Long, val payload: JSONObject, val expiresAt: Long)
    data class PollResult(val executed: Int, val expired: Int)

    suspend fun pollOnce(waitSec: Int = 0): PollResult {
        val store = HandoffStore(settings)
        val url = store.url ?: return PollResult(0, 0)
        val token = store.token ?: return PollResult(0, 0)
        val since = settings.extra("command_cursor")?.toLongOrNull() ?: 0L
        val seen = seen()
        val pending = pending()
        val response = client.pull(url, token, since, "command", waitSec)
        val changes = response.optJSONArray("changes") ?: org.json.JSONArray()
        var executed = 0; var expired = 0; var allAcked = true
        for (i in 0 until changes.length()) {
            val row = changes.optJSONObject(i) ?: continue
            if (row.optBoolean("deleted")) continue
            val p = row.optJSONObject("payload") ?: continue
            val id = p.optString("commandId").ifBlank { row.optString("id") }
            if (id.isBlank()) continue
            if (id in seen) {
                val retry = pending.optJSONObject(id) ?: continue
                val retryState = retry.optString("state")
                val retryBody = retry.optString("body")
                val acked = runCatching { client.ackCommand(url, token, id, retryState, retryBody, clock()) }.isSuccess
                if (acked) pending.remove(id) else allAcked = false
                continue
            }
            val cmd = Command(id, p.optString("routineId").takeIf { it.isNotBlank() }, p.optString("prompt"), p.optLong("dueAt"),
                p.optJSONObject("payload") ?: JSONObject(), p.optLong("expiresAt"))
            if (cmd.expiresAt <= 0L || cmd.expiresAt <= clock()) {
                // Remember before acknowledging so a failed ack never executes or counts the command twice.
                seen += id
                pending.put(id, JSONObject().put("state", "expired").put("body", ""))
                persistSeen(seen); persistPending(pending)
                val acked = runCatching { client.ackCommand(url, token, id, "expired", "", clock()) }.isSuccess
                expired++
                if (acked) pending.remove(id) else allAcked = false
            } else {
                val result = runCatching { execute(cmd) }
                val state = if (result.isSuccess) "done" else "failed"
                val body = result.getOrElse { it.message ?: it.javaClass.simpleName }
                seen += id
                pending.put(id, JSONObject().put("state", state).put("body", body))
                persistSeen(seen); persistPending(pending)
                val acked = runCatching { client.ackCommand(url, token, id, state, body, clock()) }.isSuccess
                executed++
                if (acked) pending.remove(id) else allAcked = false
            }
        }
        if (seen.size > 500) seen.removeAll(seen.take(seen.size - 500).toSet())
        persistSeen(seen); persistPending(pending)
        val cursor = response.optLong("cursor", since)
        if (allAcked && pending.length() == 0 && cursor > since) settings.setExtra("command_cursor", cursor.toString())
        return PollResult(executed, expired)
    }

    private fun seen(): MutableList<String> = (settings.extra("command_seen")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()).toMutableList()
    private fun persistSeen(seen: List<String>) = settings.setExtra("command_seen", seen.joinToString("\n"))
    private fun pending(): JSONObject = runCatching { JSONObject(settings.extra("command_pending") ?: "{}") }.getOrElse { JSONObject() }
    private fun persistPending(pending: JSONObject) = settings.setExtra("command_pending", pending.toString())
}
