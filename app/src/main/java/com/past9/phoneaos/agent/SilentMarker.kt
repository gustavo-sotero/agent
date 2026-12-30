package com.past9.phoneaos.agent

/**
 * The exact whole-answer markers a routine/wake/watcher can return to say "nothing new to tell the user".
 * Only the full trimmed text counts (case-insensitive, optional surrounding punctuation); `QUIET` and the bracketed
 * aliases all mean the same thing (B4/B-G3).
 */
object SilentMarker {
    val MARKERS = setOf("[[no-update]]", "[SILENT]", "QUIET")

    fun isSilent(answer: String): Boolean {
        val cleaned = answer.trim().trim('.', '"', '*', '\'', '`', ' ', '\n', '\t')
        return MARKERS.any { cleaned.equals(it, ignoreCase = true) }
    }
}
