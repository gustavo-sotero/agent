package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import org.json.JSONArray
import org.json.JSONObject

data class WatchCitationRecord(val source: String, val url: String, val time: String, val sha256: String, val digest: String)

data class WatchEvidenceRecord(
    val id: String,
    val topicId: String,
    val sourceUrl: String,
    val changed: Boolean,
    val relevant: Boolean,
    val summary: String,
    val citations: List<WatchCitationRecord>,
    val capturedAt: String,
    val updatedAt: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("topicId", topicId).put("sourceUrl", sourceUrl)
        .put("changed", changed).put("relevant", relevant).put("summary", summary)
        .put("capturedAt", capturedAt).put("updatedAt", updatedAt)
        .put("citations", JSONArray().apply {
            citations.forEach { c -> put(JSONObject().put("source", c.source).put("url", c.url).put("time", c.time)
                .put("sha256", c.sha256).put("digest", c.digest)) }
        })
}

/**
 * Consumes the server's read-only `watch_evidence` sync summaries into the bounded file cache. The cache is never
 * the authority: it only mirrors cited summaries for the sentinel screen when the live route is unavailable, is
 * filtered to complete citations (source, url, time, sha256, digest), hides uncited rows and is cleared on forget,
 * sign-out and TTL expiry. Local watcher scripts never touch this path.
 */
class WatchEvidenceSync(
    private val settings: SettingsStore,
    private val cache: ServerCache,
    private val client: ServerClient = ServerClient(),
) {
    data class PullResult(val pulled: Boolean = false, val added: Int = 0, val updated: Int = 0, val removed: Int = 0, val cursor: Long = 0)

    @Synchronized
    fun pull(waitSec: Int = 0): PullResult {
        val store = HandoffStore(settings)
        val base = store.url ?: return PullResult()
        val token = store.token ?: return PullResult()
        val root = loadRoot()
        val since = root.optLong("cursor", 0L)
        val response = client.pull(base, token, since, ENTITY, waitSec)
        val items = root.optJSONObject("items") ?: JSONObject()
        val changes = response.optJSONArray("changes") ?: JSONArray()
        var added = 0; var updated = 0; var removed = 0
        for (i in 0 until changes.length()) {
            val row = changes.optJSONObject(i) ?: continue
            if (row.optString("entity").isNotBlank() && row.optString("entity") != ENTITY) continue
            val payload = row.optJSONObject("payload") ?: JSONObject()
            val id = row.optString("id").ifBlank { payload.optString("id") }.trim()
            if (id.isEmpty()) continue
            if (row.optBoolean("deleted") || payload.optBoolean("deleted")) {
                if (items.has(id)) { items.remove(id); removed++ }
                continue
            }
            val record = recordFromPayload(id, row, payload) ?: continue
            val existed = items.has(id)
            items.put(id, record.toJson())
            if (existed) updated++ else added++
        }
        prune(items)
        val nextCursor = response.optLong("cursor", since)
        cache.put(KEY, JSONObject().put("cursor", nextCursor).put("items", items), CACHE_TTL_MS)
        return PullResult(pulled = true, added = added, updated = updated, removed = removed, cursor = nextCursor)
    }

    /** Read cached cited evidence, newest first; filtered to one topic when [topicId] is given. */
    @Synchronized
    fun cached(topicId: String? = null): List<WatchEvidenceRecord> {
        val items = cache.get(KEY)?.optJSONObject("items") ?: return emptyList()
        return items.keys().asSequence().mapNotNull { k -> items.optJSONObject(k)?.let { fromJson(it) } }
            .filter { topicId == null || it.topicId == topicId }
            .sortedWith(compareByDescending<WatchEvidenceRecord> { it.capturedAt }.thenByDescending { it.id })
            .toList()
    }

    @Synchronized
    fun cursor(): Long = cache.get(KEY)?.optLong("cursor", 0L) ?: 0L

    /** Forget one topic's cached evidence immediately (called after the server delete succeeds). */
    @Synchronized
    fun forgetTopic(topicId: String): Int {
        if (topicId.isBlank()) return 0
        val root = cache.get(KEY) ?: return 0
        val items = root.optJSONObject("items") ?: return 0
        val matching = items.keys().asSequence().filter { k -> items.optJSONObject(k)?.optString("topicId") == topicId }.toList()
        matching.forEach { items.remove(it) }
        cache.put(KEY, root, CACHE_TTL_MS)
        return matching.size
    }

    @Synchronized
    fun forgetAll() {
        cache.remove(KEY)
    }

    private fun loadRoot(): JSONObject {
        val cached = cache.get(KEY) ?: return JSONObject().put("cursor", 0L).put("items", JSONObject())
        return JSONObject().put("cursor", cached.optLong("cursor", 0L)).put("items", cached.optJSONObject("items") ?: JSONObject())
    }

    private fun prune(items: JSONObject) {
        if (items.length() <= MAX_ITEMS) return
        val oldest = items.keys().asSequence().mapNotNull { k ->
            items.optJSONObject(k)?.let { k to it.optString("updatedAt").ifBlank { it.optString("capturedAt") } }
        }.sortedBy { it.second }
        oldest.take(items.length() - MAX_ITEMS).forEach { items.remove(it.first) }
    }

    private fun recordFromPayload(id: String, row: JSONObject, payload: JSONObject): WatchEvidenceRecord? {
        val citations = parseCitations(payload.optJSONArray("citations"))
        if (citations.isEmpty()) return null
        val updatedAt = clean(payload.optString("updatedAt").ifBlank { row.optString("stamp") }, 80)
        val capturedAt = clean(payload.optString("capturedAt").ifBlank { updatedAt.ifBlank { citations.first().time } }, 80)
        val sourceUrl = clean(payload.optString("sourceUrl"), 2048).ifBlank { citations.first().url }
        return WatchEvidenceRecord(
            id = id, topicId = clean(payload.optString("topicId"), 128),
            sourceUrl = sourceUrl, changed = payload.optBoolean("changed"), relevant = payload.optBoolean("relevant"),
            summary = clean(payload.optString("summary"), 500), citations = citations,
            capturedAt = capturedAt, updatedAt = updatedAt,
        )
    }

    private fun fromJson(o: JSONObject): WatchEvidenceRecord? {
        val id = o.optString("id").trim(); if (id.isEmpty()) return null
        val citations = parseCitations(o.optJSONArray("citations"))
        if (citations.isEmpty()) return null
        return WatchEvidenceRecord(
            id = id, topicId = clean(o.optString("topicId"), 128),
            sourceUrl = clean(o.optString("sourceUrl"), 2048).ifBlank { citations.first().url },
            changed = o.optBoolean("changed"), relevant = o.optBoolean("relevant"),
            summary = clean(o.optString("summary"), 500), citations = citations,
            capturedAt = clean(o.optString("capturedAt"), 80), updatedAt = clean(o.optString("updatedAt"), 80),
        )
    }

    private fun parseCitations(arr: JSONArray?): List<WatchCitationRecord> {
        if (arr == null) return emptyList()
        val out = ArrayList<WatchCitationRecord>()
        for (i in 0 until arr.length()) {
            if (out.size >= MAX_CITATIONS) break
            val c = arr.optJSONObject(i) ?: continue
            val source = clean(c.optString("source"), 512)
            val sourceUrl = source.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }.orEmpty()
            val url = clean(c.optString("url"), 2048).ifBlank { sourceUrl }
            val time = clean(c.optString("time"), 80)
            val sha256 = clean(c.optString("sha256"), 128)
            val digest = clean(c.optString("digest"), 256)
            if (source.isBlank() || url.isBlank() || time.isBlank() || sha256.isBlank() || digest.isBlank()) continue
            out += WatchCitationRecord(source, url, time, sha256, digest)
        }
        return out
    }

    private fun clean(raw: String, max: Int): String =
        raw.filter { it == '\n' || it == '\t' || it.code >= 0x20 }.trim().take(max)

    companion object {
        const val ENTITY = "watch_evidence"
        const val KEY = "watch_evidence"
        const val MAX_ITEMS = 300
        const val MAX_CITATIONS = 20
        const val CACHE_TTL_MS = 90L * 24 * 60 * 60 * 1000

        /** Context-bound cache used by the UI and background sync loop (cleared by sign-out). */
        fun forContext(context: Context): WatchEvidenceSync =
            WatchEvidenceSync(com.past9.phoneaos.App.graph(context).settings, ServerLink.cache(context))
    }
}
