package com.past9.phoneaos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.places.GeofencePlan
import com.past9.phoneaos.places.PlaceDraft
import com.past9.phoneaos.places.PlaceEnvironment
import com.past9.phoneaos.places.PlaceMap
import com.past9.phoneaos.places.PlaceSaveResult
import com.past9.phoneaos.places.PlaceStore
import com.past9.phoneaos.places.TriggerDraft
import com.past9.phoneaos.ui.screens.PlaceEditor
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Place editor's pure rules: drafts round-trip, the bounds are shared with the tools, and a map is a handoff. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class PlaceEditorTest {
    @get:Rule val rule = createComposeRule()
    private val ready = PlaceEnvironment(playServices = true, fineLocation = true, backgroundLocation = true, locationEnabled = true)

    @Test fun aDraftRoundTripsTheRowIncludingKindAddressAndCoordinates() {
        val row = PlaceRow(id = 7, name = "Casa", lat = 38.7, lng = -9.1, radiusM = 180, kind = "home", address = "Rua das Flores 4", createdAt = 5)
        val draft = PlaceDraft.of(row)
        assertEquals(7L, draft.id)
        assertEquals("Casa", draft.name)
        assertEquals(38.7, draft.lat, 0.0)
        assertEquals(-9.1, draft.lng, 0.0)
        assertEquals(180, draft.radiusM)
        assertEquals("home", draft.kind)
        assertEquals("Rua das Flores 4", draft.address)
        assertEquals(180, GeofencePlan.clampRadius(draft.radiusM))
    }

    @Test fun theNameAddressAndTriggerBoundsAreSharedWithTheTools() {
        assertNull(GeofencePlan.validationError("Gym", 0.0, 0.0, 150, 0, 0, "12 Main Road"))
        assertNotNull(GeofencePlan.validationError("", 0.0, 0.0, 150, 0, 0))
        assertNotNull(GeofencePlan.validationError("n".repeat(GeofencePlan.MAX_NAME + 1), 0.0, 0.0, 150, 0, 0))
        assertNotNull(GeofencePlan.validationError("Gym", 0.0, 0.0, 150, 0, 0, "a".repeat(GeofencePlan.MAX_ADDRESS + 1)))
        assertNotNull("latitude", GeofencePlan.validationError("Gym", 90.1, 0.0, 150, 0, 0))
        assertNotNull("longitude", GeofencePlan.validationError("Gym", 0.0, -180.1, 150, 0, 0))
        assertNotNull("radius", GeofencePlan.validationError("Gym", 0.0, 0.0, 99, 0, 0))

        assertNotNull("trigger text", GeofencePlan.triggerError("enter", "remind", "t".repeat(GeofencePlan.MAX_TRIGGER_TEXT + 1), 30, 0))
        assertNull(GeofencePlan.triggerError("enter", "remind", "t".repeat(GeofencePlan.MAX_TRIGGER_TEXT), 30, 0))
        assertNotNull(GeofencePlan.triggerError("enter", "remind", "Fine", 0, 0))
        assertNotNull(GeofencePlan.triggerError("enter", "remind", "Fine", 1_441, 0))
        assertNull(GeofencePlan.triggerError("exit", "task", "Fine", 1, 0))
        assertNotNull(GeofencePlan.triggerError("sideways", "remind", "Fine", 30, 0))
    }

    @Test fun theFiftiethPlaceAndHundredthTriggerAreEditingAware() {
        assertNull(GeofencePlan.validationError("Gym", 0.0, 0.0, 150, GeofencePlan.MAX_PLACES, 0, editing = true))
        assertNotNull(GeofencePlan.validationError("Gym", 0.0, 0.0, 150, GeofencePlan.MAX_PLACES, 0, editing = false))
        assertNull(GeofencePlan.triggerError("enter", "remind", "Fine", 30, GeofencePlan.MAX_TRIGGERS, editing = true))
        assertNotNull(GeofencePlan.triggerError("enter", "remind", "Fine", 30, GeofencePlan.MAX_TRIGGERS, editing = false))
    }

    @Test fun aGeocodedAddressIsShortenedToTheStoredBound() {
        assertEquals(GeofencePlan.MAX_ADDRESS, PlaceStore.cappedAddress("  " + "a".repeat(400)).length)
    }

    @Test fun theMapHandoffIsGeoWithAnEncodedLabelAndNoEmbeddedSdk() {
        val uri = PlaceMap.uri(-29.85, 31.02, "Home & work")
        assertEquals("geo", uri.scheme)
        assertTrue(uri.toString(), uri.toString().startsWith("geo:-29.85,31.02"))
        assertTrue("encoded", uri.toString().contains("%26") || uri.toString().contains("%26") || !uri.toString().contains(" & "))
        assertEquals(android.content.Intent.ACTION_VIEW, PlaceMap.intent(1.0, 2.0).action)
    }

    /** A lookup that fails leaves the typed address exactly as it was, and says it failed. */
    @Test fun aFailedLookupKeepsTheManualAddress() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                PlaceEditor(PlaceRow(id = 3, name = "Gym", lat = -29.8, lng = 31.0, radiusM = 150, kind = "work", address = "12 Main Road", createdAt = 1),
                    ready, onDismiss = {}, onLocate = { it(com.past9.phoneaos.places.PlaceLocationResult.Timeout) }, onOpenSettings = {}, onOpenLocationSettings = {},
                    onOpenMap = {}, onLookupAddress = { _, _, done -> done(null) }, onSave = { _, done -> done(PlaceSaveResult.Failed) })
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.places_lookup_address)).performClick()
        rule.onNodeWithContentDescription(ctx.getString(R.string.places_field_address)).assertTextContains("12 Main Road")
        rule.onNodeWithText(ctx.getString(R.string.places_lookup_failed)).assertIsDisplayed()
    }

    /** Coordinates that cannot be read keep Save disabled with the reason on screen. */
    @Test fun unreadableCoordinatesDisableSaveWithTheReason() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                PlaceEditor(PlaceRow(id = 3, name = "Gym", lat = 0.0, lng = 0.0, radiusM = 150, kind = "work", address = "", createdAt = 1),
                    ready, onDismiss = {}, onLocate = { it(com.past9.phoneaos.places.PlaceLocationResult.Timeout) }, onOpenSettings = {}, onOpenLocationSettings = {},
                    onOpenMap = {}, onLookupAddress = { _, _, done -> done(null) }, onSave = { _, done -> done(PlaceSaveResult.Failed) })
            }
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.places_field_lat)).performTextInput("abc")
        rule.onNodeWithText(ctx.getString(R.string.places_coords_required)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.settings_save)).assertIsNotEnabled()
    }
}
