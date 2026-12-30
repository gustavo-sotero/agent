package com.past9.phoneaos.server

import android.content.Context
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.triggers.Calendar
import com.past9.phoneaos.triggers.EventInfo
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant

/**
 * Mirrors upcoming calendar meetings to the personal server: POST /v1/meetings (idempotent by eventId when supplied)
 * and POST /v1/meetings/{id}/brief/prepare {requestAppData:true}. Only events starting in (now, now+7d] are eligible;
 * declined/cancelled/all-day events are excluded. Synced keys are bounded to 200 in DataStore; failures record only
 * machine codes and never throw out of the background worker.
 */
object MeetingCalendarHook {
    const val MAP_KEY = "calendar_meeting_map"
    const val SYNCED_KEY = "meeting_calendar_synced"
    const val MAX_KEYS = 200
    const val WINDOW_MS = 7L * 24 * 60 * 60 * 1000
    private val lock = Mutex()

    interface HookClient {
        suspend fun create(base: String, token: String, body: JSONObject, idempotencyKey: String): JSONObject
        suspend fun prepare(base: String, token: String, meetingId: String): JSONObject
    }

    class DefaultHookClient(private val client: ServerClient = ServerClient()) : HookClient {
        override suspend fun create(base: String, token: String, body: JSONObject, idempotencyKey: String): JSONObject =
            client.request(base, token, "POST", "/meetings", body, idempotencyKey)
        override suspend fun prepare(base: String, token: String, meetingId: String): JSONObject =
            client.request(base, token, "POST", "/meetings/${enc(meetingId)}/brief/prepare", JSONObject().put("requestAppData", true))
    }

    /** In-memory hook client for tests and previews; records every server call without network. */
    class FakeHookClient(
        private val existingEventIds: Set<String> = emptySet(),
        private val failCreateFor: Set<String> = emptySet(),
        private val failPrepareFor: Set<String> = emptySet(),
    ) : HookClient {
        val createdEventIds = mutableListOf<String>()
        val bodies = mutableListOf<JSONObject>()
        val prepareMeetingIds = mutableListOf<String>()
        val prepareCalls: Int get() = prepareMeetingIds.size
        val existing: MutableSet<String> = existingEventIds.toMutableSet()

        override suspend fun create(base: String, token: String, body: JSONObject, idempotencyKey: String): JSONObject {
            val eventId = body.optString("eventId")
            bodies += body
            if (eventId in failCreateFor) throw ServerException("network_error", "offline")
            createdEventIds += eventId
            val id = "mt-$eventId"
            return JSONObject()
                .put("meeting", JSONObject().put("id", id).put("eventId", eventId))
                .put("existing", eventId in existing)
        }

        override suspend fun prepare(base: String, token: String, meetingId: String): JSONObject {
            if (meetingId.removePrefix("mt-") in failPrepareFor) throw ServerException("server_error", "prepare failed")
            prepareMeetingIds += meetingId
            return JSONObject().put("ok", true)
        }
    }

    data class SyncedMeeting(val eventId: String, val meetingId: String, val fingerprint: String, val prepared: Boolean)

    data class SyncResult(
        val configured: Boolean = false,
        val checked: Int = 0,
        val synced: Int = 0,
        val cached: Int = 0,
        val failed: Int = 0,
        val prepared: Int = 0,
        val errors: Map<String, String> = emptyMap(),
        val meetings: List<SyncedMeeting> = emptyList(),
    ) {
        val skipped: Int get() = checked - synced - cached - failed
    }

    /** Copies a compact fingerprint for one event; excludes transient display fields not sent to the server. */
    /** Recurring events share the provider event id across instances, so the start instant is part of the key. */
    fun keyFor(event: EventInfo): String = "calendar:${event.id}:${Instant.ofEpochMilli(event.begin)}"

    fun bodyFor(event: EventInfo): JSONObject {
        val start = Instant.ofEpochMilli(event.begin).toString()
        val end = Instant.ofEpochMilli(if (event.end > event.begin) event.end else event.end.coerceAtLeast(event.begin)).toString()
        // The phone provider only exposes an attendee count, while the server schema requires an array of
        // names/objects; never fabricate identities, send an empty array when no named list is available.
        return JSONObject()
            .put("eventId", keyFor(event))
            .put("title", event.title.ifBlank { "Meeting" })
            .put("startsAt", start)
            .put("endsAt", end)
            .put("attendees", JSONArray())
            .put("location", event.location)
    }

    fun fingerprint(body: JSONObject): String {
        val canonical = listOf("eventId", "title", "startsAt", "endsAt", "attendees", "location")
            .joinToString("\n") { k -> k + "=" + body.opt(k).toString() }
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
    }

    suspend fun sync(
        context: Context,
        now: Long = System.currentTimeMillis(),
        events: List<EventInfo>? = null,
        client: HookClient? = null,
    ): SyncResult = lock.withLock {
        val appContext = context.applicationContext
        val settings = SettingsStore(appContext)
        val link = ServerLink(settings)
        if (!link.configured) return@withLock SyncResult(configured = false)
        val base = link.url ?: return@withLock SyncResult(configured = false)
        val token = link.token ?: return@withLock SyncResult(configured = false)
        if (!link.flag("meetings")) return@withLock SyncResult(configured = true)
        // A transient provider failure must not look like an empty calendar and prune cached meeting state.
        val source = if (events != null) events else Calendar.eventsOrNull(appContext, now, WINDOW_MS)
            ?: return@withLock SyncResult(configured = true)
        val eligible = source.filter { ev ->
            ev.isMeeting && !ev.declined && ev.begin > now && ev.begin <= now + WINDOW_MS
        }
        val rawEvents = events
        val hook = client ?: DefaultHookClient()
        val state = loadState(settings)
        val errors = LinkedHashMap<String, String>()
        val meetings = mutableListOf<SyncedMeeting>()
        var synced = 0
        var cached = 0
        var failed = 0
        var preparedCount = 0
        for (ev in eligible) {
            val key = keyFor(ev)
            val body = bodyFor(ev)
            val fp = fingerprint(body)
            val prior = state.mapped[key]
            if (prior != null && prior.fingerprint == fp && prior.prepared) {
                cached++
                meetings += prior
                syncKeyList(state, key)
                continue
            }
            try {
                val created = hook.create(base, token, body, "meeting-event-$key")
                val meeting = created.optJSONObject("meeting")
                val id = meeting?.optString("id")?.takeIf { it.isNotBlank() }
                    ?: throw ServerException("invalid_response", "Server did not return a meeting id.")
                var prepared = prior?.prepared == true && prior.fingerprint == fp
                if (!prepared) {
                    val prep = hook.prepare(base, token, id)
                    prepared = !prep.has("error")
                    if (prepared) preparedCount++
                }
                val entry = SyncedMeeting(key, id, fp, prepared)
                state.mapped[key] = entry
                meetings += entry
                syncKeyList(state, key)
                synced++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                failed++
                errors[key] = safeCode(e)
            }
        }
        // A full calendar listing is authoritative for the seven-day window; bound stored keys to 200 while
        // never evicting keys still present in the current window just to keep stale historical entries.
        if (rawEvents == null) {
            val activeIds = eligible.map { keyFor(it) }.toSet()
            val keep = retainedKeys(state.synced, activeIds)
            state.synced.clear(); state.synced.addAll(keep)
            state.mapped.keys.retainAll(state.synced.toSet())
        } else {
            while (state.synced.size > MAX_KEYS) {
                val dropped = state.synced.removeAt(0)
                state.mapped.remove(dropped)
            }
        }
        saveState(settings, state)
        SyncResult(
            configured = true,
            checked = eligible.size,
            synced = synced,
            cached = cached,
            failed = failed,
            prepared = preparedCount,
            errors = errors,
            meetings = meetings,
        )
    }

    private fun safeCode(t: Throwable): String = when (t) {
        is ServerException -> t.code.take(64)
        else -> (t.message ?: "failed").substringBefore(':').take(64).ifBlank { "failed" }
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    private data class State(
        val synced: MutableList<String>,
        val mapped: MutableMap<String, SyncedMeeting>,
    )

    private fun loadState(settings: SettingsStore): State {
        val arr = runCatching { JSONArray(settings.extra(SYNCED_KEY) ?: "[]") }.getOrElse { JSONArray() }
        val synced = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.distinct().toMutableList()
        val mapped = LinkedHashMap<String, SyncedMeeting>()
        runCatching {
            val all = JSONObject(settings.extra(MAP_KEY) ?: "{}")
            val keys = all.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = all.optJSONObject(k) ?: continue
                val id = o.optString("meetingId")
                if (id.isBlank()) continue
                mapped[k] = SyncedMeeting(k, id, o.optString("fingerprint"), o.optBoolean("prepared", false))
            }
        }
        return State(synced, mapped)
    }

    private fun saveState(settings: SettingsStore, state: State) {
        val arr = JSONArray(); state.synced.forEach { arr.put(it) }
        settings.setExtra(SYNCED_KEY, arr.toString())
        val map = JSONObject()
        state.mapped.forEach { (k, v) ->
            map.put(k, JSONObject().put("meetingId", v.meetingId).put("fingerprint", v.fingerprint).put("prepared", v.prepared))
        }
        settings.setExtra(MAP_KEY, map.toString())
    }

    /** Keeps every currently active window key and fills the remaining budget with the newest inactive keys. */
    internal fun retainedKeys(synced: List<String>, activeIds: Set<String>, max: Int = MAX_KEYS): List<String> {
        val active = synced.filter { it in activeIds }.distinct().takeLast(max)
        val room = (max - active.size).coerceAtLeast(0)
        val inactive = synced.filter { it !in activeIds }.distinct().takeLast(room)
        return (active + inactive).distinct()
    }

    private fun syncKeyList(state: State, key: String) {
        state.synced.remove(key)
        state.synced.add(key)
        while (state.synced.size > MAX_KEYS) {
            val dropped = state.synced.removeAt(0)
            state.mapped.remove(dropped)
        }
    }

    /** Testing helper: clears the bounded synced key map in DataStore. */
    fun clearForTest(settings: SettingsStore) {
        settings.setExtra(SYNCED_KEY, null)
        settings.setExtra(MAP_KEY, null)
    }
}
