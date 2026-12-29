package com.past9.phoneaos.share

import android.content.Intent
import android.provider.CalendarContract
import java.time.Instant
import java.time.OffsetDateTime

/** Pure Intent builders for meeting summaries: share text and create a calendar event. */
object MeetingShare {
    fun summaryText(
        title: String,
        summary: String,
        decisions: List<String>,
        commitments: List<String>,
        questions: List<String>,
    ): String = buildString {
        appendLine(title.ifBlank { "Meeting" })
        if (summary.isNotBlank()) appendLine(summary.trim())
        fun section(label: String, lines: List<String>) {
            val clean = lines.map { it.trim() }.filter { it.isNotEmpty() }
            if (clean.isEmpty()) return
            appendLine()
            appendLine(label)
            clean.forEach { appendLine("• $it") }
        }
        section("Decisions", decisions)
        section("Commitments", commitments)
        section("Open questions", questions)
    }.trim()

    fun shareIntent(text: String): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }

    fun parseStartMillis(startsAt: String): Long? {
        val raw = startsAt.trim()
        if (raw.isEmpty()) return null
        return runCatching { Instant.parse(raw).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
            .getOrNull()
    }

    fun calendarIntent(title: String, startsAt: String, description: String, durationMinutes: Long = 60): Intent? {
        val begin = parseStartMillis(startsAt) ?: return null
        val end = begin + durationMinutes.coerceAtLeast(1) * 60_000L
        return Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, title.ifBlank { "Meeting" })
            putExtra(CalendarContract.Events.DESCRIPTION, description.take(8000))
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
        }
    }
}
