package com.past9.phoneaos.server

import org.json.JSONObject
import java.io.File

/** Process-wide lock: multiple ServerLink instances share the same cache file. */
private val SERVER_CACHE_LOCK = Any()

/** Stable cache keys for read-only server summaries consumed by the app. */
object ServerCacheKeys {
    const val STATUS = "status"
    const val DASHBOARD = "dashboard"
    const val ACTIVITY = "activity"
    const val MEETINGS = "meetings"
    const val ROOMS = "rooms"
}

/**
 * File-backed cache for read-only summaries received from the personal server (lists, cards, sync summaries).
 * It is never the authority: writes always go to the server API, and sign-out clears everything.
 * Values must never contain tokens or secrets; the caller stores only the summary payload.
 *
 * Disk persistence is synchronous and atomic (temp file + rename), so a fresh instance sees previous values
 * and an invalidation survives process death. Invalidating `meetings` also drops nested keys such as
 * `meetings:<id>`; expired entries are dropped on read.
 */
class ServerCache(private val file: File, private val clock: () -> Long = { System.currentTimeMillis() }) {
    data class Entry(val value: JSONObject, val at: Long, val ttlMs: Long) {
        fun fresh(now: Long) = now - at < ttlMs
    }

    fun put(key: String, value: JSONObject, ttlMs: Long = 5 * 60_000L) = synchronized(SERVER_CACHE_LOCK) {
        if (key.isBlank()) return
        val root = load()
        root.put(key, JSONObject().put("at", clock()).put("ttl", ttlMs).put("value", value))
        save(root)
    }

    fun get(key: String): JSONObject? = synchronized(SERVER_CACHE_LOCK) {
        val root = load()
        val e = root.optJSONObject(key) ?: return null
        val at = e.optLong("at")
        val ttl = e.optLong("ttl", 0L)
        if (ttl <= 0L || clock() - at >= ttl) {
            root.remove(key)
            runCatching { save(root) }
            return null
        }
        return e.optJSONObject("value")
    }

    /** Reads a cached value without deleting an expired copy from disk. */
    fun peek(key: String): JSONObject? = synchronized(SERVER_CACHE_LOCK) {
        val e = load().optJSONObject(key) ?: return null
        val at = e.optLong("at")
        val ttl = e.optLong("ttl", 0L)
        if (ttl <= 0L || clock() - at >= ttl) return null
        return e.optJSONObject("value")
    }

    /**
     * Removes one key (and any nested keys sharing its `key:` prefix) from memory/disk.
     * Returns true when at least one entry was removed.
     */
    fun invalidate(key: String): Boolean = synchronized(SERVER_CACHE_LOCK) {
        if (key.isBlank()) return false
        val root = load()
        val keys = root.keys().asSequence().filter { it == key || it.startsWith("$key:") }.toList()
        if (keys.isEmpty()) return false
        keys.forEach { root.remove(it) }
        save(root)
        return true
    }

    /** Invalidates every key matching [prefix] (for example all `meetings:` details). */
    fun invalidatePrefix(prefix: String): Int = synchronized(SERVER_CACHE_LOCK) {
        if (prefix.isBlank()) return 0
        val root = load()
        val keys = root.keys().asSequence().filter { it == prefix || it.startsWith("$prefix:") }.toList()
        if (keys.isEmpty()) return 0
        keys.forEach { root.remove(it) }
        save(root)
        return keys.size
    }

    fun invalidateAll() = clear()

    /** Keys currently present on disk (including expired ones not yet read). */
    fun keys(): Set<String> = synchronized(SERVER_CACHE_LOCK) { load().keys().asSequence().toSet() }

    fun clear() = synchronized(SERVER_CACHE_LOCK) {
        if (file.exists()) file.delete()
    }

    private fun load(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    private fun save(root: JSONObject) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(root.toString())
            tmp.delete()
        }
    }
}
