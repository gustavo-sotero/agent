package com.past9.phoneaos.calendar

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.MeetingCalendarHook
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerException
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.triggers.EventInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Calendar lifecycle hook for meeting briefs (A7.3). When the personal server is linked and the `meetings` flag is
 * on, a create/update of a phone calendar meeting creates/updates its server meeting and prepares the cited brief.
 * With no server or flag off it does no network at all; failures stay local and never block the UI. Only meeting ids
 * and non-sensitive fingerprints are stored locally (never titles or notes).
 */
object MeetingCalendar {
    const val EXTRA = MeetingCalendarHook.MAP_KEY
    private val lock = Any()

    /** Recurring calendar instances share a provider event id, so the start time is part of the key. */
    fun keyFor(event: EventInfo): String = MeetingCalendarHook.keyFor(event)

    data class Mapped(val meetingId: String, val fingerprint: String, val prepared: Boolean = false)
    data class EventPrep(val meetingId: String?, val brief: JSONObject?, val offline: Boolean)

    sealed interface HookResult {
        data object NotConfigured : HookResult
        data object Disabled : HookResult
        data object Ignored : HookResult
        data class Cached(val meetingId: String) : HookResult
        data class Prepared(val meetingId: String, val brief: JSONObject?) : HookResult
        data class Failed(val code: String) : HookResult
    }

    fun enabled(link: ServerLink): Boolean = link.configured && link.flag("meetings")

    fun fingerprint(event: EventInfo): String = MeetingCalendarHook.fingerprint(eventBody(event))

    private fun load(settings: SettingsStore): MutableMap<String, Mapped> {
        val out = LinkedHashMap<String, Mapped>()
        runCatching {
            val root = JSONObject(settings.extra(EXTRA) ?: "{}")
            for (key in root.keys()) {
                val o = root.optJSONObject(key) ?: continue
                val id = o.optString("meetingId")
                if (id.isNotBlank()) out[key] = Mapped(id, o.optString("fingerprint"), o.optBoolean("prepared", false))
            }
        }
        return out
    }

    private fun save(settings: SettingsStore, map: Map<String, Mapped>) {
        val root = JSONObject()
        map.forEach { (key, value) ->
            root.put(key, JSONObject().put("meetingId", value.meetingId).put("fingerprint", value.fingerprint).put("prepared", value.prepared))
        }
        settings.setExtra(EXTRA, root.toString())
    }

    fun mappedMeetingId(settings: SettingsStore, event: EventInfo): String? = synchronized(lock) { load(settings)[keyFor(event)]?.meetingId }

    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

    private fun eventBody(event: EventInfo): JSONObject = MeetingCalendarHook.bodyFor(event)

    private fun baseAndToken(link: ServerLink): Pair<String, String>? {
        val base = link.url ?: return null
        val token = link.token ?: return null
        return base to token
    }

    /** Called on calendar event create/update. Skips unchanged events; never throws. */
    suspend fun onEvent(
        settings: SettingsStore,
        link: ServerLink,
        event: EventInfo,
        client: ServerClient = ServerClient(),
        now: Long = System.currentTimeMillis(),
    ): HookResult {
        if (!link.configured) return HookResult.NotConfigured
        if (!link.flag("meetings")) return HookResult.Disabled
        if (!event.isMeeting) return HookResult.Ignored
        val (base, token) = baseAndToken(link) ?: return HookResult.NotConfigured
        val key = keyFor(event)
        val fp = fingerprint(event)
        val existing = synchronized(lock) { load(settings)[key] }
        if (existing != null && existing.fingerprint == fp && existing.prepared) return HookResult.Cached(existing.meetingId)
        return try {
            val meetingId: String
            if (existing != null) {
                meetingId = existing.meetingId
                client.request(base, token, "PATCH", "/meetings/${enc(meetingId)}", eventBody(event))
            } else {
                val created = client.request(base, token, "POST", "/meetings", eventBody(event))
                meetingId = created.optJSONObject("meeting")?.optString("id").orEmpty()
                if (meetingId.isBlank()) return HookResult.Failed("invalid_response")
            }
            val prep = client.request(base, token, "POST", "/meetings/${enc(meetingId)}/brief/prepare", JSONObject().put("requestAppData", true))
            synchronized(lock) {
                val map = load(settings)
                map[key] = Mapped(meetingId, fp, prepared = true)
                save(settings, map)
            }
            HookResult.Prepared(meetingId, prep.optJSONObject("brief"))
        } catch (e: ServerException) {
            HookResult.Failed(e.code)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            HookResult.Failed("meeting_sync_failed")
        }
    }

    /** Processes the upcoming meetings in a calendar sync; no network unless enabled. */
    suspend fun onEvents(
        settings: SettingsStore,
        link: ServerLink,
        events: List<EventInfo>,
        now: Long = System.currentTimeMillis(),
        client: ServerClient = ServerClient(),
    ): List<HookResult> {
        if (!enabled(link)) return emptyList()
        val upcoming = events.filter { it.isMeeting && it.end > now }.sortedBy { it.begin }
        return upcoming.map { onEvent(settings, link, it, client, now) }
    }

    /** Legacy background entry point kept as a thin delegate to the single [MeetingCalendarHook] implementation. */
    fun onEventsInBackground(context: Context, events: List<EventInfo>, now: Long = System.currentTimeMillis()) {
        runCatching {
            val settings = App.graph(context).settings
            val link = ServerLink(settings)
            if (!enabled(link)) return
            App.graph(context).scope.launch(Dispatchers.IO) { runCatching { MeetingCalendarHook.sync(context, now, events) } }
        }
    }

    /** Prep card data for one calendar event: citations-only brief from the server, or an offline marker. */
    suspend fun prepForEvent(
        settings: SettingsStore,
        link: ServerLink,
        event: EventInfo,
        client: ServerClient = ServerClient(),
    ): EventPrep {
        if (!event.isMeeting || !enabled(link)) return EventPrep(null, null, offline = true)
        val (base, token) = baseAndToken(link) ?: return EventPrep(null, null, offline = true)
        return try {
            val key = keyFor(event)
            val fp = fingerprint(event)
            val mapped = synchronized(lock) { load(settings)[key] }
            val existing = mapped?.meetingId
            val meetingId = if (existing == null) {
                val created = client.request(base, token, "POST", "/meetings", eventBody(event))
                val newId = created.optJSONObject("meeting")?.optString("id")?.takeUnless { it.isNullOrBlank() } ?: return EventPrep(null, null, offline = true)
                synchronized(lock) {
                    val map = load(settings)
                    map[key] = Mapped(newId, fp)
                    save(settings, map)
                }
                newId
            } else {
                if (mapped?.fingerprint != fp) {
                    client.request(base, token, "PATCH", "/meetings/${enc(existing)}", eventBody(event))
                    synchronized(lock) {
                        val map = load(settings)
                        map[key] = Mapped(existing, fp)
                        save(settings, map)
                    }
                }
                existing
            }
            val prep = client.request(base, token, "POST", "/meetings/${enc(meetingId)}/brief/prepare", JSONObject().put("requestAppData", true))
            if (!prep.has("error")) synchronized(lock) {
                val map = load(settings)
                val prior = map[key]
                if (prior != null && prior.meetingId == meetingId) {
                    map[key] = prior.copy(fingerprint = fp, prepared = true)
                    save(settings, map)
                }
            }
            EventPrep(meetingId, prep.optJSONObject("brief"), offline = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Server is enabled but could not answer: no fabricated brief and not "no server connected".
            EventPrep(null, null, offline = false)
        }
    }
}
