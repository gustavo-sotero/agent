package com.past9.phoneaos.agent

import com.past9.phoneaos.data.MemoryRow
import org.json.JSONArray
import org.json.JSONObject

/** Two-level memory rules: essential block budget, site-fact normalization and dedupe. */
object MemoryRules {
    const val MAX_ESSENTIAL_BYTES = 8 * 1024
    const val MAX_SITE_FACTS = 5

    fun normalizeText(s: String): String = s.lowercase().replace(Regex("\\s+"), " ").trim()

    /** Host plus parent domain, lowercased: shop.example.co.za -> example.co.za; app.foo.com -> foo.com. */
    fun normalizeSite(raw: String): String {
        val host = raw.trim().lowercase().trimEnd('.').removePrefix("www.")
            .removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore(':')
        if (host.isEmpty()) return ""
        val parts = host.split('.').filter { it.isNotBlank() }
        if (parts.size <= 2) return host
        val secondLast = parts[parts.size - 2]
        val take = if (secondLast in setOf("co", "com", "org", "net", "gov", "ac") && parts.last().length == 2) 3 else 2
        return parts.takeLast(take).joinToString(".")
    }

    fun siteKeyFromUrl(url: String): String = normalizeSite(url)

    fun essentialRows(rows: List<MemoryRow>): List<MemoryRow> = rows.filter { it.essential }.sortedWith(compareByDescending<MemoryRow> { it.updatedAt }.thenBy { it.id })

    /** The `<agent_memories count="N">` block as compact JSON, or null when over the 8 KB budget. */
    fun essentialBlock(rows: List<MemoryRow>): String? {
        val list = essentialRows(rows)
        val arr = JSONArray()
        list.forEach { m ->
            arr.put(JSONObject().put("id", m.id).put("text", "${m.title}: ${m.body}").put("origin", m.source).put("site", m.site ?: JSONObject.NULL))
        }
        val payload = JSONObject().put("memories", arr).toString()
        val body = "<agent_memories count=\"${list.size}\">$payload</agent_memories>"
        return if (body.toByteArray(Charsets.UTF_8).size > MAX_ESSENTIAL_BYTES) null else body
    }

    /** Would saving [candidate] as essential keep the block within budget? No partial truncation. */
    fun fitsEssential(existing: List<MemoryRow>, candidate: MemoryRow): Boolean {
        val next = existing.map { if (it.title.equals(candidate.title, true) || (candidate.id != 0L && it.id == candidate.id)) candidate.copy(id = it.id) else it }
        val all = if (next.any { it.title.equals(candidate.title, true) || (candidate.id != 0L && it.id == candidate.id) }) next else next + candidate.copy(id = 0)
        return essentialBlock(all) != null
    }

    fun siteFacts(rows: List<MemoryRow>, url: String): List<MemoryRow> {
        val site = siteKeyFromUrl(url)
        if (site.isEmpty()) return emptyList()
        return rows.filter { !it.essential && it.site != null && normalizeSite(it.site!!) == site }
            .sortedByDescending { it.updatedAt }.take(MAX_SITE_FACTS)
    }

    /** Enforces the 5-facts-per-site cap at write time; updating an existing fact on the same site is always allowed. */
    fun fitsSiteFacts(rows: List<MemoryRow>, candidate: MemoryRow): Boolean {
        val site = candidate.site?.let { normalizeSite(it) }?.takeIf { it.isNotEmpty() } ?: return true
        fun sameRow(m: MemoryRow): Boolean = (candidate.id != 0L && m.id == candidate.id) || (candidate.title.isNotBlank() && m.title.equals(candidate.title, true))
        val existingOnSite = rows.any { sameRow(it) && it.site != null && normalizeSite(it.site!!) == site }
        if (existingOnSite) return true
        val others = rows.count { !it.essential && !sameRow(it) && it.site != null && normalizeSite(it.site!!) == site }
        return others < MAX_SITE_FACTS
    }

    /** Model-facing block for facts remembered about exactly this site's origin, or null when none match. */
    fun siteFactsBlock(rows: List<MemoryRow>, url: String): String? {
        val site = siteKeyFromUrl(url)
        val facts = siteFacts(rows, url)
        if (site.isEmpty() || facts.isEmpty()) return null
        return buildString {
            appendLine("SITE FACTS for $site (remembered from earlier visits; max $MAX_SITE_FACTS):")
            facts.forEach { appendLine("- ${it.title}: ${it.body.take(300)}") }
        }.trim()
    }

    fun isDuplicate(rows: List<MemoryRow>, text: String, exceptId: Long = -1): Boolean {
        val n = normalizeText(text)
        return rows.any { it.id != exceptId && normalizeText(it.title + " " + it.body) == n }
    }
}
