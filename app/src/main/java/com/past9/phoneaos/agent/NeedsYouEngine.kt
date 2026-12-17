package com.past9.phoneaos.agent

/**
 * "Precisa de você": deterministic candidates from overdue tasks, calendar conflicts and unanswered
 * email threads, then at most one model pass that may rank or reword but never invents candidates.
 * At most 3 items per day; quiet hours defer; deterministic text is the fallback.
 */
data class NeedsYouCandidate(val key: String, val kind: String, val title: String, val why: String = "", val target: String = "")

object NeedsYouEngine {
    const val MAX_PER_DAY = 3
    val KINDS = setOf("overdue_task", "calendar_conflict", "unanswered_email")

    data class OverdueTask(val id: Long, val title: String, val dueAt: Long)
    data class CalendarEvent(val id: String, val title: String, val startsAt: Long, val endsAt: Long, val travelMs: Long = 0, val prepMs: Long = 0)

    fun overdueTasks(tasks: List<OverdueTask>, now: Long): List<NeedsYouCandidate> =
        tasks.filter { it.dueAt < now }.sortedBy { it.dueAt }.map {
            NeedsYouCandidate("task:${it.id}", "overdue_task", "Overdue: ${it.title}", "Due ${((now - it.dueAt) / 3_600_000L).coerceAtLeast(1)}h ago", "task:${it.id}")
        }

    fun calendarConflicts(events: List<CalendarEvent>): List<NeedsYouCandidate> {
        val out = mutableListOf<NeedsYouCandidate>()
        val sorted = events.sortedBy { it.startsAt }
        for (i in sorted.indices) for (j in i + 1 until sorted.size) {
            val a = sorted[i]; val b = sorted[j]
            val travel = maxOf(a.travelMs, b.travelMs, a.prepMs, b.prepMs)
            val overlap = a.startsAt < b.endsAt + travel && b.startsAt < a.endsAt + travel
            if (overlap) out += NeedsYouCandidate("cal:${a.id}:${b.id}", "calendar_conflict", "Double-booked: ${a.title} / ${b.title}", "Overlapping or no travel time", "calendar:${a.id}")
        }
        return out.distinctBy { it.key }.take(10)
    }

    fun unansweredEmails(threads: List<Pair<String, String>>): List<NeedsYouCandidate> =
        threads.map { NeedsYouCandidate("mail:${it.first}", "unanswered_email", "Reply needed: ${it.second.take(80)}", "Unanswered thread", "mail:${it.first}") }

    fun candidates(tasks: List<OverdueTask>, events: List<CalendarEvent>, threads: List<Pair<String, String>>, now: Long): List<NeedsYouCandidate> =
        (overdueTasks(tasks, now) + calendarConflicts(events) + unansweredEmails(threads)).filter { it.kind in KINDS }.distinctBy { it.key }

    /**
     * Optional model rewrite of ranking/titles: may only return keys from [candidates], reordering or
     * rewording them. Unknown keys and invented items are discarded; max 3 survive.
     */
    fun applyModel(candidates: List<NeedsYouCandidate>, modelJson: String?): List<NeedsYouCandidate> {
        val byKey = candidates.associateBy { it.key }
        val o = runCatching { org.json.JSONObject(modelJson.orEmpty()) }.getOrNull() ?: return candidates.take(MAX_PER_DAY)
        val arr = o.optJSONArray("items") ?: return candidates.take(MAX_PER_DAY)
        val out = mutableListOf<NeedsYouCandidate>(); val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val key = it.optString("key"); val base = byKey[key] ?: continue
            if (!seen.add(key)) continue
            val title = it.optString("title").trim().takeIf { t -> t.isNotEmpty() }?.take(140) ?: base.title
            val why = it.optString("why").trim().takeIf { w -> w.isNotEmpty() }?.take(240) ?: base.why
            out += base.copy(title = title, why = why)
            if (out.size >= MAX_PER_DAY) break
        }
        return if (out.isEmpty()) candidates.take(MAX_PER_DAY) else out
    }

    /** Existing daily rows plus new candidates never exceed 3 per day; snoozed/resolved keys stay out. */
    fun forDay(candidates: List<NeedsYouCandidate>, existingKeys: Set<String>, day: String, statuses: Map<String, String> = emptyMap(), quiet: Boolean = false): List<NeedsYouCandidate> {
        if (quiet) return emptyList()
        val room = (MAX_PER_DAY - existingKeys.size).coerceAtLeast(0)
        if (room == 0) return emptyList()
        return candidates.filter { it.key !in existingKeys && statuses["$day:${it.key}"] !in setOf("resolved", "dropped", "snoozed") }.take(room)
    }

    /** The single optional model pass: rank and reword ONLY these candidates; return JSON {"items":[{"key","title","why"}]}. */
    fun rankPrompt(candidates: List<NeedsYouCandidate>): String = buildString {
        appendLine("Rank these things that may need the user today and rewrite each title/why briefly in plain words. Keep at most ${MAX_PER_DAY}.")
        appendLine("Use ONLY keys from this list; never invent new items. Reply with ONLY JSON: {\"items\":[{\"key\":\"...\",\"title\":\"...\",\"why\":\"...\"}]}")
        candidates.forEach { appendLine("- key=${it.key} | kind=${it.kind} | title=${it.title} | why=${it.why}") }
    }
}
