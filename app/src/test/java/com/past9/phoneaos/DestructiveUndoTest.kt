package com.past9.phoneaos

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import com.past9.phoneaos.data.MemoryRow
import com.past9.phoneaos.data.ProfileStore
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.remote.DataOps
import com.past9.phoneaos.ui.undoCompletion
import com.past9.phoneaos.wakeword.WakeWordStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The undo of a delete puts the captured row back exactly, and only while the place it belongs to is still free:
 * a row someone (or the agent) re-created, edited or renamed in the meantime is newer work and is never overwritten.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DestructiveUndoTest {
    private lateinit var ctx: Application

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun memoryRestorePutsTheExactRowBackAndNeverOverwritesANewerOne() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        val ops = DataOps(ctx, null, this)
        val page = MemoryRow(id = 7, title = "Packing list", body = "passport\ncharger", topics = "travel", pinned = true, source = "user")
        db.memory().insert(page)

        db.memory().delete(page.id)
        assertNull(db.memory().get(page.id))

        assertTrue(ops.restoreMemory(page))
        assertEquals(page, db.memory().get(page.id))

        // A page that is already back is not written twice.
        assertTrue(ops.restoreMemory(page))

        // Somebody else owns that id now: the undo does not touch their row.
        val newer = page.copy(title = "Packing list for the move", body = "boxes", pinned = false)
        db.memory().update(newer)
        assertFalse(ops.restoreMemory(page))
        assertEquals(newer, db.memory().get(page.id))
    }

    @Test
    fun routineRestorePutsTheDeletedRoutineBackAndRefusesADifferentOne() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        val ops = DataOps(ctx, null, this)
        val routine = TriggerRow(id = 5, name = "Morning brief", kind = "daily", spec = "07:00", prompt = "Brief me")
        db.triggers().upsert(routine)

        db.triggers().delete(routine.id)
        assertNull(db.triggers().get(routine.id))

        assertTrue(ops.restoreRoutine(routine))
        assertEquals(routine, db.triggers().get(routine.id))

        // A routine re-created on that id is newer work.
        val newer = routine.copy(prompt = "Brief me and the weather")
        db.triggers().upsert(newer)
        assertFalse(ops.restoreRoutine(routine))
        assertEquals(newer, db.triggers().get(routine.id))
    }

    @Test
    fun profileRestoreKeepsThePlaceAndNeverOverwritesANewerProfile() {
        val store = ProfileStore(ctx)
        store.profiles.value.forEach { if (it.id != "general") store.delete(it.id) }
        val work = store.create("Work")
        store.create("Personal")
        val at = store.profiles.value.indexOfFirst { it.id == work.id }

        store.delete(work.id)
        assertNull(store.find(work.id))

        assertTrue(store.restore(work, at))
        assertEquals(work, store.find(work.id))
        assertEquals(at, store.profiles.value.indexOfFirst { it.id == work.id })

        // A profile already occupying that id is not replaced.
        assertFalse(store.restore(work, 0))
    }

    @Test
    fun placeRestorePutsTheExactPlaceAndTriggersBackAndRefusesTakenIds() = runBlocking(Dispatchers.IO) {
        val db = App.graph(ctx).db
        db.clearAllTables()
        val place = com.past9.phoneaos.data.PlaceRow(id = 9, name = "Office", lat = 51.5, lng = -0.12, radiusM = 200, address = "1 High St", createdAt = 5L)
        val trigger = com.past9.phoneaos.data.GeofenceTriggerRow(id = 21, placeId = 9, event = "enter", action = "remind", text = "Water the plants", cooldownMin = 15)
        db.places().insert(place)
        db.places().insertTrigger(trigger)

        db.places().deleteTriggersFor(place.id)
        db.places().delete(place.id)
        assertNull(db.places().place(place.id))

        assertTrue(com.past9.phoneaos.places.PlaceRestore.restore(ctx, place, listOf(trigger)))
        assertEquals(place, db.places().place(place.id))
        assertEquals(listOf(trigger), db.places().triggersFor(place.id))

        // A different place on that id is newer work: the undo refuses instead of overwriting it.
        val newer = place.copy(name = "Office (new)")
        db.places().update(newer)
        assertFalse(com.past9.phoneaos.places.PlaceRestore.restore(ctx, place, listOf(trigger)))
        assertEquals(newer, db.places().place(place.id))
    }

    @Test
    fun removedOriginComesBackOnlyWhileTheListDoesNotHoldIt() {
        val settings = com.past9.phoneaos.data.SettingsStore(ctx)
        val origin = "https://bank.example.com"
        settings.removeIsolatedOrigin(origin)
        assertFalse(settings.isolatedOrigins().contains(origin))

        assertTrue(settings.restoreIsolatedOrigin(origin))
        assertTrue(settings.isolatedOrigins().contains(origin))

        // Already back (the person re-added it): no duplicate, no change.
        assertFalse(settings.restoreIsolatedOrigin(origin))
        assertEquals(1, settings.isolatedOrigins().count { it.equals(origin, true) })
    }

    @Test
    fun forgottenSpellingsComeBackOnlyWhileNothingWasLearnedSince() {
        val store = WakeWordStore(ctx)
        val spellings = listOf(listOf("hey", "phone"), listOf("hi", "phone"))

        store.setLearned("", emptyList())
        assertTrue(store.restoreLearnedIfEmpty("hey phone", spellings))
        assertEquals(spellings, store.state.value.learnedFor("hey phone"))

        // The engine relearned the phrase while the notice was showing: its newer spellings win.
        val relearned = listOf(listOf("a", "phone"))
        store.setLearned("hey phone", relearned)
        assertFalse(store.restoreLearnedIfEmpty("hey phone", spellings))
        assertEquals(relearned, store.state.value.learnedFor("hey phone"))

        // Nothing to restore is not a restore.
        store.setLearned("", emptyList())
        assertFalse(store.restoreLearnedIfEmpty("hey phone", emptyList()))
    }

    /**
     * Completing a task offers Undo only for the exact row that completion wrote: the previous status comes back, but
     * any newer edit (another field, another status, another timestamp) makes the undo a no-op instead of overwriting it.
     */
    @Test
    fun completionUndoRejectsConcurrentEdit() {
        val before = TaskRow(id = 8, title = "Send the form", status = "doing", dueAt = 1_000L, createdAt = 5L, updatedAt = 5L)
        val mutated = before.copy(status = "done", updatedAt = 10L)

        assertEquals(before, undoCompletion(before, mutated, mutated))
        assertEquals("doing", undoCompletion(before, mutated, mutated)?.status)

        // Somebody (or the agent) touched the row after the completion: the undo must not put the old row back.
        assertNull(undoCompletion(before, mutated, mutated.copy(title = "Send the form today")))
        assertNull(undoCompletion(before, mutated, mutated.copy(dueAt = 2_000L)))
        assertNull(undoCompletion(before, mutated, mutated.copy(status = "blocked")))
        assertNull(undoCompletion(before, mutated, mutated.copy(updatedAt = 11L)))
        assertNull(undoCompletion(before, mutated, before))
        assertNull(undoCompletion(before, mutated, null))
    }
}
