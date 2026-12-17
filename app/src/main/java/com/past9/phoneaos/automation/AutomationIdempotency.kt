package com.past9.phoneaos.automation

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Remembers which automation requests already started a run, so a retry carrying the same clientMessageId gets the
 * same run id instead of firing twice. Kept in a small JSON file when one is given, so a restart of the app does not
 * forget the day's requests. Bounded to [maxEntries] (oldest evicted first).
 */
class AutomationIdempotency(
    private val file: File? = null,
    private val maxEntries: Int = 500,
    private val ttlMs: Long = 24 * 60 * 60 * 1000L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry(val fingerprint: String, val runId: String, val at: Long)

    private val entries = LinkedHashMap<String, Entry>()
    private val lock = Any()

    init { load() }

    sealed class Claim {
        data class Fresh(val runId: String) : Claim()
        data class Replay(val runId: String) : Claim()
        object Conflict : Claim()
    }

    /** Check the id without starting anything: a replay returns the old run id, a changed request conflicts. */
    fun lookup(id: String, fingerprint: String): Claim? = synchronized(lock) {
        prune()
        val e = entries[id] ?: return null
        if (e.fingerprint == fingerprint) Claim.Replay(e.runId) else Claim.Conflict
    }

    /** Remember a freshly started run. Returns false only when the id was taken meanwhile by another request. */
    fun remember(id: String, fingerprint: String, runId: String): Boolean = synchronized(lock) {
        prune()
        val e = entries[id]
        if (e != null) return e.fingerprint == fingerprint
        entries[id] = Entry(fingerprint, runId, clock())
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        save()
        true
    }

    /** One fingerprint for kind + target + payload: different requests may not share an id. */
    fun fingerprint(kind: String, target: String, payload: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest("$kind\n$target\n$payload".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Serialize a whole claim+fire so two simultaneous identical calls cannot both start. */
    fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

    private fun prune() {
        val cutoff = clock() - ttlMs
        entries.entries.removeAll { it.value.at < cutoff }
    }

    private fun load() {
        val f = file ?: return
        runCatching {
            if (!f.exists()) return
            val root = JSONObject(f.readText())
            val obj = root.optJSONObject("entries") ?: return
            val cutoff = clock() - ttlMs
            for (key in obj.keys()) {
                val o = obj.optJSONObject(key) ?: continue
                val at = o.optLong("at", 0L)
                if (at < cutoff) continue
                entries[key] = Entry(o.optString("fingerprint"), o.optString("runId"), at)
            }
        }
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val obj = JSONObject()
            entries.forEach { (k, v) -> obj.put(k, JSONObject().put("fingerprint", v.fingerprint).put("runId", v.runId).put("at", v.at)) }
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(JSONObject().put("version", 1).put("entries", obj).toString())
            if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
        }
    }
}
