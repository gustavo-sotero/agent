package com.past9.phoneaos.tools

import com.past9.phoneaos.agent.MemoryStaging
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.agent.strList
import com.past9.phoneaos.data.MemoryDao
import com.past9.phoneaos.data.MemoryRow
import org.json.JSONObject

/**
 * Skills: how-tos helpers leave for the next helper. When one struggles with something and gets it
 * done (a site that hides its prices, a sign-in that needs a trick), it writes down what worked, so
 * nobody has to fight the same thing twice. They live in memory as kind "skill".
 */
const val SKILL = "skill"
const val SKILL_READ_CAP = 8_000

/** Alias for callers that treat the embedded skill metadata as part of the tool layer. */
typealias SkillMeta = com.past9.phoneaos.screen.SkillMeta

/** Shared save path for skill_save and approved overnight skill drafts: same name updates, never duplicates. */
object SkillStore {
    /** Returns the skill row id and whether an existing skill was updated. */
    suspend fun save(
        dao: MemoryDao, name: String, description: String, body: String,
        topics: List<String> = emptyList(), stage: MemoryStaging? = null,
        meta: com.past9.phoneaos.screen.SkillMeta? = null,
    ): Pair<Long, Boolean> {
        val title = name.trim().take(120)
        val use = description.trim().take(200)
        val steps = com.past9.phoneaos.screen.SkillMeta.strip(body).trim().take(12_000)
        val metaComment = meta?.let { "\n\n${it.toComment()}" }.orEmpty()
        val text = "**Use when:** $use\n\n$steps$metaComment"
        val tags = (listOf("skill") + topics.map { it.trim() }.filter { it.isNotEmpty() }).distinct().joinToString(", ")
        val old = (stage?.byTitle(dao, title) ?: dao.byTitle(title))?.takeIf { it.kind == SKILL }
        return if (old != null) {
            val next = old.copy(body = text, topics = tags.ifBlank { old.topics }, updatedAt = maxOf(System.currentTimeMillis(), old.updatedAt + 1), revision = old.revision + 1)
            stage?.update(dao, next) ?: dao.update(next)
            old.id to true
        } else {
            val row = MemoryRow(title = title, body = text, kind = SKILL, topics = tags)
            (stage?.insert(dao, row) ?: dao.insert(row)) to false
        }
    }
}

class SkillSaveTool(private val dao: MemoryDao) : Tool {
    override val spec = ToolSpec("skill_save", "Save how you got something done that was hard, so the next helper doesn't struggle: the steps that worked, in order, the traps you hit and how to spot them, and how to tell it worked. Use it after you struggled and then succeeded. Same name updates the skill (merge, don't lose what was there).",
        schema(listOf("name", "when", "steps"), "name" to str("Short name, e.g. 'Takealot prices behind the cookie wall'"),
            "when" to str("One line: when to use it"), "steps" to str("The procedure in markdown: steps, traps, how to check"), "topics" to strList("Tags: sites, apps, kinds of job")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val name = input.optString("name").trim().ifBlank { return "A skill needs a name." }
        val topics = (0 until (input.optJSONArray("topics")?.length() ?: 0)).joinToString(", ") { input.getJSONArray("topics").getString(it) }
        val probe = MemoryRow(title = name, body = input.optString("when") + " " + input.optString("steps"), kind = SKILL, topics = topics)
        if (!com.past9.phoneaos.agent.AgentTeam.inScope(probe, ctx.memoryScope))
            return JSONObject().put("error", JSONObject().put("code", "forbidden").put("message", "Outside this agent's memory scope.")).toString()
        val (id, updated) = SkillStore.save(dao, name, input.optString("when"), input.optString("steps"), topics.split(',').map { it.trim() }.filter { it.isNotEmpty() }, ctx.memoryStaging)
        ctx.activity("${if (updated) "Updated" else "Saved"} a skill: $name", JSONObject().put("tool", "memory"))
        return "Skill #$id saved. The next helper doing this will see it."
    }
}

/** Load one saved skill's full body by name. The prompt carries only the short index, so this is how the steps are read. */
class SkillReadTool(private val dao: MemoryDao) : Tool {
    override val spec = ToolSpec("skill_read", "Read a saved skill in full by its name from your SKILLS index. Returns the procedure, traps and checks (capped at $SKILL_READ_CAP characters), plus a replay check when the skill was taught: pass current_url and visible_texts to revalidate its expectations and report fragile selectors/steps; without them it reports fragile steps only.",
        schema(listOf("name"), "name" to str("Skill name, as shown in the skills index"),
            "current_url" to str("Optional current page URL (or blank on the hidden screen) to revalidate a taught skill"), "visible_texts" to str("Optional visible texts, one per line, to revalidate a taught skill")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val name = input.optString("name").trim()
        if (name.isBlank()) return "not_found: pass the skill's name."
        val row = (ctx.memoryStaging?.byTitle(dao, name) ?: dao.byTitle(name))?.takeIf { it.kind == SKILL && com.past9.phoneaos.agent.AgentTeam.inScope(it, ctx.memoryScope) }
            ?: return "not_found: no saved skill called \"$name\". Use skill_find to search."
        val body = row.body
        val text = if (body.length > SKILL_READ_CAP) body.take(SKILL_READ_CAP) + "\n[... trimmed at $SKILL_READ_CAP characters]" else body
        val meta = com.past9.phoneaos.screen.SkillMeta.parse(body)
        val url = input.optString("current_url").trim()
        val visible = input.optJSONArray("visible_texts")?.let { arr -> (0 until arr.length()).map { arr.optString(it).trim() } }
            ?: input.optString("visible_texts").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val replay = when {
            meta == null -> "Replay: no taught metadata saved; expectations and step selectors cannot be revalidated."
            url.isNotBlank() || visible.isNotEmpty() -> {
                val r = com.past9.phoneaos.screen.TeachMe.replayCheck(body, url, visible)
                val details = buildList {
                    add(if (r.ok) "ok" else "failed${r.error?.let { ": $it" }.orEmpty()}")
                    if (r.missingExpectations.isNotEmpty()) add("missing expectations ${r.missingExpectations.joinToString()}")
                    if (r.missingSteps.isNotEmpty()) add("missing steps ${r.missingSteps.joinToString { (it + 1).toString() }}")
                    if (r.fragile.isNotEmpty()) add("fragile steps ${r.fragile.joinToString { (it + 1).toString() }}")
                }.joinToString("; ")
                "Replay: $details"
            }
            else -> {
                val fragile = com.past9.phoneaos.screen.TeachMe.fragileSteps(meta)
                val fragText = if (fragile.isEmpty()) "no fragile steps" else "fragile steps ${fragile.joinToString { (it + 1).toString() }}"
                "Replay: metadata present; $fragText; pass current_url and visible_texts to check expectations and steps."
            }
        }
        return "# ${row.title}\n$text\n\n$replay"
    }
}

class SkillFindTool(private val dao: MemoryDao) : Tool {
    override val spec = ToolSpec("skill_find", "Look for skills earlier helpers left (how-tos for sites, apps and jobs that were hard). Check before you start anything fiddly, and again when you get stuck. Read one in full with skill_read.",
        schema(listOf("query"), "query" to str("What you're trying to do, in plain words")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val rows = ctx.memoryStaging?.list(dao) ?: dao.list()
        val hits = Recall.rank(input.optString("query"), rows.filter { it.kind == SKILL && com.past9.phoneaos.agent.AgentTeam.inScope(it, ctx.memoryScope) }, 4)
        return if (hits.isEmpty()) "No skills for that yet. If it turns out to be hard and you get it done, skill_save what worked."
            else hits.joinToString("\n\n---\n\n") { "## ${it.title}\n${it.body}" }
    }
}
