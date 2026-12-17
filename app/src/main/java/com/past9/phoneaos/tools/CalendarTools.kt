package com.past9.phoneaos.tools

import android.content.Context
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.triggers.Calendar
import com.past9.phoneaos.triggers.EventInfo
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject

/** Where [CalendarReadTool] gets events from; [Calendar.read] is the real implementation, tests pass a fake. */
fun interface CalendarEventsSource {
    fun read(from: Long, to: Long, limit: Int, zone: ZoneId): Calendar.ReadResult
}

/**
 * Read-only access to the phone's own calendar. It is the native, first-choice path for calendar questions; connected
 * accounts (Composio) are only a fallback when permission is missing, the provider fails, or the user asks about an
 * online account or an action native cannot do.
 */
class CalendarReadTool(
    private val source: CalendarEventsSource,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) : Tool {
    constructor(context: Context) : this(CalendarEventsSource { from, to, limit, zone ->
        Calendar.read(context, from, to, limit, zone)
    })

    override val spec: ToolSpec = ToolSpec("calendar_read",
        "Read events from the phone's own calendar over a bounded window. Read-only; includes timed " +
            "meetings and all-day events such as subscribed holidays. Use this first for calendar or agenda questions. " +
            "from/to accept local dates (YYYY-MM-DD, local midnight) or date-times; to is exclusive; omit to to read " +
            "the next `days` days; limit caps the result and reports truncated.",
        schema(
            emptyList(),
            "from" to str("Optional local date YYYY-MM-DD (midnight) or date-time to start the window; defaults to now."),
            "to" to str("Optional local date YYYY-MM-DD (exclusive next midnight) or date-time; defaults to `days` after from."),
            "days" to int("Number of days from `from` when `to` is omitted; default 7, between 1 and 60."),
            "limit" to int("Maximum events to return; default 50, between 1 and 100."),
        ),
    )

    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val zone = zone()
        val parsed = CalendarReadWindow.parse(input, now(), zone)
        if (parsed is CalendarReadWindow.Parsed.Bad) {
            return JSONObject().put("error", parsed.message).put("code", parsed.code).toString()
        }
        val window = (parsed as CalendarReadWindow.Parsed.Ok).window
        val result = try {
            source.read(window.from, window.to, window.limit, zone)
        } catch (e: Exception) {
            Calendar.ReadResult.ProviderFailed
        }
        return when (result) {
            is Calendar.ReadResult.NoPermission -> error(
                "permission_denied",
                "Calendar permission (READ_CALENDAR) is not granted on this phone.",
            )
            is Calendar.ReadResult.ProviderFailed -> error(
                "provider_failure",
                "The phone's calendar provider failed to return events.",
            )
            is Calendar.ReadResult.Events -> {
                val ordered = result.events.sortedWith(
                    compareBy<EventInfo>({ effectiveStart(it, zone) }, { it.title }, { it.id }),
                )
                val events = JSONArray()
                for (event in ordered) events.put(eventJson(event, zone))
                JSONObject()
                    .put("ok", true)
                    .put("from", TimeTools.iso(window.from, zone))
                    .put("to", TimeTools.iso(window.to, zone))
                    .put("zone", zone.id)
                    .put("count", result.events.size)
                    .put("truncated", result.truncated)
                    .put("empty", result.events.isEmpty())
                    .apply {
                        if (result.events.isEmpty()) put("message", "No events in this window.")
                    }
                    .put("events", events)
                    .toString()
            }
        }
    }

    private fun error(code: String, message: String): String =
        JSONObject().put("error", message).put("code", code).toString()

    private fun effectiveStart(event: EventInfo, zone: ZoneId): Long =
        if (event.allDay) {
            Instant.ofEpochMilli(event.begin).atZone(ZoneOffset.UTC).toLocalDate()
                .atStartOfDay(zone).toInstant().toEpochMilli()
        } else {
            event.begin
        }

    private fun eventJson(event: EventInfo, zone: ZoneId): JSONObject {
        val start: String
        val end: String
        if (event.allDay) {
            // CalendarContract stores all-day begin/end at UTC midnight for the local calendar date. Reading the date
            // in UTC keeps 2026-12-25 as 2026-12-25 regardless of the phone's zone.
            start = Instant.ofEpochMilli(event.begin).atZone(ZoneOffset.UTC).toLocalDate().toString()
            end = Instant.ofEpochMilli(event.end).atZone(ZoneOffset.UTC).toLocalDate().toString()
        } else {
            start = TimeTools.iso(event.begin, zone)
            end = TimeTools.iso(event.end, zone)
        }
        return JSONObject()
            .put("id", event.id)
            .put("title", event.title)
            .put("all_day", event.allDay)
            .put("start", start)
            .put("end", end)
            .put("online", event.online)
            .put("declined", event.declined)
    }
}

/** Parses and bounds the [CalendarReadTool] input before it reaches the calendar provider. */
object CalendarReadWindow {
    const val DEFAULT_DAYS = 7
    const val MAX_DAYS = 60
    const val DEFAULT_LIMIT = 50
    const val MAX_LIMIT = 100
    const val MAX_SPAN_DAYS = 366

    data class Window(val from: Long, val to: Long, val limit: Int)

    sealed interface Parsed {
        data class Ok(val window: Window) : Parsed
        data class Bad(val code: String, val message: String) : Parsed
    }

    fun parse(input: JSONObject, now: Long, zone: ZoneId): Parsed {
        val fromRaw = when {
            !input.has("from") || input.isNull("from") -> ""
            input.opt("from") is String -> input.optString("from")
            else -> return badString("from")
        }
        val from = if (fromRaw.isBlank()) {
            now
        } else {
            parseFrom(fromRaw, now, zone)
                ?: return Parsed.Bad("invalid_window", "from must be a local date YYYY-MM-DD or a valid date-time.")
        }
        val toRaw = when {
            !input.has("to") || input.isNull("to") -> ""
            input.opt("to") is String -> input.optString("to")
            else -> return badString("to")
        }
        val explicitTo = if (toRaw.isBlank()) {
            null
        } else {
            parseTo(toRaw, now, zone)
                ?: return Parsed.Bad("invalid_window", "to must be a local date YYYY-MM-DD or a valid date-time.")
        }

        val days = when (val parsed = intField(input, "days")) {
            IntField.Missing -> DEFAULT_DAYS
            IntField.Invalid -> return Parsed.Bad("invalid_window", "days must be an integer between $DEFAULT_DAYS and $MAX_DAYS.")
            is IntField.Value -> {
                if (parsed.value !in 1..MAX_DAYS) {
                    return Parsed.Bad("invalid_window", "days must be between 1 and $MAX_DAYS.")
                }
                parsed.value
            }
        }
        val limit = when (val parsed = intField(input, "limit")) {
            IntField.Missing -> DEFAULT_LIMIT
            IntField.Invalid -> return Parsed.Bad("invalid_limit", "limit must be an integer between 1 and $MAX_LIMIT.")
            is IntField.Value -> {
                if (parsed.value !in 1..MAX_LIMIT) {
                    return Parsed.Bad("invalid_limit", "limit must be between 1 and $MAX_LIMIT.")
                }
                parsed.value
            }
        }
        val to = explicitTo ?: Instant.ofEpochMilli(from).atZone(zone).plusDays(days.toLong()).toInstant().toEpochMilli()
        if (to <= from) {
            return Parsed.Bad("invalid_window", "to must be after from.")
        }
        if (to - from > MAX_SPAN_DAYS * 86_400_000L) {
            return Parsed.Bad("invalid_window", "The calendar window may span at most $MAX_SPAN_DAYS days.")
        }
        return Parsed.Ok(Window(from, to, limit))
    }

    private fun parseFrom(raw: String, now: Long, zone: ZoneId): Long? {
        val date = runCatching { LocalDate.parse(raw.trim()) }.getOrNull()
        if (date != null) return date.atStartOfDay(zone).toInstant().toEpochMilli()
        return TimeTools.parseMoment(raw, now, zone)
    }

    private fun parseTo(raw: String, now: Long, zone: ZoneId): Long? {
        val date = runCatching { LocalDate.parse(raw.trim()) }.getOrNull()
        // A plain date as `to` means the whole day, so it is exclusive: the next local midnight.
        if (date != null) return date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return TimeTools.parseMoment(raw, now, zone)
    }

    private sealed interface IntField {
        data object Missing : IntField
        data object Invalid : IntField
        data class Value(val value: Int) : IntField
    }

    private fun intField(input: JSONObject, key: String): IntField {
        if (!input.has(key) || input.isNull(key)) return IntField.Missing
        val raw = input.opt(key)
        return when (raw) {
            is Int -> IntField.Value(raw)
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) IntField.Value(raw.toInt()) else IntField.Invalid
            is Short -> IntField.Value(raw.toInt())
            is Byte -> IntField.Value(raw.toInt())
            is Double -> if (raw.isFinite() && raw == Math.floor(raw) && raw in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
                IntField.Value(raw.toInt())
            } else IntField.Invalid
            else -> IntField.Invalid
        }
    }

    private fun badString(key: String) = Parsed.Bad("invalid_window", "$key must be a string.")
}
