package com.past9.phoneaos.places

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.tasks.await
import com.past9.phoneaos.App
import com.past9.phoneaos.R
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.system.Channels
import com.past9.phoneaos.system.ExactAlarms
import com.past9.phoneaos.system.Identity
import com.past9.phoneaos.triggers.Check
import com.past9.phoneaos.triggers.Wake
import com.past9.phoneaos.triggers.Wakes
import java.time.LocalDate
import java.time.ZoneId

/** Geofenced reminders: one fence per (place, event) in Play services, and the handling behind it. */
object Geofences {
    const val BASE_ID = 500_000
    private const val LATER_MIN = 60

    fun availableFrom(connectionResult: Int): Boolean = connectionResult == ConnectionResult.SUCCESS

    /** The only Google Play services call in the module. */
    fun available(context: Context): Boolean =
        availableFrom(GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context))

    /** Geofences need Play services plus location, including "all the time" where the OS asks for it. */
    fun canEnable(context: Context): Boolean {
        if (!available(context)) return false
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED) return false
        if (!com.past9.phoneaos.tools.PhoneLocation.hasBackground(context)) return false
        return true
    }

    fun notificationId(triggerId: Long): Int = BASE_ID + triggerId.toInt()

    /** A fence per (place, event), with only that event as its transition (B20). */
    data class FencePlan(val place: PlaceRow, val event: String, val triggers: List<GeofenceTriggerRow>)

    fun planFences(places: List<PlaceRow>, triggers: List<GeofenceTriggerRow>): List<FencePlan> {
        // The place cap is enforced here too, so a database written around the tool's check still
        // cannot push Play services past its per-app fence limit.
        val known = places.take(GeofencePlan.MAX_PLACES).map { it.id }.toSet()
        val enabled = triggers.filter { it.enabled && it.placeId in known }
        return enabled
            .groupBy { it.placeId to it.event }
            .mapNotNull { (key, rows) ->
                val place = places.firstOrNull { it.id == key.first } ?: return@mapNotNull null
                FencePlan(place, key.second, rows)
            }
            .take(GeofencePlan.MAX_TRIGGERS)
    }

    fun transitions(event: String): Int =
        if (event == "exit") Geofence.GEOFENCE_TRANSITION_EXIT else Geofence.GEOFENCE_TRANSITION_ENTER

    internal data class FenceSplit(val fresh: List<FencePlan>, val known: List<FencePlan>)

    /**
     * Fences this phone has never registered are "fresh" and get Play services' initial ENTER, which is how the
     * first registration reports a device already inside the place. A fence registered before is "known": adding
     * it again with an initial trigger would report an arrival that did not happen.
     */
    internal fun splitFences(plans: List<FencePlan>, registered: Set<String>): FenceSplit {
        val (known, fresh) = plans.partition { GeofencePlan.fenceId(it.place.id, it.event) in registered }
        return FenceSplit(fresh, known)
    }

    private const val PREFS = "places"
    private const val REGISTERED = "fences_registered"
    private const val TAG = "Geofences"

    private fun registered(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(REGISTERED, emptySet()).orEmpty().toSet()

    private fun remember(context: Context, plans: List<FencePlan>) {
        if (plans.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = prefs.getStringSet(REGISTERED, emptySet()).orEmpty().toMutableSet()
        if (next.addAll(plans.map { GeofencePlan.fenceId(it.place.id, it.event) })) {
            prefs.edit().putStringSet(REGISTERED, next).apply()
        }
    }

    /** Ids of places no longer planned are dropped, so re-adding that place later counts as a fresh arrival. */
    private fun forgetStale(context: Context, plans: List<FencePlan>) {
        val live = plans.mapTo(HashSet()) { GeofencePlan.fenceId(it.place.id, it.event) }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(REGISTERED, emptySet()).orEmpty()
        if (!current.all { it in live }) {
            prefs.edit().putStringSet(REGISTERED, current.filterTo(HashSet()) { it in live }).apply()
        }
    }

    private fun fenceOf(plan: FencePlan): Geofence = Geofence.Builder()
        .setRequestId(GeofencePlan.fenceId(plan.place.id, plan.event))
        .setCircularRegion(plan.place.lat, plan.place.lng, GeofencePlan.clampRadius(plan.place.radiusM).toFloat())
        .setExpirationDuration(Geofence.NEVER_EXPIRE)
        .setTransitionTypes(transitions(plan.event))
        .build()

    private fun request(plans: List<FencePlan>, initial: Boolean): GeofencingRequest {
        val builder = GeofencingRequest.Builder()
        if (initial) builder.setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
        return builder.addGeofences(plans.map(::fenceOf)).build()
    }

    /** Registers what Play services will accept, one fence per (place, event); removes every stale fence first. */
    fun sync(context: Context): Int {
        if (!canEnable(context)) return 0
        val g = App.graph(context)
        val plans = kotlinx.coroutines.runBlocking {
            planFences(g.db.places().places(), g.db.places().triggers())
        }
        val client = LocationServices.getGeofencingClient(context)
        val pending = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, GeofenceReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        // All of this receiver's fences go, not only the ids still in the database: a deleted place or a
        // removed trigger would otherwise keep waking the phone with nowhere to go.
        runCatching { client.removeGeofences(pending) }
        if (plans.isEmpty()) {
            forgetStale(context, emptyList())
            return 0
        }
        val split = splitFences(plans, registered(context))
        Log.d(TAG, "fresh=${split.fresh.size} known=${split.known.size}")
        var added = 0
        var failed = false
        // Fresh fences first: each successful request's ids are recorded at once, so a later failure can never
        // leave a registered fence unrecorded and let the next sync treat it as a new arrival.
        if (split.fresh.isNotEmpty()) {
            if (runCatching { client.addGeofences(request(split.fresh, initial = true), pending) }.isSuccess) {
                remember(context, split.fresh)
                added += split.fresh.size
            } else {
                failed = true
            }
        }
        if (!failed && split.known.isNotEmpty()) {
            if (runCatching { client.addGeofences(request(split.known, initial = false), pending) }.isSuccess) {
                remember(context, split.known)
                added += split.known.size
            } else {
                failed = true
            }
        }
        forgetStale(context, plans)
        // A failed registration must not look like a successful one: the caller retries on the next sync.
        return if (failed) added else plans.size
    }

    /** The same sync, off the main thread: UI and tools call this one. */
    suspend fun syncNow(context: Context): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sync(context) }

    /** What a fence sync actually did: no Play services, no all-the-time permission, or a Play services task failure. */
    sealed interface SyncResult {
        data class Registered(val count: Int) : SyncResult
        /** The phone cannot register fences at all; the rows stay and the screen offers the fix. */
        data class Unavailable(val reason: String) : SyncResult
        /** Registration was asked for and failed; the rows stay and the screen offers Retry. */
        data object Failed : SyncResult
    }

    /**
     * The awaited sync: Play services' add/remove tasks must finish before the caller calls it a success. A database
     * write that succeeded and a fence update that did not are two different facts, and the screen says both.
     */
    suspend fun syncNowResult(context: Context): SyncResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (!available(context)) return@withContext SyncResult.Unavailable("play-services")
        if (!canEnable(context)) return@withContext SyncResult.Unavailable("location")
        val g = App.graph(context)
        val plans = planFences(g.db.places().places(), g.db.places().triggers())
        val client = LocationServices.getGeofencingClient(context)
        val pending = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, GeofenceReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        try {
            // Every fence of this receiver goes first: a deleted place must not keep waking the phone.
            client.removeGeofences(pending).await()
            if (plans.isEmpty()) {
                forgetStale(context, emptyList())
                return@withContext SyncResult.Registered(0)
            }
            val split = splitFences(plans, registered(context))
            Log.d(TAG, "fresh=${split.fresh.size} known=${split.known.size}")
            var added = 0
            if (split.fresh.isNotEmpty()) {
                client.addGeofences(request(split.fresh, initial = true), pending).await()
                remember(context, split.fresh)
                added += split.fresh.size
            }
            if (split.known.isNotEmpty()) {
                client.addGeofences(request(split.known, initial = false), pending).await()
                remember(context, split.known)
                added += split.known.size
            }
            forgetStale(context, plans)
            SyncResult.Registered(added)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncResult.Failed
        }
    }

    /** A transition from Play services: validate, stamp the trigger, then act. Idempotent through the stamp. */
    suspend fun handle(context: Context, placeId: Long, event: String, at: Long = System.currentTimeMillis()): Boolean {
        val g = App.graph(context)
        val place = g.db.places().place(placeId) ?: return false
        val triggers = g.db.places().triggersFor(placeId).filter { it.event == event }
        var fired = false
        for (trigger in triggers) {
            val verdict = GeofencePlan.verdict(trigger, now = at, transition = event)
            if (verdict != Verdict.Fire) continue
            val today = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(at), ZoneId.systemDefault()).toString()
            val dayKey = GeofencePlan.dayKey(trigger.id, today)
            if (trigger.action == "task" && trigger.lastTaskDay == dayKey) continue
            // Written before acting, so a repeated broadcast cannot fire twice.
            g.db.places().updateTrigger(trigger.copy(lastFiredAt = at))
            when (trigger.action) {
                "task" -> {
                    // A place task is due when it appears: the spec wants it on today's list, not undated.
                    val id = g.db.tasks().insertTask(
                        TaskRow(
                            title = trigger.text, owner = "user", status = "todo", dueAt = at, reminder = "none",
                            source = "geofence", sourceRef = placeId.toString(), createdAt = at, updatedAt = at,
                        )
                    )
                    g.db.places().updateTrigger(trigger.copy(lastFiredAt = at, taskId = id, lastTaskDay = dayKey))
                }
                "wake" -> runCatching {
                    Wakes.engine(context).schedule(Wake(reason = "place", job = trigger.text, at = at, check = Check()), at)
                }
                else -> notify(context, place, trigger)
            }
            fired = true
        }
        return fired
    }

    fun notify(context: Context, place: PlaceRow, trigger: GeofenceTriggerRow) {
        val nid = notificationId(trigger.id)
        val open = PendingIntent.getActivity(
            context,
            nid,
            Intent(context, com.past9.phoneaos.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        fun action(what: String, code: Int) = PendingIntent.getBroadcast(
            context,
            nid * 4 + code,
            Intent(context, PlaceActionReceiver::class.java).setAction(what).putExtra("id", trigger.id).putExtra("nid", nid),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val g = App.graph(context)
        val notification = NotificationCompat.Builder(context, Channels.places(context))
            .setSmallIcon(Identity.statIcon(context, g.settings.state.value.mascot))
            .setContentTitle(place.name)
            .setContentText(trigger.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(trigger.text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.rt_done), action(PlaceActionReceiver.DONE, 0))
            .addAction(0, context.getString(R.string.svc_reminder_later), action(PlaceActionReceiver.LATER, 1))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(nid, notification) }
    }

    fun done(context: Context, triggerId: Long) {
        NotificationManagerCompat.from(context).cancel(notificationId(triggerId))
    }

    /** Later re-posts in ten minutes through the same alarm branch a stale registration uses. */
    fun later(context: Context, triggerId: Long) {
        NotificationManagerCompat.from(context).cancel(notificationId(triggerId))
        ExactAlarms.set(context, ExactAlarms.ACTION_PLACE, triggerId, System.currentTimeMillis() + LATER_MIN * 60_000L)
    }

    /** The ACTION_PLACE branch: show the notification again after "later". */
    suspend fun repost(context: Context, triggerId: Long) {
        val g = App.graph(context)
        val trigger = g.db.places().trigger(triggerId) ?: return
        val place = g.db.places().place(trigger.placeId) ?: return
        notify(context, place, trigger)
    }
}
