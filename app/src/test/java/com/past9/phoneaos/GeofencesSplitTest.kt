package com.past9.phoneaos

import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.places.Geofences
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A fence registered before is re-added quietly; only a fence this phone has never registered gets Play services'
 * initial ENTER. Without the split a resync while inside a place reported a false arrival.
 */
class GeofencesSplitTest {
    private fun plan(id: Long, event: String = "enter") =
        Geofences.FencePlan(PlaceRow(id = id, name = "Place $id", lat = 38.7, lng = -9.1, createdAt = 1), event, emptyList())

    private fun id(id: Long, event: String = "enter") = GeofencePlan.fenceId(id, event)

    @Test
    fun knownFencesAreSeparatedFromFreshOnes() {
        val split = Geofences.splitFences(listOf(plan(1), plan(2), plan(3)), setOf(id(1), id(2)))
        assertEquals(listOf(3L), split.fresh.map { it.place.id })
        assertEquals(listOf(1L, 2L), split.known.map { it.place.id })
    }

    @Test
    fun enterAndExitAreSeparateFences() {
        val split = Geofences.splitFences(listOf(plan(1, "enter"), plan(1, "exit")), setOf(id(1, "enter")))
        assertEquals(listOf("exit"), split.fresh.map { it.event })
        assertEquals(listOf("enter"), split.known.map { it.event })
    }

    @Test
    fun anIdForAPlaceNoLongerPlannedDoesNotHideAnything() {
        val split = Geofences.splitFences(listOf(plan(1)), setOf(id(9)))
        assertEquals(listOf(1L), split.fresh.map { it.place.id })
        assertEquals(emptyList<Geofences.FencePlan>(), split.known)
    }

    @Test
    fun noPlansSplitsIntoNothing() {
        val split = Geofences.splitFences(emptyList(), setOf(id(1)))
        assertEquals(0, split.fresh.size)
        assertEquals(0, split.known.size)
    }
}
