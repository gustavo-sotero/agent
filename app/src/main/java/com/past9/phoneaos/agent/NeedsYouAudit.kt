package com.past9.phoneaos.agent

import android.content.Context
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.NeedsYouDao
import com.past9.phoneaos.data.NeedsYouRow
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.triggers.Calendar
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.ZoneId

/** Snooze/resolve/drop transitions and the daily visible cap over the persisted needs_you rows. */
object NeedsYouStore {
    const val DEFAULT_SNOOZE_MS = 3_600_000L

    /** At most 3 per day; resolved/dropped and still-snoozed rows stay out. A snooze that ran out shows again. */
    fun visible(rows: List<NeedsYouRow>, now: Long): List<NeedsYouRow> = rows
        .filter { it.status == "new" || (it.status == "snoozed" && (it.snoozedUntil ?: Long.MAX_VALUE) <= now) }
        .take(NeedsYouEngine.MAX_PER_DAY)

    /** Persists new candidates for [day], deduping by (day,key) and never exceeding the daily cap. */
    suspend fun persist(dao: NeedsYouDao, day: String, candidates: List<NeedsYouCandidate>, now: Long): List<NeedsYouRow> {
        val existing = dao.forDay(day)
        val room = (NeedsYouEngine.MAX_PER_DAY - existing.size).coerceAtLeast(0)
        if (room == 0) return emptyList()
        val seen = existing.map { it.key }.toMutableSet()
        val out = mutableListOf<NeedsYouRow>()
        for (c in candidates) {
            if (out.size >= room) break
            if (!seen.add(c.key)) continue
            val row = NeedsYouRow(
                day = day, key = c.key, kind = c.kind, title = c.title.take(140), why = c.why.take(240),
                targetJson = JSONObject().put("target", c.target).toString(), status = "new", createdAt = now,
            )
            val id = runCatching { dao.insert(row) }.getOrDefault(-1L)
            if (id > 0) out += row.copy(id = id)
        }
        return out
    }

    suspend fun snooze(dao: NeedsYouDao, id: Long, until: Long): Boolean {
        val row = dao.byId(id) ?: return false
        if (row.status == "resolved" || row.status == "dropped") return false
        dao.setStatus(id, "snoozed", row.resolvedAt, until)
        return true
    }

    suspend fun resolve(dao: NeedsYouDao, id: Long, now: Long): Boolean {
        val row = dao.byId(id) ?: return false
        if (row.status == "resolved" || row.status == "dropped") return false
        dao.setStatus(id, "resolved", now, null)
        return true
    }

    suspend fun drop(dao: NeedsYouDao, id: Long): Boolean {
        val row = dao.byId(id) ?: return false
        if (row.status == "resolved" || row.status == "dropped") return false
        dao.setStatus(id, "dropped", null, null)
        return true
    }
}

/** Optional email connector adapter: disabled or failing means no candidates, never an error. */
object NeedsYouEmail {
    fun parse(json: JSONObject?): List<Pair<String, String>> {
        val data = json?.optJSONObject("data") ?: json ?: return emptyList()
        val arr = data.optJSONArray("messages") ?: data.optJSONArray("threads") ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>(); val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            // A thread whose latest message is ours (sent/answered) is not unanswered.
            val last = o.optJSONArray("messages")?.let { m -> if (m.length() > 0) m.optJSONObject(m.length() - 1) else null }
            val labels = o.optString("labelIds") + " " + (last?.optString("labelIds") ?: "")
            val ours = o.optBoolean("fromMe", false) || o.optBoolean("from_me", false) || o.optBoolean("answered", false) ||
                o.optString("direction").equals("outbound", true) || o.optString("lastMessageFrom").equals("me", true) ||
                (last != null && (last.optBoolean("fromMe", false) || last.optString("direction").equals("outbound", true) ||
                    last.optString("from").equals("me", true) || labels.contains("SENT", ignoreCase = true)))
            if (ours) continue
            val id = o.optString("threadId").ifBlank { o.optString("id") }.trim()
            val subject = o.optString("subject").ifBlank { o.optString("snippet") }.trim()
            if (id.isBlank() || !seen.add(id)) continue
            out += id to subject.ifBlank { "Unanswered email" }
            if (out.size >= 5) break
        }
        return out
    }

    suspend fun threads(enabled: Boolean, fetch: suspend () -> JSONObject?): List<Pair<String, String>> {
        if (!enabled) return emptyList()
        return runCatching { parse(fetch()) }.getOrDefault(emptyList())
    }
}

/** The daily "Precisa de você" audit: rules first, one optional model rewrite, quiet hours respected. */
object NeedsYouAudit {
    private const val CALENDAR_PAST_MS = 2 * 3_600_000L
    private const val CALENDAR_AHEAD_MS = 12 * 3_600_000L
    private const val MODEL_TIMEOUT_MS = 20_000L

    suspend fun audit(
        dao: NeedsYouDao,
        tasks: List<NeedsYouEngine.OverdueTask>,
        events: List<NeedsYouEngine.CalendarEvent>,
        threads: List<Pair<String, String>>,
        day: String,
        now: Long,
        quiet: Boolean = false,
        rank: (suspend (String) -> String?)? = null,
    ): List<NeedsYouRow> {
        if (quiet) return emptyList()
        val existing = dao.forDay(day)
        if (existing.size >= NeedsYouEngine.MAX_PER_DAY) return emptyList()
        val statuses = existing.associate { "$day:${it.key}" to it.status }
        val candidates = NeedsYouEngine.candidates(tasks, events, threads, now)
        val allowed = NeedsYouEngine.forDay(candidates, existing.map { it.key }.toSet(), day, statuses, quiet = false)
        if (allowed.isEmpty()) return emptyList()
        val ranked = if (rank == null) allowed.take(NeedsYouEngine.MAX_PER_DAY) else {
            // Model failure, timeout or invalid JSON falls back to the deterministic candidates.
            val raw = runCatching { rank(NeedsYouEngine.rankPrompt(allowed)) }.getOrNull()
            NeedsYouEngine.applyModel(allowed, raw)
        }
        return NeedsYouStore.persist(dao, day, ranked, now)
    }

    /** Reads what the phone already has and runs the audit. Never posts chat messages or notifications. */
    suspend fun auditFor(
        context: Context,
        db: AppDb,
        settings: SettingsStore,
        runtime: AgentRuntime?,
        day: String,
        now: Long,
        quiet: Boolean,
        rank: (suspend (String) -> String?)? = null,
    ): List<NeedsYouRow> {
        if (quiet) return emptyList()
        val policy = com.past9.phoneaos.policy.PolicyStore(settings)
        if (policy.paused("global") || policy.paused("agent", "main") || policy.paused("agent", "overnight") || policy.paused("tool", "overnight")) return emptyList()
        if (rank == null && db.needsYou().forDay(day).size >= NeedsYouEngine.MAX_PER_DAY) return emptyList()
        val tasks = runCatching { db.tasks().openTasks() }.getOrDefault(emptyList())
            .filter { it.status != "done" && it.dueAt != null && it.dueAt < now }
            .map { NeedsYouEngine.OverdueTask(it.id, it.title, it.dueAt!!) }
        val events = calendarEvents(context, settings, now)
        val threads = emailThreads(settings, runtime)
        val effectiveRank: (suspend (String) -> String?)? = rank ?: runtime?.let { rt ->
            { prompt -> withTimeoutOrNull(MODEL_TIMEOUT_MS) { runCatching { rt.quietRun(prompt, withMemoryTools = false) }.getOrNull() } }
        }
        return audit(db.needsYou(), tasks, events, threads, day, now, quiet, effectiveRank)
    }

    /**
     * Maps readable calendar events into conflict candidates, taking travel and prep buffers from the user's settings
     * (per-event overrides included). Online events need no travel time; declined/all-day/invalid events are skipped.
     */
    fun calendarEventsFrom(
        raw: List<com.past9.phoneaos.triggers.EventInfo>,
        travelMinutes: (Long) -> Int = { 0 },
        prepMinutes: (Long) -> Int = { 0 },
    ): List<NeedsYouEngine.CalendarEvent> = raw.filter { !it.allDay && !it.declined && it.end > it.begin }
        .map { e ->
            NeedsYouEngine.CalendarEvent(
                id = e.id.toString(), title = e.title, startsAt = e.begin, endsAt = e.end,
                travelMs = if (e.online) 0L else travelMinutes(e.id).coerceAtLeast(0) * 60_000L,
                prepMs = prepMinutes(e.id).coerceAtLeast(0) * 60_000L,
            )
        }

    private fun calendarEvents(context: Context, settings: SettingsStore, now: Long): List<NeedsYouEngine.CalendarEvent> {
        val result = runCatching { Calendar.read(context, now - CALENDAR_PAST_MS, now + CALENDAR_AHEAD_MS, 50, ZoneId.systemDefault()) }.getOrNull()
        val events = (result as? Calendar.ReadResult.Events)?.events ?: return emptyList()
        return calendarEventsFrom(events, { settings.travelMinutesFor(it) }, { settings.prepMinutesFor(it) })
    }

    private suspend fun emailThreads(settings: SettingsStore, runtime: AgentRuntime?): List<Pair<String, String>> {
        val enabled = settings.state.value.composioEnabled && settings.composioKey()?.isNotBlank() == true
        return NeedsYouEmail.threads(enabled) {
            runtime?.composio?.execute("GMAIL_FETCH_EMAILS",
                JSONObject().put("query", "is:unread -from:me").put("max_results", 5))
        }
    }
}
