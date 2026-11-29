package com.past9.phoneaos.places

import android.content.Context
import androidx.room.withTransaction
import com.past9.phoneaos.App
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow

/** One place being added or edited. Saved as a whole, so the id decides between insert and update. */
data class PlaceDraft(
    val id: Long? = null,
    val name: String,
    val lat: Double,
    val lng: Double,
    val radiusM: Int = GeofencePlan.DEFAULT_RADIUS_M,
    val kind: String = "custom",
    val address: String = "",
) {
    companion object {
        fun of(row: PlaceRow) = PlaceDraft(row.id, row.name, row.lat, row.lng, row.radiusM, row.kind, row.address)
    }
}

/** One trigger being added or edited; [id] null means a new one. */
data class TriggerDraft(
    val id: Long? = null,
    val placeId: Long,
    val event: String = "enter",
    val action: String = "remind",
    val text: String = "",
    val enabled: Boolean = true,
    val cooldownMin: Int = GeofencePlan.DEFAULT_COOLDOWN_MIN,
) {
    companion object {
        fun of(row: GeofenceTriggerRow) = TriggerDraft(row.id, row.placeId, row.event, row.action, row.text, row.enabled, row.cooldownMin)
    }
}

sealed interface PlaceSaveResult {
    /** The row is stored; [fenceSync] says separately whether its reminder is registered. */
    data class Saved(val row: PlaceRow, val fenceSync: Geofences.SyncResult) : PlaceSaveResult
    data class Invalid(val code: String) : PlaceSaveResult
    data class CapReached(val limit: Int) : PlaceSaveResult
    data object Failed : PlaceSaveResult
}

sealed interface TriggerSaveResult {
    data class Saved(val row: GeofenceTriggerRow, val fenceSync: Geofences.SyncResult) : TriggerSaveResult
    data class Invalid(val code: String) : TriggerSaveResult
    data class CapReached(val limit: Int) : TriggerSaveResult
    data object Failed : TriggerSaveResult
}

/** Exactly what an undo puts back: the place and every trigger it owned. */
data class PlaceSnapshot(val place: PlaceRow, val triggers: List<GeofenceTriggerRow>)

data class RestoreResult(val restored: Boolean, val fenceSync: Geofences.SyncResult?)

/** The triggers a simulation may fire, so the confirmation can name the exact effects. */
data class SimulationPlan(val place: PlaceRow, val event: String, val triggers: List<GeofenceTriggerRow>) {
    val actions get() = triggers.map { it.action }.distinct()
}

/**
 * Every Place write: caps are checked at write time against the rows other than the one being edited, each change is
 * one transaction, and the fence sync is a separate typed answer so a saved place is never called a registered one.
 */
class PlaceStore(private val context: Context, private val db: AppDb = App.graph(context).db) {

    suspend fun save(draft: PlaceDraft): PlaceSaveResult {
        val dao = db.places()
        val existing = draft.id?.let { dao.place(it) }
        val others = runCatching { dao.places().count { it.id != draft.id } }.getOrDefault(0)
        if (existing == null && others >= GeofencePlan.MAX_PLACES) return PlaceSaveResult.CapReached(GeofencePlan.MAX_PLACES)
        val error = GeofencePlan.validationError(draft.name, draft.lat, draft.lng, draft.radiusM, others, 0, draft.address, editing = existing != null)
        if (error != null) return PlaceSaveResult.Invalid(error)
        return try {
            val row = PlaceRow(
                id = existing?.id ?: 0L,
                name = draft.name.trim(),
                lat = draft.lat,
                lng = draft.lng,
                radiusM = GeofencePlan.clampRadius(draft.radiusM),
                kind = draft.kind.takeIf { it in GeofencePlan.KINDS } ?: "custom",
                address = cappedAddress(draft.address),
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            )
            val id = db.withTransaction {
                if (existing == null) dao.insert(row) else { dao.update(row); row.id }
            }
            PlaceSaveResult.Saved(row.copy(id = id), Geofences.syncNowResult(context))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            PlaceSaveResult.Failed
        }
    }

    /** Delete the place and its triggers in one transaction, and return the snapshot an undo must put back. */
    suspend fun delete(place: PlaceRow): PlaceSnapshot? = try {
        val dao = db.places()
        val triggers = dao.triggersFor(place.id)
        db.withTransaction {
            dao.deleteTriggersFor(place.id)
            dao.delete(place.id)
        }
        PlaceSnapshot(place, triggers).also { Geofences.syncNowResult(context) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Put a place and its triggers back only while every id is free: newer work is never overwritten. */
    suspend fun restore(snapshot: PlaceSnapshot): RestoreResult {
        val dao = db.places()
        if (dao.place(snapshot.place.id) != null) return RestoreResult(false, null)
        if (snapshot.triggers.any { dao.trigger(it.id) != null }) return RestoreResult(false, null)
        return try {
            db.withTransaction {
                dao.insert(snapshot.place)
                snapshot.triggers.forEach { dao.insertTrigger(it) }
            }
            RestoreResult(true, Geofences.syncNowResult(context))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            RestoreResult(false, null)
        }
    }

    suspend fun saveTrigger(draft: TriggerDraft): TriggerSaveResult {
        val dao = db.places()
        if (dao.place(draft.placeId) == null) return TriggerSaveResult.Invalid("No such place.")
        val existing = draft.id?.let { dao.trigger(it) }
        val others = dao.triggers().count { it.id != draft.id }
        if (existing == null && others >= GeofencePlan.MAX_TRIGGERS) return TriggerSaveResult.CapReached(GeofencePlan.MAX_TRIGGERS)
        val error = GeofencePlan.triggerError(draft.event, draft.action, draft.text, draft.cooldownMin, others, editing = existing != null)
        if (error != null) return TriggerSaveResult.Invalid(error)
        return try {
            val row = GeofenceTriggerRow(
                id = existing?.id ?: 0L,
                placeId = draft.placeId,
                event = draft.event,
                action = draft.action,
                text = draft.text.trim(),
                enabled = draft.enabled,
                cooldownMin = GeofencePlan.clampCooldown(draft.cooldownMin),
                lastFiredAt = existing?.lastFiredAt ?: 0L,
                lastTaskDay = existing?.lastTaskDay.orEmpty(),
                taskId = existing?.taskId,
            )
            val id = db.withTransaction {
                if (existing == null) dao.insertTrigger(row) else { dao.updateTrigger(row); row.id }
            }
            TriggerSaveResult.Saved(row.copy(id = id), Geofences.syncNowResult(context))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            TriggerSaveResult.Failed
        }
    }

    suspend fun deleteTrigger(trigger: GeofenceTriggerRow): Geofences.SyncResult = try {
        db.places().deleteTrigger(trigger.id)
        Geofences.syncNowResult(context)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Geofences.SyncResult.Failed
    }

    suspend fun toggleTrigger(trigger: GeofenceTriggerRow, enabled: Boolean): Geofences.SyncResult = try {
        db.places().updateTrigger(trigger.copy(enabled = enabled))
        Geofences.syncNowResult(context)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Geofences.SyncResult.Failed
    }

    /** Put one deleted trigger back while its id is free; the fences are resynced after it. */
    suspend fun restoreTrigger(trigger: GeofenceTriggerRow): RestoreResult {
        val dao = db.places()
        if (dao.trigger(trigger.id) != null || dao.place(trigger.placeId) == null) return RestoreResult(false, null)
        return try {
            dao.insertTrigger(trigger)
            RestoreResult(true, Geofences.syncNowResult(context))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            RestoreResult(false, null)
        }
    }

    /** What a simulation of this event would fire, so the confirmation names the exact count and actions. */
    suspend fun simulation(placeId: Long, event: String): SimulationPlan? {
        val place = db.places().place(placeId) ?: return null
        val triggers = db.places().triggersFor(placeId).filter { it.enabled && it.event == event }
        return SimulationPlan(place, event, triggers)
    }

    /** Runs the delivered engine only after the confirmation; returns what it fired. */
    suspend fun simulate(placeId: Long, event: String): Boolean = Geofences.handle(context, placeId, event)

    companion object {
        /** A geocoded address never exceeds the stored bound; the editor shows the shortened text. */
        fun cappedAddress(address: String): String = address.trim().take(GeofencePlan.MAX_ADDRESS)
    }
}
