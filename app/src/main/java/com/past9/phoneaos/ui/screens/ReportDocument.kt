package com.past9.phoneaos.ui.screens

import java.util.Locale

/** One heading in a report, with the markdown that belongs under it. */
data class ReportSection(val id: String, val heading: String, val level: Int, val markdown: String)

/**
 * A report as the reader sees it: a title that is never blank, an optional period, an intro, an index of headings and
 * the whole markdown. Parsing never removes a line that is not an actual H1, and a plain first line stays in the body.
 */
data class ReportDocument(
    val title: String,
    val period: String?,
    val intro: String,
    val sections: List<ReportSection>,
    val body: String,
    val wordCount: Int,
) {
    companion object {
        private val PERIOD = Regex("""^\**\s*(reporting\s+period|period)\s*:?\s*\**\s*(.+?)\s*$""", RegexOption.IGNORE_CASE)

        fun parse(text: String, fallbackTitle: String): ReportDocument {
            val lines = text.replace("\r\n", "\n").replace('\r', '\n').lines()
            val fenced = fenceFlags(lines)
            // The first actual H1 outside a code fence is the title, and only that line leaves the body.
            val h1 = lines.indices.firstOrNull { i ->
                !fenced[i] && lines[i].trimStart().startsWith("# ") && lines[i].trim().removePrefix("# ").isNotBlank()
            }
            var title = h1?.let { lines[it].trim().removePrefix("# ").trim() }.orEmpty()
            var period: String? = null
            var periodAt = -1
            lines.forEachIndexed { i, line ->
                if (fenced[i] || period != null) return@forEachIndexed
                val m = PERIOD.find(line.trim()) ?: return@forEachIndexed
                period = m.groupValues[2].trim().trim('*').trim().takeIf { it.isNotEmpty() }
                if (period != null) periodAt = i
            }
            // No H1: the first meaningful line that is not the period is the title, and it stays in the body.
            var titleAt = h1
            if (title.isBlank()) {
                val first = lines.indices.firstOrNull { i ->
                    !fenced[i] && i != periodAt && lines[i].isNotBlank() && !lines[i].trimStart().startsWith("```")
                }
                title = first?.let { lines[it].trim().trim('*').removePrefix("#").trim() }.orEmpty()
                titleAt = first
                if (title.isBlank()) { title = fallbackTitle.ifBlank { "Report" }; titleAt = null }
            }
            val kept = lines.indices.filter { it != h1 }
            val keptLines = kept.map { lines[it] }
            val keptFenced = fenceFlags(keptLines)
            val periodPos = kept.indexOf(periodAt)
            val body = keptLines.joinToString("\n").trim('\n')
            val sectionStarts = keptLines.indices.filter { i ->
                val t = keptLines[i].trimStart()
                !keptFenced[i] && (t.startsWith("## ") || t.startsWith("### ")) && t.removePrefix("### ").removePrefix("## ").isNotBlank()
            }
            val firstSection = sectionStarts.firstOrNull() ?: keptLines.size
            val intro = keptLines.subList(0, firstSection).filterIndexed { i, line ->
                val original = kept.getOrNull(i)
                i != periodPos && original != titleAt && line.isNotBlank()
            }.joinToString("\n").trim()
            val sections = sectionStarts.mapIndexed { n, start ->
                val level = if (keptLines[start].trimStart().startsWith("### ")) 3 else 2
                val heading = keptLines[start].trim().removePrefix("### ").removePrefix("## ").trim()
                val end = sectionStarts.getOrNull(n + 1) ?: keptLines.size
                val markdown = keptLines.subList(start, end).joinToString("\n").trim('\n')
                ReportSection("s$n-" + reportSlug(heading).take(32), heading, level, markdown)
            }
            val words = body.split(Regex("\\s+")).count { it.isNotBlank() }
            return ReportDocument(title, period, intro, sections, body, words)
        }

        /** True for a line inside a ``` fence, and for the fence lines themselves. */
        private fun fenceFlags(lines: List<String>): BooleanArray {
            val out = BooleanArray(lines.size)
            var inside = false
            lines.forEachIndexed { i, line ->
                if (line.trimStart().startsWith("```")) { out[i] = true; inside = !inside; return@forEachIndexed }
                out[i] = inside
            }
            return out
        }
    }
}

/** A file-safe slug that keeps Unicode letters and numbers: "Relatório São Tomé — 财务" stays itself. */
fun reportSlug(title: String): String {
    val lowered = title.lowercase(Locale.ROOT)
    val out = StringBuilder()
    var dash = false
    for (cp in lowered.codePoints()) {
        val ch = String(Character.toChars(cp))
        if (Character.isLetterOrDigit(cp)) { out.append(ch); dash = false }
        else if (!dash && out.isNotEmpty()) { out.append('-'); dash = true }
    }
    val s = out.toString().trim('-')
    if (s.isEmpty()) return "report"
    return if (s.codePointCount(0, s.length) <= 40) s else s.substring(0, s.offsetByCodePoints(0, 40)).trimEnd('-')
}

/**
 * The name Downloads shows: Unicode preserved, only path separators and control characters replaced. Never blank and
 * never a path of its own ("../" cannot escape anything).
 */
fun reportDownloadName(title: String): String {
    val cleaned = buildString {
        for (ch in title) {
            when {
                ch == '/' || ch == '\\' || Character.isISOControl(ch) -> append(' ')
                else -> append(ch)
            }
        }
    }.trim().trim('.', ' ').replace(Regex("\\s+"), " ").trim()
    val safe = cleaned.ifBlank { "Report" }
    val limited = if (safe.codePointCount(0, safe.length) <= 80) safe else safe.substring(0, safe.offsetByCodePoints(0, 80)).trim()
    return (limited.ifBlank { "Report" }) + ".md"
}
