package com.past9.phoneaos.server

import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import org.json.JSONObject

/**
 * Durable local command ledger (`command_ledger` extra). A command is marked `claimed` before
 * execution, the result (`done`/`failed`) is persisted before the network ack, and an unacked
 * result is retried as an ack-only operation. A `claimed` entry left by a crash is recovered as
 * `uncertain` and acked as failed without re-executing the command (at-most-once).
 */
class CommandLedger(
    private val settings: SettingsStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Entry(
        val state: String,
        val result: String = "",
        val ackState: String? = null,
        val acked: Boolean = false,
        val updatedAt: Long = 0,
    )

    fun entries(): LinkedHashMap<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        val raw = settings.extra("command_ledger") ?: return out
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return out
        val keys = obj.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val e = obj.optJSONObject(id) ?: continue
            val state = e.optString("state")
            if (state.isBlank()) continue
            out[id] = Entry(
                state = state,
                result = e.optString("result"),
                ackState = e.optString("ackState").takeIf { it.isNotBlank() && it != "null" },
                acked = e.optBoolean("acked", false),
                updatedAt = e.optLong("updatedAt", 0L),
            )
        }
        return out
    }

    fun get(id: String): Entry? = entries()[id]

    fun claim(id: String) {
        update(id, Entry(state = "claimed", result = "", ackState = null, acked = false, updatedAt = clock()))
    }

    fun recordResult(id: String, state: String, result: String) {
        val clean = result.take(16_000)
        update(id, Entry(state = state, result = clean, ackState = state, acked = false, updatedAt = clock()))
    }

    fun markUncertain(id: String) {
        update(id, Entry(state = "uncertain", result = "command_uncertain", ackState = "failed", acked = false, updatedAt = clock()))
    }

    fun markAcked(id: String, ackState: String) {
        val existing = entries()[id]
        val entry = if (existing != null) existing.copy(ackState = ackState, acked = true, updatedAt = clock())
        else Entry(state = ackState, ackState = ackState, acked = true, updatedAt = clock())
        update(id, entry)
    }

    /** Any previously `claimed` command without a persisted result is uncertain and never auto-reruns. */
    fun recoverClaims(): List<String> {
        val all = entries()
        val recovered = mutableListOf<String>()
        for ((id, entry) in all) {
            if (entry.state == "claimed") {
                all[id] = Entry(state = "uncertain", result = "command_uncertain", ackState = "failed", acked = false, updatedAt = clock())
                recovered += id
            }
        }
        if (recovered.isNotEmpty()) save(all)
        return recovered
    }

    fun unacked(): List<Pair<String, Entry>> = entries().entries.filter { !it.value.acked }.map { it.key to it.value }

    private fun update(id: String, entry: Entry) {
        val all = entries()
        all[id] = entry
        save(all)
    }

    private fun save(all: LinkedHashMap<String, Entry>) {
        // Bound persisted history while never dropping an unacked result.
        if (all.size > MAX_ENTRIES) {
            val dropCount = all.size - MAX_ENTRIES
            val removable = all.entries.filter { it.value.acked }.sortedBy { it.value.updatedAt }.take(dropCount)
            removable.forEach { all.remove(it.key) }
        }
        val obj = JSONObject()
        for ((id, entry) in all) {
            obj.put(
                id,
                JSONObject()
                    .put("state", entry.state)
                    .put("result", entry.result)
                    .put("ackState", entry.ackState ?: JSONObject.NULL)
                    .put("acked", entry.acked)
                    .put("updatedAt", entry.updatedAt),
            )
        }
        settings.setExtra("command_ledger", obj.toString())
    }

    private companion object {
        const val MAX_ENTRIES = 500
    }
}

/**
 * Pulls server-authored commands (sync entity `command`) and acknowledges them exactly once. A command is
 * executed only while unexpired and not already claimed/acked; the result is persisted to [CommandLedger]
 * before the idempotent ack, so a lost ack retries only the ack. When no server is configured this does
 * nothing, so the phone keeps working entirely offline.
 */
class CommandPoller(
    private val settings: SettingsStore,
    private val client: ServerClient = ServerClient(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val execute: suspend (Command) -> String,
) {
    data class Command(val commandId: String, val routineId: String?, val prompt: String, val dueAt: Long, val payload: JSONObject, val expiresAt: Long)
    data class PollResult(val executed: Int, val expired: Int)

    private val ledger = CommandLedger(settings, clock)

    init {
        ledger.recoverClaims()
    }

    suspend fun pollOnce(waitSec: Int = 0): PollResult {
        // Recover before any network/pull work: interrupted claims become uncertain and ack-only.
        ledger.recoverClaims()
        val store = HandoffStore(settings)
        val url = store.url ?: return PollResult(0, 0)
        val token = store.token ?: return PollResult(0, 0)
        val since = settings.extra("command_cursor")?.toLongOrNull() ?: 0L
        val seen = seen()
        val response = client.pull(url, token, since, "command", waitSec)
        val changes = response.optJSONArray("changes") ?: org.json.JSONArray()
        var executed = 0; var expired = 0; var allAcked = true

        // Ack-only retries for results persisted before a failed/offline ack.
        for ((id, entry) in ledger.unacked()) {
            val ackState = entry.ackState ?: if (entry.state == "uncertain") "failed" else entry.state
            val body = if (entry.state == "uncertain") entry.result.ifBlank { "command_uncertain" } else entry.result
            val ackResult = runCatching { client.ackCommand(url, token, id, ackState, body, clock()) }
            val acked = ackResult.isSuccess || permanentAckFailure(ackResult.exceptionOrNull())
            if (acked) {
                ledger.markAcked(id, ackState)
                if (id !in seen) seen += id
            } else {
                allAcked = false
            }
        }

        for (i in 0 until changes.length()) {
            val row = changes.optJSONObject(i) ?: continue
            if (row.optBoolean("deleted")) continue
            val p = row.optJSONObject("payload") ?: continue
            val id = p.optString("commandId").ifBlank { row.optString("id") }
            if (id.isBlank() || id in seen) continue
            // A persisted terminal result waiting for ack (or uncertain) must never re-execute.
            val existing = ledger.get(id)
            if (existing != null) {
                if (!existing.acked) allAcked = false
                continue
            }
            val cmd = Command(id, p.optString("routineId").takeIf { it.isNotBlank() }, p.optString("prompt"), timestamp(p.opt("dueAt")),
                p.optJSONObject("payload") ?: JSONObject(), timestamp(p.opt("expiresAt")))
            if (cmd.expiresAt <= 0L || cmd.expiresAt <= clock()) {
                val ackResult = runCatching { client.ackCommand(url, token, id, "expired", "", clock()) }
                val acked = ackResult.isSuccess || permanentAckFailure(ackResult.exceptionOrNull())
                expired++
                if (acked) seen += id else allAcked = false
            } else {
                ledger.claim(id)
                val result = runCatching { execute(cmd) }
                val state = if (result.isSuccess) "done" else "failed"
                val body = result.getOrElse { it.message ?: it.javaClass.simpleName }
                // Persist the result before acking so a crash/lost ack never reruns the command.
                ledger.recordResult(id, state, body)
                val ackResult = runCatching { client.ackCommand(url, token, id, state, body, clock()) }
                val acked = ackResult.isSuccess || permanentAckFailure(ackResult.exceptionOrNull())
                executed++
                if (acked) {
                    ledger.markAcked(id, state)
                    seen += id
                } else {
                    allAcked = false
                }
            }
        }
        if (seen.size > 500) seen.removeAll(seen.take(seen.size - 500).toSet())
        settings.setExtra("command_seen", seen.joinToString("\n"))
        val cursor = response.optLong("cursor", since)
        if (allAcked && cursor > since) settings.setExtra("command_cursor", cursor.toString())
        return PollResult(executed, expired)
    }

    private fun seen(): MutableList<String> = (settings.extra("command_seen")?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()).toMutableList()

    /** Server command timestamps are ISO-8601 strings; accept legacy epoch millis too. */
    private fun timestamp(raw: Any?): Long = when (raw) {
        is Number -> raw.toLong()
        is String -> {
            val s = raw.trim()
            s.toLongOrNull()
                ?: runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
                ?: 0L
        }
        else -> 0L
    }

    /** A terminal server verdict must not block the cursor forever; transient network/5xx/401 failures still retry. */
    private fun permanentAckFailure(t: Throwable?): Boolean {
        val code = (t as? ServerException)?.code ?: return false
        return code in setOf("command_expired", "not_found", "conflict", "invalid_input", "validation_error", "too_large")
    }
}
