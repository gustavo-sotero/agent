package com.past9.phoneaos.server

import org.json.JSONObject
import java.io.File

/**
 * File-backed cache for read-only summaries received from the personal server (lists, cards, sync summaries).
 * It is never the authority: writes always go to the server API, and sign-out clears everything.
 * Values must never contain tokens or secrets; the caller stores only the summary payload.
 */
class ServerCache(private val file: File, private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Entry(val value: JSONObject, val at: Long, val ttlMs: Long) {
        fun fresh(now: Long) = now - at < ttlMs
    }

    @Synchronized
    fun put(key: String, value: JSONObject, ttlMs: Long = 5 * 60_000L) {
        val root = load()
        root.put(key, JSONObject().put("at", clock()).put("ttl", ttlMs).put("value", value))
        save(root)
    }

    @Synchronized
    fun get(key: String): JSONObject? {
        val e = load().optJSONObject(key) ?: return null
        val at = e.optLong("at"); val ttl = e.optLong("ttl", 0L)
        if (ttl <= 0L || clock() - at >= ttl) return null
        return e.optJSONObject("value")
    }

    @Synchronized
    fun remove(key: String) {
        val root = load()
        if (root.has(key)) { root.remove(key); save(root) }
    }

    @Synchronized
    fun clear() {
        if (file.exists()) file.delete()
    }

    private fun load(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    private fun save(root: JSONObject) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) { file.writeText(root.toString()); tmp.delete() }
    }
}
