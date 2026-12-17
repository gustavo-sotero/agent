package com.past9.phoneaos.agent

import com.past9.phoneaos.data.MemoryRow

/**
 * Pure helpers for the visible named agent team: role fallback, memory-scope matching and a plain cost label
 * for delegation results. Team agents are the existing profiles/pinned agents with additive fields.
 */
object AgentTeam {
    /** "all" (or blank) means no restriction; anything else is a comma/space separated allowlist of topics/titles. */
    fun scoped(scope: String?): Boolean = !scope.isNullOrBlank() && !scope.trim().equals("all", true)

    fun scopeTokens(scope: String?): List<String> =
        scope.orEmpty().lowercase().split(Regex("[,;\\s]+")).map { it.trim() }.filter { it.length > 1 }

    fun inScope(m: MemoryRow, scope: String?): Boolean {
        if (!scoped(scope)) return true
        val hay = listOf(m.title, m.body, m.topics, m.site.orEmpty()).joinToString(" ").lowercase()
        return scopeTokens(scope).any { hay.contains(it) }
    }

    fun roleOf(role: String?): String = role?.trim()?.takeIf { it.isNotEmpty() } ?: "helper"

    fun costLabel(model: String, subscription: Boolean): String {
        if (subscription) return "subscription quota"
        val m = model.lowercase()
        if (m.isBlank()) return "default rate"
        return when {
            listOf("haiku", "mini", "flash", "nano").any { it in m } -> "low"
            listOf("opus", "gpt-5", "gemini-3-pro", "-pro").any { it in m } -> "high"
            else -> "standard"
        }
    }
}
