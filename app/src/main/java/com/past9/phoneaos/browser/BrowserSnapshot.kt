package com.past9.phoneaos.browser

import org.json.JSONArray
import org.json.JSONObject

/**
 * A page snapshot with stable refs and a compact diff against the previous read of the same tab.
 * Refs are assigned by the page once and kept on the element (`data-agent-ref`), so a second read
 * never renumbers them; an element that disappeared or changed produces a `stale_ref` error when acted on.
 */
data class PageRef(val ref: String, val role: String, val name: String, val tag: String = "", val text: String = "")

data class PageSnapshot(
    val url: String,
    val title: String,
    val els: String,
    val text: String,
    val refs: List<PageRef>,
)

data class SnapshotDiff(
    val added: List<PageRef>,
    val changed: List<String>,
    val removed: List<String>,
    val wordChanges: Int,
    val fullFallback: Boolean = false,
)

object BrowserSnapshot {
    const val MAX_REFS = 200
    const val MAX_TEXT = 20_000
    const val MAX_NODES = 10_000
    const val MAX_BYTES = 128 * 1024
    const val MAX_DIFF = 600
    const val FALLBACK_RATIO = 0.6
    val MODES = setOf("auto", "diff", "full")

    private fun byteLen(s: String): Int = s.toByteArray(Charsets.UTF_8).size

    /** Cut [s] so its UTF-8 form fits in [maxBytes], never splitting a character. */
    fun fitBytes(s: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (byteLen(s) <= maxBytes) return s
        val suffix = "\n…(truncated)"
        val budget = (maxBytes - byteLen(suffix)).coerceAtLeast(0)
        var used = 0
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val chunk = String(Character.toChars(cp))
            val n = byteLen(chunk)
            if (used + n > budget) break
            sb.append(chunk); used += n; i += Character.charCount(cp)
        }
        return sb.toString() + suffix
    }

    private fun fitLinesBytes(s: String, maxLines: Int, maxBytes: Int): String {
        val lines = s.lineSequence().take(maxLines).toList()
        return fitBytes(lines.joinToString("\n"), maxBytes)
    }

    fun parse(raw: String): PageSnapshot? {
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val els = fitLinesBytes(o.optString("els"), MAX_NODES, MAX_BYTES / 2)
        val refs = mutableListOf<PageRef>()
        val arr = o.optJSONArray("refs")
        if (arr != null) {
            for (i in 0 until minOf(arr.length(), MAX_REFS)) {
                val r = arr.optJSONObject(i) ?: continue
                val ref = r.optString("ref")
                if (ref.isNotBlank()) refs += PageRef(ref, r.optString("role"), r.optString("name").take(120), r.optString("tag").take(40), r.optString("text").take(240))
            }
        } else {
            // Fallback for snapshots taken before refs were sent as JSON: "[3] button \"Save\"".
            Regex("""^\[(\d+)]\s+(\S+)\s+"(.*)"""").findAll(els).take(MAX_REFS).forEach { m ->
                refs += PageRef(m.groupValues[1], m.groupValues[2], m.groupValues[3].take(120))
            }
        }
        return PageSnapshot(
            url = fitBytes(o.optString("url"), 2_048),
            title = fitBytes(o.optString("title"), 500),
            els = els,
            text = fitBytes(o.optString("text"), maxOf(MAX_TEXT, MAX_BYTES / 2)).take(MAX_TEXT),
            refs = refs,
        )
    }

    private fun words(s: String): List<String> = s.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }

    fun diff(old: PageSnapshot, new: PageSnapshot): SnapshotDiff {
        if (old.url != new.url) return SnapshotDiff(emptyList(), emptyList(), emptyList(), 0, fullFallback = true)
        val oldByRef = old.refs.associateBy { it.ref }
        val newByRef = new.refs.associateBy { it.ref }
        val added = new.refs.filter { it.ref !in oldByRef }
        val removed = old.refs.filter { it.ref !in newByRef }.map { describe(it) }
        val changed = new.refs.mapNotNull { n ->
            val o = oldByRef[n.ref] ?: return@mapNotNull null
            if (o.role != n.role || o.name != n.name || o.tag != n.tag) describe(n) else null
        }
        // Word-level change count: symmetric difference of word multisets, bounded by MAX_DIFF.
        val oldWords = words(old.text).groupingBy { it }.eachCount()
        val newWords = words(new.text).groupingBy { it }.eachCount()
        var changes = 0
        for (k in oldWords.keys + newWords.keys) {
            val d = kotlin.math.abs((oldWords[k] ?: 0) - (newWords[k] ?: 0))
            if (d > 0) changes += d
            if (changes >= MAX_DIFF) { changes = MAX_DIFF; break }
        }
        val total = maxOf(old.refs.size, new.refs.size, 1)
        val touched = added.size + changed.size + removed.size
        val totalWords = maxOf(oldWords.values.sum(), newWords.values.sum(), 1)
        // Same skeleton but the visible text was overhauled: a diff would hide that from the model, so fall back full.
        val textFallback = touched == 0 && changes > 0 && changes.toDouble() / totalWords > FALLBACK_RATIO
        val fallback = textFallback || touched.toDouble() / total > FALLBACK_RATIO
        return SnapshotDiff(
            added = added.take(MAX_DIFF),
            changed = changed.take(MAX_DIFF),
            removed = removed.take(MAX_DIFF),
            wordChanges = changes,
            fullFallback = fallback,
        )
    }

    private fun describe(r: PageRef) = "${r.ref} ${r.role} \"${r.name}\""

    private fun refsJson(refs: List<PageRef>): JSONArray = JSONArray().also { a ->
        refs.take(MAX_REFS).forEach { r ->
            a.put(JSONObject().put("ref", r.ref).put("role", r.role).put("name", r.name)
                .apply { if (r.tag.isNotEmpty()) put("tag", r.tag); if (r.text.isNotEmpty()) put("text", r.text) })
        }
    }

    /** JSON for the `browser_read` tool. Unknown mode returns an invalid_input error object. Always within the byte budget. */
    fun render(new: PageSnapshot, old: PageSnapshot?, mode: String): JSONObject {
        if (mode !in MODES) return JSONObject().put("error", JSONObject().put("code", "invalid_input").put("message", "mode must be auto, diff or full"))
        val out = JSONObject()
        out.put("url", fitBytes(new.url, 2_048)); out.put("title", fitBytes(new.title, 500))
        out.put("refs", refsJson(new.refs))
        out.put("text", fitBytes(new.text, MAX_TEXT))
        val d = if (old == null || mode == "full") null else diff(old, new)
        val full = d == null || d.fullFallback
        out.put("full", full)
        if (d != null && !d.fullFallback) {
            out.put("diff", JSONObject()
                .put("added", refsJson(d.added))
                .put("changed", JSONArray(d.changed))
                .put("removed", JSONArray(d.removed))
                .put("wordChanges", d.wordChanges))
        }
        if (full) out.put("els", fitLinesBytes(new.els, MAX_NODES, MAX_BYTES / 2))
        // Enforce the real serialized byte budget without ever cutting JSON mid-token.
        var s = out.toString()
        if (byteLen(s) > MAX_BYTES) {
            val excess = byteLen(s) - MAX_BYTES + 256
            val text = out.optString("text")
            if (text.isNotEmpty()) {
                out.put("text", fitBytes(text, (byteLen(text) - excess).coerceAtLeast(64)))
                out.put("truncated", true)
                s = out.toString()
            }
        }
        if (byteLen(s) > MAX_BYTES) {
            val excess = byteLen(s) - MAX_BYTES + 256
            val els = out.optString("els")
            if (els.isNotEmpty()) {
                out.put("els", fitBytes(els, (byteLen(els) - excess).coerceAtLeast(64)))
                out.put("truncated", true)
                s = out.toString()
            }
        }
        if (byteLen(s) > MAX_BYTES) {
            out.put("refs", refsJson(new.refs.take(20)))
            out.put("refsTruncated", true)
            s = out.toString()
        }
        return out
    }

    /**
     * Render and serialize so the returned text is valid JSON and fits [maxChars] characters (and MAX_BYTES bytes).
     * Trimming removes/truncates text, els and refs inside the JSON model, never by slicing the serialized string.
     */
    fun renderWithin(new: PageSnapshot, old: PageSnapshot?, mode: String, maxChars: Int = 14_000): String =
        encodeWithin(render(new, old, mode), maxChars)

    /** Serialize [out] as valid JSON within [maxChars] characters and MAX_BYTES bytes, trimming model fields only. */
    fun encodeWithin(input: JSONObject, maxChars: Int = 14_000): String {
        val out = if (input.has("error")) return input.toString() else JSONObject(input.toString())
        fun tooBig(s: String) = s.length > maxChars || byteLen(s) > MAX_BYTES
        var s = out.toString()
        if (!tooBig(s)) return s
        val excess = maxOf(s.length - maxChars, byteLen(s) - MAX_BYTES)
        val text = out.optString("text")
        if (text.isNotEmpty()) {
            out.put("text", fitBytes(text, (byteLen(text) - excess - 128).coerceAtLeast(0)))
            out.put("truncated", true)
            s = out.toString()
        }
        if (tooBig(s)) {
            val els = out.optString("els")
            if (els.isNotEmpty()) {
                val over = maxOf(s.length - maxChars, byteLen(s) - MAX_BYTES)
                out.put("els", fitBytes(els, (byteLen(els) - over - 128).coerceAtLeast(0)))
                out.put("truncated", true)
                s = out.toString()
            }
        }
        if (tooBig(s)) {
            val arr = out.optJSONArray("refs")
            if (arr != null) {
                val keep = JSONArray()
                for (i in 0 until minOf(arr.length(), 10)) keep.put(arr.get(i))
                out.put("refs", keep)
                out.put("refsTruncated", true)
                s = out.toString()
            }
        }
        if (tooBig(s)) {
            out.remove("diff"); out.remove("els"); out.put("text", ""); out.put("truncated", true)
            s = out.toString()
        }
        if (tooBig(s)) {
            val minimal = JSONObject()
            minimal.put("truncated", true)
            minimal.put("url", fitBytes(out.optString("url"), (maxChars / 4).coerceAtLeast(16)))
            minimal.put("title", fitBytes(out.optString("title"), 80))
            if (out.has("full")) minimal.put("full", out.opt("full"))
            if (out.has("dialog")) minimal.put("dialog", out.opt("dialog"))
            if (out.has("consent")) minimal.put("consent", out.opt("consent"))
            s = minimal.toString()
        }
        return s
    }
}
