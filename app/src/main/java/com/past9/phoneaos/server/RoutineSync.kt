package com.past9.phoneaos.server

import com.past9.phoneaos.data.TriggerRow
import org.json.JSONObject

/**
 * Keeps the personal server's routine mirror in step with the phone's own row so the server can run
 * `server`/`auto` schedules. Only recurrence kinds the server scheduler understands are pushed; phone-only
 * kinds (watcher scripts, email/notification triggers, wake-ups, card refreshes, nightly) stay local. Without a
 * configured server every call is a no-op, so phone routines keep working unchanged offline. Failures are logged
 * by the caller and never discard the local row.
 */
object RoutineSync {
    val SERVER_KINDS = setOf("at", "daily", "weekly", "interval")

    fun supported(row: TriggerRow): Boolean = row.kind in SERVER_KINDS

    /** Push one routine definition (create or update). Returns the server response or null when skipped. */
    fun push(link: ServerLink, row: TriggerRow, client: ServerClient = ServerClient()): JSONObject? {
        if (!link.configured || row.id <= 0L || !supported(row)) return null
        val base = link.url ?: return null
        val token = link.token ?: return null
        val body = JSONObject()
            .put("routineId", row.id.toString())
            .put("name", row.name)
            .put("prompt", row.prompt)
            .put("location", row.location.takeIf { it in setOf("phone", "server", "auto") } ?: "phone")
            .put("enabled", row.enabled)
            .put("schedule", JSONObject().put("kind", row.kind).put("spec", row.spec))
        return client.request(base, token, "POST", "/routines", body)
    }

    /** Remove the routine from the server mirror; a missing row is fine (the delete is idempotent). */
    fun delete(link: ServerLink, routineId: Long, client: ServerClient = ServerClient()): Boolean {
        if (!link.configured || routineId <= 0L) return false
        val base = link.url ?: return false
        val token = link.token ?: return false
        return try {
            client.request(base, token, "DELETE", "/routines/$routineId")
            true
        } catch (e: ServerException) {
            if (e.code == "not_found") true else throw e
        }
    }
}
