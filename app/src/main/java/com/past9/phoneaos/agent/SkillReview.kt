package com.past9.phoneaos.agent

import com.past9.phoneaos.data.ChatDao
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.data.MemoryDao
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.MemorySaveTool
import com.past9.phoneaos.tools.SkillStore
import org.json.JSONArray
import org.json.JSONObject

/** One durable memory an overnight review proposes; saved only after the user approves. */
data class MemorySuggestion(val title: String, val body: String, val kind: String = "fact", val tags: String = "")

/** One reusable skill draft an overnight review proposes; approved drafts go through the skill_save path. */
data class SkillSuggestion(val name: String, val description: String, val body: String, val evidence: String = "")

data class SkillReviewDraft(val memories: List<MemorySuggestion> = emptyList(), val skills: List<SkillSuggestion> = emptyList()) {
    val isEmpty get() = memories.isEmpty() && skills.isEmpty()
}

/**
 * Proposal-only overnight review: parses {memories, skills} conservatively, delivers an approval card with the
 * draft, and saves through the normal memory_save / skill_save paths only when the person approves.
 */
object SkillReview {
    const val MAX_MEMORIES = 5
    const val MAX_SKILLS = 5
    const val MAX_TITLE = 120
    const val MAX_BODY = 6_000

    /** The exact review fields appended to the overnight prompt. */
    fun requestSection(): String = buildString {
        appendLine("Also review the day for things worth keeping. Add these two fields to the SAME JSON object above:")
        appendLine("""- memories: array (may be empty) of durable things memory does not have yet: [{"title": "...", "body": "...", "kind": "fact|preference|person|decision|project|event", "tags": "a, b"}]. Never repeat a page already in MEMORY PAGES.""")
        appendLine("""- skills: array (may be empty) of reusable how-tos that cost real struggle today: [{"name": "...", "description": "one line: when to use it", "body": "steps, traps, how to check", "evidence": "what showed this worked"}]. Only suggest a skill when the day shows it was hard and then got done.""")
        appendLine("These are SUGGESTIONS only: the app shows them as a card and saves nothing unless the person approves.")
    }

    fun parse(raw: String?): SkillReviewDraft {
        if (raw.isNullOrBlank()) return SkillReviewDraft()
        val text = raw.trim()
        val o = runCatching { JSONObject(text) }.getOrNull() ?: run {
            val a = text.indexOf('{'); val b = text.lastIndexOf('}')
            if (a < 0 || b <= a) null else runCatching { JSONObject(text.substring(a, b + 1)) }.getOrNull()
        } ?: return SkillReviewDraft()
        return fromObject(o)
    }

    fun fromObject(o: JSONObject): SkillReviewDraft {
        val memories = mutableListOf<MemorySuggestion>(); val seenMem = HashSet<String>()
        val mArr = o.optJSONArray("memories")
        if (mArr != null) for (i in 0 until mArr.length()) {
            val m = mArr.optJSONObject(i) ?: continue
            val title = m.optString("title").trim().take(MAX_TITLE)
            val body = m.optString("body").trim().take(MAX_BODY)
            if (title.isEmpty() || body.isEmpty()) continue
            if (!seenMem.add(title.lowercase())) continue
            memories += MemorySuggestion(title, body, m.optString("kind").trim().ifBlank { "fact" }.take(30), m.optString("tags").trim().take(200))
            if (memories.size >= MAX_MEMORIES) break
        }
        val skills = mutableListOf<SkillSuggestion>(); val seenSkill = HashSet<String>()
        val sArr = o.optJSONArray("skills")
        if (sArr != null) for (i in 0 until sArr.length()) {
            val s = sArr.optJSONObject(i) ?: continue
            val name = s.optString("name").trim().take(MAX_TITLE)
            val body = s.optString("body").trim().take(MAX_BODY)
            if (name.isEmpty() || body.isEmpty()) continue
            if (!seenSkill.add(name.lowercase())) continue
            val desc = s.optString("description").trim().take(200).ifBlank { SkillIndex.description(body) }
            skills += SkillSuggestion(name, desc, body, s.optString("evidence").trim().take(400))
            if (skills.size >= MAX_SKILLS) break
        }
        return SkillReviewDraft(memories, skills)
    }

    fun toJson(d: SkillReviewDraft): JSONObject = JSONObject()
        .put("memories", JSONArray(d.memories.map { JSONObject().put("title", it.title).put("body", it.body).put("kind", it.kind).put("tags", it.tags) }))
        .put("skills", JSONArray(d.skills.map { JSONObject().put("name", it.name).put("description", it.description).put("body", it.body).put("evidence", it.evidence) }))

    fun fromJson(raw: String?): SkillReviewDraft = runCatching { JSONObject(raw.orEmpty()) }.getOrNull()?.let { fromObject(it) } ?: SkillReviewDraft()

    /** Card copy: every draft in full so the approval sheet shows what will be saved. */
    fun details(d: SkillReviewDraft): String = buildString {
        if (d.skills.isNotEmpty()) {
            appendLine("SKILLS")
            d.skills.forEach { s ->
                appendLine("• ${s.name}: ${s.description}")
                appendLine(s.body.take(1200))
                if (s.evidence.isNotBlank()) appendLine("Evidence: ${s.evidence}")
                appendLine()
            }
        }
        if (d.memories.isNotEmpty()) {
            appendLine("MEMORIES")
            d.memories.forEach { m ->
                appendLine("• ${m.title} (${m.kind})")
                appendLine(m.body.take(800))
                appendLine()
            }
        }
    }.trim()

    /** Posts one approval card holding the draft. Returns the card id, or null when there is nothing to propose. */
    suspend fun post(chat: ChatDao, draft: SkillReviewDraft): Long? {
        if (draft.isEmpty) return null
        val id = "r" + java.util.UUID.randomUUID().toString().take(8)
        val summary = "Overnight review: ${draft.skills.size} skill(s), ${draft.memories.size} memory note(s)"
        val meta = JSONObject().put("summary", summary).put("details", details(draft)).put("skillReview", id)
            .put("review", toJson(draft)).put("options", JSONArray(listOf("Approve", "Decline")))
        val item = ChatItem(kind = "approval", text = "APPROVAL|$summary|Overnight suggestions", meta = meta.toString())
        return chat.insert(item)
    }

    data class Applied(val skills: Int, val memories: Int, val refused: Int = 0)

    /** Approval path: saves every draft through the same validation/dedupe as skill_save and memory_save. */
    suspend fun approve(dao: MemoryDao, draft: SkillReviewDraft): Applied {
        val stage = TurnMemoryStage()
        val ctx = ReviewContext(stage)
        var skills = 0; var memories = 0; var refused = 0
        try {
            for (s in draft.skills) {
                if (s.name.isBlank() || s.body.isBlank()) continue
                // Same-name updates merge; a user-controlled skill is refused and left untouched.
                val saved = SkillStore.save(dao, s.name, s.description, s.body, stage = stage)
                if (saved.refused != null) refused++ else skills++
            }
            val memTool = MemorySaveTool(dao)
            for (m in draft.memories) {
                if (m.title.isBlank() || m.body.isBlank()) continue
                val out = memTool.run(JSONObject().put("title", m.title).put("body", m.body)
                    .put("kind", m.kind.ifBlank { "fact" }).put("tags", m.tags), ctx)
                if (out.startsWith("{\"error\"")) refused++
                else if (!out.startsWith("Not saved") && !out.startsWith("Already remembered")) memories++
            }
            stage.commit()
        } catch (e: Throwable) {
            stage.discard()
            throw e
        }
        return Applied(skills, memories, refused)
    }

    private class ReviewContext(override val memoryStaging: MemoryStaging) : ToolContext {
        override val agentLabel = "overnight"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }
}
