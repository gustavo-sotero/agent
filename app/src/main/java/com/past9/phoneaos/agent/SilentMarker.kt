package com.past9.phoneaos.agent

/**
 * The exact whole-answer markers a routine can return to say "nothing new to tell the user".
 * Only the full trimmed text counts: a marker quoted inside prose is an ordinary answer.
 */
object SilentMarker {
    val MARKERS = setOf("[[no-update]]", "[SILENT]")

    fun isSilent(answer: String): Boolean = answer.trim() in MARKERS
}
