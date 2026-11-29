package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.triggers.Calendar
import com.past9.phoneaos.triggers.CommitmentMarks
import com.past9.phoneaos.triggers.EventInfo
import com.past9.phoneaos.triggers.Marks
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Time arithmetic the model is bad at, and the commitment marks it must not invent: both are pure and tested without
 * Android. The tools that expose them only read (and, for a per-event override, write two settings extras).
 */
object TimeTools {
    /** Whole minutes from [now] to [at], never negative: a countdown never shows a past moment. */
    fun minutesUntil(at: Long, now: Long = System.currentTimeMillis()): Long = ((at - now) / 60_000L).coerceAtLeast(0)

    /**
     * A moment the model wrote: epoch ms, an ISO local date-time ("2026-11-24T15:00", a space works too) or a clock
     * time ("15:00", today, or tomorrow when that has passed). Null when it cannot be read.
     */
    fun parseMoment(raw: String, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Long? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (s.all { it.isDigit() } && s.length >= 10) return s.toLongOrNull()
        runCatching { Instant.parse(s) }.getOrNull()?.let { return it.toEpochMilli() }
        runCatching { ZonedDateTime.parse(s) }.getOrNull()?.let { return it.toInstant().toEpochMilli() }
        val normalized = s.replace(' ', 'T')
        runCatching { LocalDateTime.parse(normalized) }.getOrNull()?.let { return it.atZone(zone).toInstant().toEpochMilli() }
        runCatching { LocalTime.parse(normalized) }.getOrNull()?.let { t ->
            val day = java.time.LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
            val today = day.atTime(t).atZone(zone)
            val z = if (today.toInstant().toEpochMilli() < now) today.plusDays(1) else today
            return z.toInstant().toEpochMilli()
        }
        return null
    }

    fun iso(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(at), zone).withSecond(0).withNano(0)
            .format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)

    data class Plan(val eventId: Long, val title: String, val begin: Long, val prepMin: Int, val travelMin: Int, val marks: Marks)

    /** The marks of one event (by id, else the next meeting still ahead). Null when there is no such event. */
    fun plan(events: List<EventInfo>, eventId: Long?, prepMin: Int, travelMin: Int, now: Long = System.currentTimeMillis()): Plan? {
        val event = (if (eventId != null) events.firstOrNull { it.id == eventId }
        else events.filter { it.isMeeting && it.begin > now }.minByOrNull { it.begin }) ?: return null
        val prep = prepMin.coerceAtLeast(0)
        val travel = travelMin.coerceAtLeast(0)
        return Plan(event.id, event.title.ifBlank { "Meeting" }, event.begin, prep, travel, CommitmentMarks.marks(event.begin, prep, travel))
    }
}

/** "How long until 15:00?" — minutes and the moment, so the model never does clock arithmetic. */
class TimeUntilTool : Tool {
    override val spec = ToolSpec("time_until",
        "How long until a moment, in whole minutes and as a local date-time. Use it instead of doing clock arithmetic.",
        schema(listOf("at"), "at" to str("The moment: \"2026-11-24T15:00\", \"15:00\" or epoch milliseconds"),
            "what" to str("What it is, for the reply (\"the dentist\")"))
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val raw = input.optString("at").ifBlank { input.optString("when") }.ifBlank { input.optString("what") }
        val at = TimeTools.parseMoment(raw) ?: return JSONObject().put("error", "Could not read the moment: $raw").toString()
        return JSONObject().put("minutes", TimeTools.minutesUntil(at)).put("at", TimeTools.iso(at))
            .put("what", input.optString("what", "")).toString()
    }
}

/** The three marks of a commitment, with the user's prep and travel (and a per-event override). */
class CommitmentPlanTool(private val context: Context) : Tool {
    override val spec = ToolSpec("commitment_plan",
        "The get-ready, leave and start times of one commitment (a calendar meeting), from the user's prep and travel minutes. With prep_min or travel_min it saves that override for the event. Use it before telling the user when to leave.",
        schema(emptyList(),
            "event_id" to int("The calendar event id; omitted means the next meeting"),
            "prep_min" to int("Minutes to get ready, saved for this event when event_id is given"),
            "travel_min" to int("Minutes to travel, saved for this event when event_id is given"))
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        if (!Calendar.allowed(context)) return JSONObject().put("error", "The calendar is not allowed on this phone.").toString()
        val g = App.graph(context)
        val now = System.currentTimeMillis()
        val events = Calendar.events(context, now)
        val eventId = if (input.has("event_id")) input.optLong("event_id") else null
        val explicitPrep = if (input.has("prep_min")) input.optInt("prep_min") else null
        val explicitTravel = if (input.has("travel_min")) input.optInt("travel_min") else null
        if (eventId != null && (explicitPrep != null || explicitTravel != null)) g.settings.setEventMinutes(eventId, explicitPrep, explicitTravel)
        val prep = explicitPrep ?: eventId?.let { g.settings.prepMinutesFor(it) } ?: g.settings.prepMinutes()
        val travel = explicitTravel ?: eventId?.let { g.settings.travelMinutesFor(it) } ?: g.settings.travelMinutes()
        val plan = TimeTools.plan(events, eventId, prep, travel, now)
            ?: return JSONObject().put("error", "No upcoming meeting in the calendar.").toString()
        return JSONObject().put("event_id", plan.eventId).put("title", plan.title)
            .put("begin", TimeTools.iso(plan.begin)).put("prep_min", plan.prepMin).put("travel_min", plan.travelMin)
            .put("get_ready", TimeTools.iso(plan.marks.getReady)).put("leave", TimeTools.iso(plan.marks.leave))
            .put("start", TimeTools.iso(plan.marks.start))
            .put("keys", JSONObject().put("get_ready", CommitmentMarks.keys(plan.eventId, plan.begin).first)
                .put("leave", CommitmentMarks.keys(plan.eventId, plan.begin).second)
                .put("start", CommitmentMarks.keys(plan.eventId, plan.begin).third))
            .toString()
    }
}
