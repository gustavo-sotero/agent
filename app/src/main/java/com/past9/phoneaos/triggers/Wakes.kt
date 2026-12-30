package com.past9.phoneaos.triggers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.past9.phoneaos.App
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.system.ExactAlarms
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** The phone side of [WakeEngine]: wakes live in the routines table (kind "wake"), the clock is an exact alarm. */
object Wakes {
    const val KIND = "wake"
    private val lock = Mutex()

    fun state(context: Context): QuietState {
        val settings = App.graph(context).settings
        val hours = QuietHours.parse(settings.extra("quiet_hours")) ?: QuietHours()
        return QuietState(hours, QuietMode.parse(settings.extra("quiet_mode")))
    }

    fun quiet(context: Context): QuietHours = state(context).hours

    fun mode(context: Context): QuietMode = state(context).mode

    /** True when the app's quiet window is not in effect now: close-scope notices may be posted. */
    fun quietNotice(context: Context, now: ZonedDateTime = ZonedDateTime.now()): Boolean =
        !state(context).hours.isQuiet(now)

    fun toRow(w: Wake): TriggerRow = TriggerRow(id = w.id, name = w.reason, kind = KIND, spec = w.at.toString(), prompt = w.job,
        cursor = JSONObject().put("check", w.check.toJson()).put("urgent", w.urgent).put("retry", w.retryMinutes).put("max", w.maxTries)
            .put("tries", w.tries).put("source", w.source).put("key", w.key).put("since", w.since).toString(),
        createdAt = if (w.createdAt > 0) w.createdAt else System.currentTimeMillis())

    fun fromRow(t: TriggerRow): Wake? {
        val at = t.spec.toLongOrNull() ?: return null
        val c = runCatching { JSONObject(t.cursor) }.getOrElse { JSONObject() }
        return Wake(t.id, t.name, t.prompt, at, Check.fromJson(c.optJSONObject("check")), c.optBoolean("urgent"), c.optInt("retry"),
            c.optInt("max", 1), c.optInt("tries"), c.optString("source", "agent"), c.optString("key"), c.optLong("since"), t.createdAt)
    }

    class Store(private val context: Context) : WakeStore {
        private val dao get() = App.graph(context).db.triggers()
        override suspend fun all() = dao.list().filter { it.kind == KIND && it.enabled }.mapNotNull { fromRow(it) }
        override suspend fun save(w: Wake): Long = dao.upsert(toRow(w)).let { if (w.id > 0) w.id else it }
        override suspend fun delete(id: Long) = dao.delete(id)
        private val prefs get() = context.getSharedPreferences("wakes", Context.MODE_PRIVATE)
        override suspend fun done(): Set<String> = prefs.getStringSet("done", emptySet())!!
        override suspend fun markDone(key: String) {
            // Newest 300 are plenty: calendar wakes only look 36 hours ahead and 4 back.
            val list = (prefs.getString("doneList", "")!!.split('\n').filter { it.isNotBlank() } + key).takeLast(300)
            prefs.edit().putString("doneList", list.joinToString("\n")).putStringSet("done", list.toSet()).commit()
        }
    }

    /** Apps that bring meeting notes or transcripts, and the words their notifications use. */
    private val transcriptApps = listOf("fathom", "gmail", "outlook", "teams", "otter", "fireflies", "zoom", "wispr", "meet", "read.ai", "tl;dv", "granola")
    private val transcriptWords = listOf("transcript", "notes", "recap", "summary", "action items", "recording")

    class Probes(private val context: Context) : WakeProbes {
        override suspend fun check(w: Wake, now: Long): Probe {
            val g = App.graph(context)
            val c = w.check
            return when (c.type) {
                Check.NONE -> Probe.Found("")
                Check.HEADS_UP -> {
                    val inMin = ((w.since - now) / 60_000).coerceAtLeast(0)
                    // A mark before the meeting (get ready, leave) is gone once the meeting begins. The start mark
                    // has at == since, so it must still tell in the instant after its own alarm fires.
                    if (w.since in 1 until now && w.at < w.since) Probe.Gone else {
                        // The stored reason is also the model's prompt and stays English on purpose; what the
                        // phone shows is the event's own name, with the localized countdown line underneath.
                        val name = w.reason.substringBefore(':').removeSuffix(" starts now").trim().ifBlank { w.reason }
                        Probe.Tell(name,
                            context.getString(com.past9.phoneaos.R.string.svc_wake_starts_in, inMin, java.time.Instant.ofEpochMilli(w.since).atZone(java.time.ZoneId.systemDefault()).toLocalTime().withSecond(0).withNano(0).toString()))
                    }
                }
                Check.TASK_OPEN -> {
                    val t = g.db.tasks().task(c.taskId)
                    if (t == null || t.status == "done") Probe.Gone else Probe.Found("Task #${t.id} \"${t.title}\" is still ${t.status}.")
                }
                Check.NOTIFICATION -> {
                    val hits = g.db.notifications().since(w.since).filter { n ->
                        (c.app.isBlank() || n.app.contains(c.app, true) || n.pkg.contains(c.app, true)) &&
                            (c.words.isEmpty() || c.words.any { word -> n.title.contains(word, true) || n.text.contains(word, true) })
                    }
                    if (hits.isEmpty()) Probe.Nothing else Probe.Found(hits.take(5).joinToString("\n") { "${it.app}: ${it.title}: ${it.text.take(200)}" })
                }
                Check.TRANSCRIPT -> {
                    val notes = g.db.notifications().since(w.since)
                    val hits = notes.filter { n ->
                        val app = (n.app + " " + n.pkg).lowercase(); val body = (n.title + " " + n.text).lowercase()
                        transcriptApps.any { it in app } && (transcriptWords.any { it in body } || c.words.any { it.lowercase() in body })
                    }
                    when {
                        hits.isNotEmpty() -> Probe.Found(hits.take(4).joinToString("\n") { "${it.app}: ${it.title}: ${it.text.take(200)}" })
                        // No way to see a transcript arrive (no notification access to any notes app): let the agent look once,
                        // on the second try (about 25 min after the end), rather than never.
                        !canSeeTranscripts(context) && w.tries >= 1 ->
                            Probe.Found("(The phone can't see notes apps' notifications, so look for the transcript yourself: Fathom, Gmail, Teams. If there is none yet, reply QUIET.)")
                        else -> Probe.Nothing
                    }
                }
                Check.SCRIPT -> {
                    val o = Watchers.execute(context, c.script, "{}")
                    when {
                        !o.ok -> Probe.Found("The check script failed, so check by hand and fix it if you schedule it again:\n${o.raw.take(800)}")
                        o.fire -> Probe.Found(o.message)
                        else -> Probe.Nothing
                    }
                }
                else -> Probe.Found("")
            }
        }
    }

    fun canSeeTranscripts(context: Context): Boolean {
        val apps = App.graph(context).settings.state.value.notifApps.map { it.lowercase() }
        return apps.any { a -> transcriptApps.any { it in a } }
    }

    private class Agent(private val context: Context) : WakeAgent {
        override suspend fun run(title: String, prompt: String): String = run(title, prompt, "")
        override suspend fun run(title: String, prompt: String, key: String): String {
            ExactAlarms.holdProcess(context)
            val g = App.graph(context)
            // No AI to run it with: fail, so the engine keeps the wake and asks again later instead of dropping it with a notice.
            check(g.runtime.canRunBackground()) { "no AI available" }
            return g.runtime.runBackground(title, prompt, silentIf = com.past9.phoneaos.agent.SilentMarker::isSilent, notifyKind = "wake", notifyKey = key.ifBlank { null })
        }
    }
    private class Notifier(private val context: Context) : WakeNotifier {
        override fun tell(title: String, body: String) = tell(title, body, "")
        override fun tell(title: String, body: String, key: String) {
            val g = App.graph(context)
            val cardKey = key.ifBlank { "wake:${title.trim().lowercase()}:${System.currentTimeMillis()}" }
            val shown = com.past9.phoneaos.notify.CardText.template(context, "wake", cardKey, body.ifBlank { title })
            kotlinx.coroutines.runBlocking {
                runCatching {
                    com.past9.phoneaos.notify.NotificationGate.publish(context,
                        com.past9.phoneaos.notify.CardSpec(
                            key = cardKey,
                            type = "wake", title = title, text = shown,
                            category = com.past9.phoneaos.notify.CardCategory.REMINDERS,
                            channelId = com.past9.phoneaos.system.AndroidPhone.CH_MESSAGES,
                            urgency = com.past9.phoneaos.notify.Urgency.WAKE,
                            actions = listOf(com.past9.phoneaos.notify.CardAction("seen", context.getString(com.past9.phoneaos.R.string.action_seen), "seen", primary = true)),
                        ))
                }
            }
            // Spoken marks are opt-in and stay silent during quiet hours; each mark is told once, so it is said once.
            if (g.settings.speakCountdown() && !quiet(context).isQuiet(ZonedDateTime.now()))
                g.speakSystem(if (body.isBlank()) title else "$title. $body")
        }
    }
    private class Alarm(private val context: Context) : WakeAlarm {
        override fun arm(at: Long?) {
            if (at == null) ExactAlarms.cancel(context, ExactAlarms.ACTION_WAKE, 0) else ExactAlarms.set(context, ExactAlarms.ACTION_WAKE, 0, at)
        }
    }

    fun engine(context: Context) = WakeEngine(Store(context), Probes(context), Agent(context), Notifier(context), Alarm(context),
        prep = { App.graph(context).settings.prepMinutes() }, travel = { App.graph(context).settings.travelMinutes() }) { state(context) }

    /**
     * One calendar sync for the alarm and the re-arm path: the marks use prep/travel from settings, with a
     * per-event extra when the user set one for that event.
     */
    private suspend fun sync(context: Context, e: WakeEngine) {
        val now = System.currentTimeMillis()
        val events = Calendar.events(context, now)
        val s = App.graph(context).settings
        val perEvent = events.mapNotNull { event ->
            val prep = s.extra("prep_min:${event.id}")?.toIntOrNull()
            val travel = s.extra("travel_min:${event.id}")?.toIntOrNull()
            if (prep == null && travel == null) null
            else event.id to ((prep ?: s.prepMinutes()).coerceAtLeast(0) to (travel ?: s.travelMinutes()).coerceAtLeast(0))
        }.toMap()
        e.syncCalendar(events, now, afterMeeting(context), perEvent = perEvent)
        // Server meeting mirroring runs on its own 7-day horizon from CalendarChangedWorker and App foreground.
    }

    /** The alarm went off. */
    suspend fun fire(context: Context) = lock.withLock {
        val e = engine(context)
        runCatching { sync(context, e) }
        val report = e.fire(ZonedDateTime.now())
        // The mark that just fired is now in `done`; sync once more so the late notice it unlocks is armed in the
        // same window, instead of waiting for the next calendar change (or never being scheduled at all).
        runCatching { sync(context, e) }
        report.copy(nextAt = e.rearm(ZonedDateTime.now()))
    }

    /** Something changed (a wake added, the calendar changed, a reboot): plan again, no AI. */
    suspend fun rearm(context: Context) = lock.withLock {
        val e = engine(context)
        runCatching { sync(context, e) }
        e.rearm(ZonedDateTime.now())
        Calendar.watch(context)
        // A quiet-hours save that was interrupted after its write but before this point is drained here: the marker
        // only clears once the rearm path has actually completed.
        App.graph(context).settings.setExtra("quiet_hours_rearm_pending", null)
    }

    fun afterMeeting(context: Context) = App.graph(context).settings.extra("after_meeting") != "off"
}

/** Reads the phone's own calendar (Google, Outlook, Samsung: whatever syncs to it). No AI, no network. */
object Calendar {
    sealed interface ReadResult {
        data class Events(val events: List<EventInfo>, val truncated: Boolean) : ReadResult
        data object NoPermission : ReadResult
        data object ProviderFailed : ReadResult
    }

    fun allowed(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private val online = listOf("meet.google.com", "zoom.us", "teams.microsoft.com", "teams.live.com", "webex.com", "whereby.com", "gotomeeting", "fathom.video")

    /**
     * Bounded read for the agent's native calendar tool. Unlike the fixed wake window, [from] and [to] are chosen by
     * the caller, all-day entries are included, and permission denial, a provider failure and an empty result are
     * distinct so the model never mistakes a failure for a free agenda. Read-only: never writes.
     */
    fun read(
        context: Context,
        from: Long,
        to: Long,
        limit: Int = 50,
        zone: ZoneId = ZoneId.systemDefault(),
        withAttendees: Boolean = false,
    ): ReadResult {
        if (!allowed(context)) return ReadResult.NoPermission
        // CalendarContract indexes instances by the instant they touch, and all-day entries sit on UTC midnights;
        // padding the provider window by two days and then filtering by real local overlap keeps DST and all-day
        // edges exact without missing a subscribed holiday.
        val pad = 2 * 86_400_000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, from - pad)
            android.content.ContentUris.appendId(it, to + pad)
        }.build()
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS)
        val matches = mutableListOf<EventInfo>()
        try {
            val cursor = context.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN) ?: return ReadResult.ProviderFailed
            cursor.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(8) == CalendarContract.Events.STATUS_CANCELED) continue
                    val id = c.getLong(0)
                    val begin = c.getLong(2)
                    val end = c.getLong(3)
                    val allDay = c.getInt(4) == 1
                    if (!overlaps(begin, end, allDay, from, to, zone)) continue
                    val text = (c.getString(5).orEmpty() + " " + c.getString(6).orEmpty()).lowercase()
                    matches += EventInfo(
                        id = id,
                        title = c.getString(1).orEmpty(),
                        begin = begin,
                        end = end,
                        allDay = allDay,
                        attendees = if (withAttendees) attendees(context, id) else 1,
                        online = online.any { it in text },
                        declined = c.getInt(7) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                    )
                    // One extra match is enough to know whether more remain; stop before reading the whole calendar.
                    if (matches.size > limit) break
                }
            }
        } catch (e: SecurityException) {
            return ReadResult.NoPermission
        } catch (e: Exception) {
            return ReadResult.ProviderFailed
        }
        val sorted = matches.sortedWith(
            compareBy<EventInfo>(
                { if (it.allDay) utcDate(it.begin).atStartOfDay(zone).toInstant().toEpochMilli() else it.begin },
                { it.title },
                { it.id },
            ),
        )
        val truncated = sorted.size > limit
        return ReadResult.Events(if (truncated) sorted.take(limit) else sorted, truncated)
    }

    private fun utcDate(millis: Long): LocalDate =
        Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

    private fun overlaps(begin: Long, end: Long, allDay: Boolean, from: Long, to: Long, zone: ZoneId): Boolean {
        if (allDay) {
            val startDate = utcDate(begin)
            val endDate = utcDate(end).takeIf { it.isAfter(startDate) } ?: startDate.plusDays(1)
            val start = startDate.atStartOfDay(zone).toInstant().toEpochMilli()
            val endEx = endDate.atStartOfDay(zone).toInstant().toEpochMilli()
            return start < to && endEx > from
        }
        // A zero-length reminder still occupies its instant when that instant is inside the window.
        return if (end > begin) begin < to && end > from else begin in from until to
    }

    fun events(context: Context, now: Long = System.currentTimeMillis(), horizonMs: Long = WakePlan.HORIZON): List<EventInfo> =
        eventsOrNull(context, now, horizonMs) ?: emptyList()

    /** Like [events], but null when the phone's calendar provider refused the query: a failure must not read as an empty day. */
    fun eventsOrNull(context: Context, now: Long = System.currentTimeMillis(), horizonMs: Long = WakePlan.HORIZON): List<EventInfo>? {
        if (!allowed(context)) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, now - 5 * 3_600_000L); android.content.ContentUris.appendId(it, now + horizonMs)
        }.build()
        val cols = arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS)
        val out = mutableListOf<EventInfo>()
        return try {
            val cursor = context.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN) ?: return null
            cursor.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(8) == CalendarContract.Events.STATUS_CANCELED) continue
                    val id = c.getLong(0)
                    val text = (c.getString(5).orEmpty() + " " + c.getString(6).orEmpty()).lowercase()
                    out += EventInfo(id, c.getString(1).orEmpty(), c.getLong(2), c.getLong(3), c.getInt(4) == 1, attendees(context, id),
                        online.any { it in text }, c.getInt(7) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED, c.getString(5).orEmpty())
                }
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    private fun attendees(context: Context, eventId: Long): Int = runCatching {
        context.contentResolver.query(CalendarContract.Attendees.CONTENT_URI, arrayOf(CalendarContract.Attendees._ID),
            "${CalendarContract.Attendees.EVENT_ID} = ?", arrayOf(eventId.toString()), null)?.use { it.count } ?: 0
    }.getOrDefault(0)

    /**
     * Re-plan when the calendar changes, without polling: a content-uri trigger, so Android starts the worker only
     * when an event is added, moved or cancelled. It re-registers itself each time.
     */
    fun watch(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        if (!allowed(context)) return
        WorkManager.getInstance(context).enqueueUniqueWork("calendar-changed", policy,
            OneTimeWorkRequestBuilder<CalendarChangedWorker>().setConstraints(Constraints.Builder()
                .addContentUriTrigger(CalendarContract.Events.CONTENT_URI, true)
                .setTriggerContentUpdateDelay(java.time.Duration.ofSeconds(20)).setTriggerContentMaxDelay(java.time.Duration.ofMinutes(2)).build()).build())
    }
}

class CalendarChangedWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Wakes.rearm(applicationContext)
        // This job is still running, so rearm's own watch() (KEEP) skipped: queue the next look behind it.
        Calendar.watch(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        runCatching { com.past9.phoneaos.server.MeetingCalendarHook.sync(applicationContext) }
        return Result.success()
    }
}
