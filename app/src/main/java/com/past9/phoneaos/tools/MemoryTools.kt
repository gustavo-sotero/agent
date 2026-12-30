package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.bool
import com.past9.phoneaos.agent.enumOf
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.data.MemoryDao
import com.past9.phoneaos.data.MemoryRow
import org.json.JSONObject

/**
 * On-device recall: keyword overlap with weight for title, tags and recency. Tags are how a page answers to other
 * words (a page tagged "car, vehicle, auto" is found by any of them), so a whole tag found in the question counts
 * extra, and plurals match their singular ("cars" finds "car").
 */
object Recall {
    private val stop = setOf("the", "a", "an", "and", "or", "to", "of", "in", "on", "for", "is", "it", "my", "me", "i", "you", "what", "do", "with", "at", "be", "this", "that", "can", "please")
    /** A word's plain form: no plural s, "ies" to "y", no "ing"/"ed" on longer words. */
    fun stem(w: String): String = when {
        w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
        w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") && !w.endsWith("us") -> w.dropLast(1)
        else -> w
    }
    fun terms(q: String) = q.lowercase().split(Regex("[^\\p{L}\\p{N}@.]+")).filter { it.length > 1 && it !in stop }.map { stem(it.trimEnd('.')) }.filter { it.length > 1 }.toSet()

    fun rank(query: String, rows: List<MemoryRow>, limit: Int): List<MemoryRow> = rankAt(query, rows, limit, System.currentTimeMillis())

    /** The same ranking with one fixed clock, so a paged search and a plain [rank] agree on recency. */
    fun rankAt(query: String, rows: List<MemoryRow>, limit: Int, now: Long): List<MemoryRow> {
        if (terms(query).isEmpty()) return rows.take(limit)
        return rows.mapIndexedNotNull { i, m -> score(query, m, now).takeIf { it >= 1.0 }?.let { Triple(m, it, i) } }
            .sortedWith(compareByDescending<Triple<MemoryRow, Double, Int>> { it.second }.thenBy { it.third })
            .take(limit).map { it.first }
    }

    /**
     * One page's score, the exact formula [rank] has always used. A caller walking pages keeps one [now] so the
     * recency term cannot reorder rows between pages.
     */
    fun score(query: String, m: MemoryRow, now: Long): Double {
        val q = terms(query); if (q.isEmpty()) return 0.0
        val words = " " + query.lowercase().replace(Regex("[^\\p{L}\\p{N}@.]+"), " ").trim() + " "
        val title = terms(m.title); val body = terms(m.body); val topics = terms(m.topics)
        var s = 0.0
        q.forEach { t ->
            if (t in title) s += 3; if (t in topics) s += 2; if (t in body) s += 1
            if (t.length > 3 && (m.body.contains(t, true) || m.title.contains(t, true))) s += 0.5
        }
        // A whole tag (or alias) said in the question: "my vehicle insurance" against the tag "vehicle".
        m.topics.split(',').map { it.trim().lowercase() }.filter { it.length > 2 }.distinct().forEach { tag ->
            if (words.contains(" $tag ") || (tag.endsWith("s").not() && words.contains(" ${tag}s "))) s += 2.5
        }
        if (m.pinned) s += 0.5
        s += 0.3 / (1 + (now - m.updatedAt) / 86_400_000.0)
        return s
    }

    fun format(m: MemoryRow) = "#${m.id} [${m.kind}${if (m.pinned) ", pinned" else ""}] ${m.title}: ${m.body}" + if (m.topics.isNotBlank()) " (topics: ${m.topics})" else ""
}

private suspend fun ToolContext.memList(dao: MemoryDao) = memoryStaging?.list(dao) ?: dao.list()
private suspend fun ToolContext.memGet(dao: MemoryDao, id: Long) = memoryStaging?.get(dao, id) ?: dao.get(id)
private suspend fun ToolContext.memByTitle(dao: MemoryDao, title: String) = memoryStaging?.byTitle(dao, title) ?: dao.byTitle(title)
private suspend fun ToolContext.memInsert(dao: MemoryDao, row: MemoryRow) = memoryStaging?.insert(dao, row) ?: dao.insert(row)
private suspend fun ToolContext.memUpdate(dao: MemoryDao, row: MemoryRow) { memoryStaging?.update(dao, row) ?: dao.update(row) }
private suspend fun ToolContext.memDelete(dao: MemoryDao, id: Long) { memoryStaging?.delete(dao, id) ?: dao.delete(id) }

class MemorySearchTool(private val dao: MemoryDao) : Tool {
    override val spec = ToolSpec("memory_search", "Search everything you have remembered about the user (facts, preferences, people, decisions). Search before asking the user anything they may already have told you.",
        schema(listOf("query"), "query" to str("What to recall, in plain words"), "limit" to int("Max results, default 8"),
            "site" to str("Optional site filter (host or URL) for site facts")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val q = input.optString("query")
        val siteFilter = input.optString("site").takeIf { it.isNotBlank() }?.let { com.past9.phoneaos.agent.MemoryRules.normalizeSite(it) }
        val rows = ctx.memList(dao).filter { com.past9.phoneaos.agent.AgentTeam.inScope(it, ctx.memoryScope) }
            .let { list -> if (siteFilter == null) list else list.filter { it.site == siteFilter } }
        val hits = Recall.rank(q, rows, input.optInt("limit", 8))
        ctx.activity("Searched memory for \"$q\" · ${hits.size} found", JSONObject().put("tool", "memory"))
        return if (hits.isEmpty()) "No memories match." else hits.joinToString("\n") { Recall.format(it) }
    }
}

/** Wiki links in a memory page: [[Name]]. */
val wikiLink = Regex("""\[\[([^\]|]+)(?:\|[^\]]*)?]]""")
fun linksIn(body: String) = wikiLink.findAll(body).map { it.groupValues[1].trim() }.toSet()

/**
 * Memory is a small wiki: one page per thing (a person, a company, a place, a plan, a preference),
 * written in markdown, with [[Name]] links to other pages and tags for search.
 */
class MemorySaveTool(private val dao: MemoryDao) : Tool {
    override val spec = ToolSpec("memory_save", "Write or update a wiki page in your memory about ONE thing: a person, company, place, project, plan or preference. Title = its name (e.g. 'Lerato', 'Acme', 'Seat preferences'). Body = markdown, detailed but no padding; refer to other people/companies/places as [[Name]] links (e.g. 'Lerato is [[Sam]]'s sister and works at [[Acme]]'). If a page with the title exists your body REPLACES it, so memory_get it first and merge. Always add tags.",
        schema(listOf("title", "body", "tags"),
            "title" to str("The thing's name"), "body" to str("Markdown page with [[links]]"),
            "kind" to enumOf("What it is", "person", "company", "place", "project", "preference", "fact", "event", "how-to"),
            "tags" to str("Comma-separated tags for search, e.g. 'family, durban, birthday'"), "pinned" to bool("Pin it (core facts like the user's own page)"),
            "essential" to bool("Put in the small always-injected <agent_memories> block (capped 8 KB; over budget returns error budget)"),
            "site" to str("For a site fact: host or URL; normalized to host+parent domain, max 5 facts per site"),
            "revision" to int("Optimistic revision from memory_get; mismatched revision is refused")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val title = input.optString("title").trim()
        // An empty body would wipe an existing page and still read as saved.
        if (input.optString("body").isBlank()) return "Not saved: body is empty. Pass the whole page as body (memory_get an existing page first and merge)."
        val existing = ctx.memByTitle(dao, title)
        if (existing?.userControlled == true) return JSONObject().put("error", JSONObject().put("code", "forbidden").put("message", "Memory #${existing.id} is user-controlled; the agent may not change it. Ask the user to edit it.")).toString()
        if (existing != null && input.has("revision") && input.optInt("revision") != existing.revision) return JSONObject().put("error", JSONObject().put("code", "conflict").put("message", "Revision mismatch: read memory_get first (current revision ${existing.revision}).")).toString()
        val tags = input.optString("tags").ifBlank { input.optString("topics") }
        val site = input.optString("site").takeIf { it.isNotBlank() }?.let { com.past9.phoneaos.agent.MemoryRules.normalizeSite(it) }
        val wantEssential = input.optBoolean("essential", existing?.essential ?: false)
        val candidate = MemoryRow(id = existing?.id ?: 0L, title = title, body = input.optString("body"),
            kind = input.optString("kind").ifBlank { existing?.kind ?: "fact" }, topics = tags.ifBlank { existing?.topics.orEmpty() },
            pinned = (existing?.pinned ?: false) || input.optBoolean("pinned"), source = existing?.source ?: "agent",
            createdAt = existing?.createdAt ?: System.currentTimeMillis(), updatedAt = maxOf(System.currentTimeMillis(), (existing?.updatedAt ?: 0L) + 1),
            essential = wantEssential, site = site ?: existing?.site, revision = (existing?.revision ?: 0) + 1, userControlled = existing?.userControlled ?: false)
        val rows = ctx.memList(dao)
        if (!com.past9.phoneaos.agent.AgentTeam.inScope(candidate, ctx.memoryScope))
            return JSONObject().put("error", JSONObject().put("code", "forbidden").put("message", "Outside this agent's memory scope.")).toString()
        if (!com.past9.phoneaos.agent.MemoryRules.fitsSiteFacts(rows, candidate))
            return JSONObject().put("error", JSONObject().put("code", "site_limit").put("message", "A site can have at most ${com.past9.phoneaos.agent.MemoryRules.MAX_SITE_FACTS} facts; update or remove one first.")).toString()
        if (wantEssential && !com.past9.phoneaos.agent.MemoryRules.fitsEssential(rows, candidate))
            return JSONObject().put("error", JSONObject().put("code", "budget").put("message", "The essential memory block is capped at 8 KB; not saved. Remove or shorten an essential memory first.")).toString()
        if (existing == null && com.past9.phoneaos.agent.MemoryRules.isDuplicate(rows, title + " " + candidate.body)) return "Already remembered (duplicate text); nothing changed."
        return if (existing != null) {
            ctx.memUpdate(dao, candidate)
            ctx.activity("Updated memory: $title", JSONObject().put("tool", "memory"))
            "Updated page #${existing.id} '$title' (revision ${candidate.revision})"
        } else {
            val id = ctx.memInsert(dao, candidate)
            ctx.activity("Remembered: $title", JSONObject().put("tool", "memory"))
            "Saved page #$id '$title'"
        }
    }
}

class MemoryGetTool(private val dao: MemoryDao) : Tool {
    override val spec = ToolSpec("memory_get", "Read one memory page in full by its title, plus which pages link to it.", schema(listOf("title"), "title" to str("Page title")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val t = input.optString("title"); val m = ctx.memByTitle(dao, t) ?: return "No page called '$t'."
        if (!com.past9.phoneaos.agent.AgentTeam.inScope(m, ctx.memoryScope)) return "No page called '$t'."
        val back = ctx.memList(dao).filter { o -> o.id != m.id && linksIn(o.body).any { it.equals(m.title, true) } }.map { it.title }
        return "# ${m.title} (#${m.id}, ${m.kind}; tags: ${m.topics}; revision: ${m.revision}${if (m.essential) "; essential" else ""}${if (m.site != null) "; site: ${m.site}" else ""}${if (m.userControlled) "; user-controlled" else ""})\n${m.body}" + if (back.isNotEmpty()) "\n\nLinked from: ${back.joinToString()}" else ""
    }
}

class MemoryUpdateTool(private val dao: MemoryDao) : Tool {
    override val spec = ToolSpec("memory_update", "Correct or delete a memory by id when it turns out to be wrong or out of date.",
        schema(listOf("id"), "id" to int("Memory id"), "body" to str("New text"), "title" to str("New title"),
            "delete" to bool("Delete it instead"), "revision" to int("Expected current revision; rejects with conflict when stale"),
            "essential" to bool("Include in the always-injected essential memory block (capped 8 KB)"),
            "site" to str("For a site fact: host or URL; normalized to host+parent domain")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val id = input.getLong("id"); val m = ctx.memGet(dao, id) ?: return "No memory #$id"
        if (!com.past9.phoneaos.agent.AgentTeam.inScope(m, ctx.memoryScope)) return "No memory #$id"
        if (m.userControlled) return JSONObject().put("error", JSONObject().put("code", "forbidden").put("message", "Memory #$id is user-controlled; the agent may not change or delete it.")).toString()
        if (input.has("revision") && input.optInt("revision") != m.revision) return JSONObject().put("error", JSONObject().put("code", "conflict").put("message", "Revision mismatch (current ${m.revision}).")).toString()
        if (input.optBoolean("delete")) { ctx.memDelete(dao, id); ctx.activity("Forgot: ${m.title}"); return "Deleted #$id" }
        if (input.optString("body").isBlank() && input.optString("title").isBlank()) return "Not changed: pass a new body or title (or delete)."
        val nextSite = if (input.has("site")) input.optString("site").takeIf { it.isNotBlank() }
            ?.let { com.past9.phoneaos.agent.MemoryRules.normalizeSite(it) } else m.site
        val next = m.copy(title = input.optString("title").ifBlank { m.title }, body = input.optString("body").ifBlank { m.body },
            updatedAt = maxOf(System.currentTimeMillis(), m.updatedAt + 1), revision = m.revision + 1,
            essential = if (input.has("essential")) input.optBoolean("essential") else m.essential,
            site = nextSite)
        if (!com.past9.phoneaos.agent.AgentTeam.inScope(next, ctx.memoryScope)) return JSONObject().put("error", JSONObject().put("code", "forbidden").put("message", "Outside this agent's memory scope.")).toString()
        val allRows = ctx.memList(dao)
        if (!com.past9.phoneaos.agent.MemoryRules.fitsSiteFacts(allRows, next)) return JSONObject().put("error", JSONObject().put("code", "site_limit").put("message", "A site can have at most ${com.past9.phoneaos.agent.MemoryRules.MAX_SITE_FACTS} facts; update or remove one first.")).toString()
        if (next.essential && !com.past9.phoneaos.agent.MemoryRules.fitsEssential(allRows, next)) return JSONObject().put("error", JSONObject().put("code", "budget").put("message", "The essential memory block is capped at 8 KB; not changed.")).toString()
        ctx.memUpdate(dao, next)
        ctx.activity("Updated memory: ${m.title}")
        return "Updated #$id"
    }
}
