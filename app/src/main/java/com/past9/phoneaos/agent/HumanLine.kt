package com.past9.phoneaos.agent

import org.json.JSONArray
import org.json.JSONObject

private val bullets = Regex("^\\s*(?:#{1,6}\\s+|[-*+]\\s+|>\\s*)")
private val inlineBold = Regex("\\*\\*(.+?)\\*\\*")
private val inlineCode = Regex("`([^`]+)`")
private val link = Regex("\\[([^]]+)]\\([^)]*\\)")

/**
 * The first line a person can read, or null when the text is machine output. Display filtering, not a security
 * boundary: it only keeps JSON and markdown scaffolding out of notifications built from a background run.
 */
fun humanLine(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.startsWith("{") || text.startsWith("[")) return null
    if (runCatching { JSONObject(text) }.isSuccess || runCatching { JSONArray(text) }.isSuccess) return null
    return text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("```") }
        .map { line ->
            line.replace(bullets, "")
                .replace(inlineBold, "$1")
                .replace(inlineCode, "$1")
                .replace(link, "$1")
                .trim()
        }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("{") && !it.startsWith("[") }
}
