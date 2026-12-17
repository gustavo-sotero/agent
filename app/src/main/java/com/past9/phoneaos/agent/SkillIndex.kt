package com.past9.phoneaos.agent

import com.past9.phoneaos.data.MemoryRow

/**
 * The compact skills block carried in every prompt: name plus a one-line description (up to 200 characters),
 * capped at 6 KB so a growing skill library never crowds out the rest of the prompt. Full bodies load with skill_read.
 */
object SkillIndex {
    const val MAX_CHARS = 6_000
    const val DESC_CHARS = 200

    fun build(skills: List<MemoryRow>, header: String = "SKILLS (saved how-tos; read one in full with skill_read)"): String {
        if (skills.isEmpty()) return ""
        val out = StringBuilder(header)
        for (s in skills.sortedWith(compareByDescending<MemoryRow> { it.updatedAt }.thenBy { it.title.lowercase() })) {
            val desc = description(s.body)
            val line = "\n- ${s.title}: $desc"
            if (out.length + line.length > MAX_CHARS) break
            out.append(line)
        }
        return if (out.length == header.length) "" else out.toString()
    }

    /** First meaningful line/text of a skill body, flattened to one line and capped at [DESC_CHARS]. */
    fun description(body: String): String {
        val text = body.replace("**Use when:**", "").replace(Regex("\\s+"), " ").trim()
        return if (text.length > DESC_CHARS) text.take(DESC_CHARS).trimEnd() + "..." else text
    }
}
