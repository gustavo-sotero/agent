package com.past9.phoneaos.places

import android.content.Context
import com.past9.phoneaos.App
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow

/**
 * The undo of deleting a place. Deleting is reversible only while the ids are still free: a place or trigger
 * re-created on one of them is newer work, and the restore is refused instead of overwriting it.
 */
object PlaceRestore {
    /** Puts the exact place and its triggers back, then resyncs the geofences. False when an id is taken. */
    suspend fun restore(ctx: Context, place: PlaceRow, triggers: List<GeofenceTriggerRow>): Boolean {
        val db = App.graph(ctx).db.places()
        if (db.place(place.id) != null) return false
        if (triggers.any { db.trigger(it.id) != null }) return false
        db.insert(place)
        triggers.forEach { db.insertTrigger(it) }
        Geofences.syncNow(ctx)
        return true
    }
}
