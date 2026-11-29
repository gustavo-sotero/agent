package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.places.PlaceDraft
import com.past9.phoneaos.places.PlaceMap
import com.past9.phoneaos.places.PlaceSaveResult
import com.past9.phoneaos.places.PlaceStore
import com.past9.phoneaos.places.TriggerDraft
import com.past9.phoneaos.places.TriggerSaveResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Place and trigger writes: the row round-trips, the 50th place and 100th trigger stay editable, caps are refused
 * visibly, deletion is snapshot-safe, and a save whose fence sync failed is still a saved place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaceStoreTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun db() = AppDb.inMemory(ctx)
    private fun store(db: AppDb) = PlaceStore(ctx, db)
    private fun place(id: Long = 0, name: String = "Gym", lat: Double = -29.8, lng: Double = 31.0, radius: Int = 200, kind: String = "work", address: String = "12 Main Road", created: Long = 1_000L) =
        PlaceRow(id = id, name = name, lat = lat, lng = lng, radiusM = radius, kind = kind, address = address, createdAt = created)

    @Test fun editingAPlaceKeepsItsIdAddressKindAndCoordinates() = runBlocking {
        val db = db()
        val id = db.places().insert(place())
        val row = db.places().place(id)!!
        val result = store(db).save(PlaceDraft.of(row).copy(name = "Gym and pool", radiusM = 280))
        assertTrue(result is PlaceSaveResult.Saved)
        val saved = db.places().place(id)!!
        assertEquals(id, saved.id)
        assertEquals("Gym and pool", saved.name)
        assertEquals(280, saved.radiusM)
        assertEquals("an address the user kept is not overwritten", "12 Main Road", saved.address)
        assertEquals("work", saved.kind)
        assertEquals(-29.8, saved.lat, 0.0)
        assertEquals(31.0, saved.lng, 0.0)
    }

    @Test fun addingTheFiftyFirstPlaceIsRefusedWhileEditingTheFiftiethStillSaves() = runBlocking {
        val db = db()
        repeat(50) { i -> db.places().insert(place(name = "Place $i")) }
        val fifty = db.places().places().last()
        assertEquals(PlaceSaveResult.CapReached(GeofencePlan.MAX_PLACES), store(db).save(PlaceDraft(null, "One too many", 0.0, 0.0)))
        val edit = store(db).save(PlaceDraft.of(fifty).copy(name = "Renamed at the cap"))
        assertTrue("the 50th place stays editable", edit is PlaceSaveResult.Saved)
        assertEquals("Renamed at the cap", db.places().place(fifty.id)!!.name)
        assertEquals(50, db.places().places().size)
    }

    @Test fun theHundredthTriggerStaysEditableAndTheHundredAndFirstIsRefused() = runBlocking {
        val db = db()
        val placeId = db.places().insert(place())
        repeat(100) { i -> db.places().insertTrigger(GeofenceTriggerRow(placeId = placeId, event = "enter", action = "remind", text = "Trigger $i")) }
        val hundredth = db.places().triggersFor(placeId).last()
        assertEquals(TriggerSaveResult.CapReached(GeofencePlan.MAX_TRIGGERS), store(db).saveTrigger(TriggerDraft(placeId = placeId, text = "One too many")))
        val edit = store(db).saveTrigger(TriggerDraft.of(hundredth).copy(text = "Edited at the cap"))
        assertTrue(edit is TriggerSaveResult.Saved)
        assertEquals("Edited at the cap", db.places().trigger(hundredth.id)!!.text)
    }

    @Test fun aTriggerOverItsTextOrCooldownBoundIsRefusedByTheStoreToo() = runBlocking {
        val db = db()
        val placeId = db.places().insert(place())
        val tooLong = store(db).saveTrigger(TriggerDraft(placeId = placeId, text = "t".repeat(GeofencePlan.MAX_TRIGGER_TEXT + 1)))
        assertTrue(tooLong is TriggerSaveResult.Invalid)
        assertEquals(0, db.places().triggers().size)
        val badCooldown = store(db).saveTrigger(TriggerDraft(placeId = placeId, text = "Fine", cooldownMin = 0))
        assertTrue(badCooldown is TriggerSaveResult.Invalid)
    }

    @Test fun deletingAPlaceSnapshotsItsTriggersAndRestoreIsConflictSafe() = runBlocking {
        val db = db()
        val store = store(db)
        val placeId = db.places().insert(place())
        db.places().insertTrigger(GeofenceTriggerRow(placeId = placeId, event = "enter", text = "Arrive"))
        db.places().insertTrigger(GeofenceTriggerRow(placeId = placeId, event = "exit", text = "Leave"))
        val snapshot = store.delete(db.places().place(placeId)!!)!!
        assertEquals(2, snapshot.triggers.size)
        assertNull(db.places().place(placeId))
        assertEquals(0, db.places().triggers().size)

        // A newer place takes the id before the undo: the undo is refused, not silently overwritten.
        db.places().insert(place(id = placeId, name = "Newer place"))
        assertFalse(store.restore(snapshot).restored)
        assertEquals("Newer place", db.places().place(placeId)!!.name)

        // With the id free again, the exact place and both triggers come back.
        db.places().delete(placeId)
        assertTrue(store.restore(snapshot).restored)
        assertEquals(2, db.places().triggersFor(placeId).size)
    }

    @Test fun aSavedPlaceWhoseFenceSyncIsUnavailableIsStillSavedAndSaysSo() = runBlocking {
        val db = db()
        val result = store(db).save(PlaceDraft(null, "Home", -29.8, 31.0))
        assertTrue(result is PlaceSaveResult.Saved)
        val saved = result as PlaceSaveResult.Saved
        assertTrue("the row is stored", db.places().place(saved.row.id) != null)
        assertTrue("and the fence answer is its own fact: ${saved.fenceSync}", saved.fenceSync is com.past9.phoneaos.places.Geofences.SyncResult.Unavailable)
    }

    @Test fun aGeocodedAddressIsCappedAtTheStoredBound() {
        assertEquals(GeofencePlan.MAX_ADDRESS, PlaceStore.cappedAddress("x".repeat(GeofencePlan.MAX_ADDRESS + 40)).length)
        assertEquals("12 Main Road", PlaceStore.cappedAddress("  12 Main Road  "))
    }

    @Test fun theMapHandoffIsAnEncodedGeoUri() {
        val uri = PlaceMap.uri(-29.85, 31.02, "Gym & pool")
        assertEquals("geo", uri.scheme)
        assertTrue(uri.toString().contains("q=-29.85,31.02"))
        assertTrue("the label is encoded", uri.toString().contains("Gym%20%26%20pool") || uri.toString().contains("Gym%20&%20pool"))
        assertEquals(android.content.Intent.ACTION_VIEW, PlaceMap.intent(-29.85, 31.02).action)
    }
}
