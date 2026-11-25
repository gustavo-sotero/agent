package com.past9.phoneaos.places

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.past9.phoneaos.agent.Crashes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Play services' transition broadcast: one event per fence, handed to the suspend handler. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = runCatching { GeofencingEvent.fromIntent(intent) }.getOrNull() ?: return
        if (event.hasError()) return
        val transition = when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> "enter"
            Geofence.GEOFENCE_TRANSITION_EXIT -> "exit"
            else -> return
        }
        val ids = event.triggeringGeofences?.mapNotNull { GeofencePlan.parseFenceId(it.requestId) } ?: return
        if (ids.isEmpty()) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                for ((placeId, fenceEvent) in ids) {
                    if (fenceEvent != transition) continue
                    Geofences.handle(context, placeId, transition)
                }
            } catch (t: Throwable) {
                Crashes.record(context, "geofence $transition: ${t.message}", t)
            } finally {
                pending.finish()
            }
        }
    }
}

/** Done and Later on a place notification; both are idempotent. */
class PlaceActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val id = intent.getLongExtra("id", -1L)
        if (id <= 0) return
        val nid = intent.getIntExtra("nid", 0)
        if (nid != 0) NotificationManagerCompat.from(context).cancel(nid)
        when (action) {
            DONE -> Geofences.done(context, id)
            LATER -> Geofences.later(context, id)
            else -> return
        }
    }

    companion object {
        const val DONE = "com.past9.phoneaos.place.DONE"
        const val LATER = "com.past9.phoneaos.place.LATER"
    }
}
