package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.places.PlaceEnvironment
import com.past9.phoneaos.places.PlaceLocationResult
import com.past9.phoneaos.places.PlaceSaveResult
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.PlaceActions
import com.past9.phoneaos.ui.screens.PlaceEditor
import com.past9.phoneaos.ui.screens.PlacesScreen
import com.past9.phoneaos.ui.screens.TriggerEditor
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class PlacesScreenTest {
    @get:Rule val rule = createComposeRule()

    private val ready = PlaceEnvironment(playServices = true, fineLocation = true, backgroundLocation = true, locationEnabled = true)
    private val noFix: ((PlaceLocationResult) -> Unit) -> Unit = { it(PlaceLocationResult.Timeout) }

    @Test fun withoutBackgroundLocationTheScreenExplains() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                PlacesScreen(
                    places = emptyList(),
                    triggers = emptyList(),
                    environment = ready.copy(backgroundLocation = false),
                    actions = PlaceActions(),
                )
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.places_no_background)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.places_open_settings)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.places_empty)).assertIsDisplayed()
    }

    @Test fun withoutPlayServicesSaysSo() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                PlacesScreen(places = emptyList(), triggers = emptyList(), environment = ready.copy(playServices = false), actions = PlaceActions())
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.places_no_play)).assertIsDisplayed()
    }

    @Test fun whileTheTriggersAreStillBeingReadTheCardDoesNotSayThereAreNone() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                PlacesScreen(
                    places = listOf(com.past9.phoneaos.data.PlaceRow(id = 1, name = "Home", lat = 0.0, lng = 0.0, radiusM = 200, kind = "home", address = "", createdAt = 0L)),
                    triggers = emptyList(),
                    environment = ready,
                    actions = PlaceActions(),
                    triggersLoading = true,
                )
            }
        }
        // C.11: an empty list here is a read that has not come back, not a fact about the place.
        assertEquals(0, rule.onAllNodesWithText(ctx.getString(R.string.places_no_triggers)).fetchSemanticsNodes().size)
    }

    /** A fix that never arrives must not close the editor: it stays, says why, and offers Retry and typed coordinates. */
    @Test fun nullFixKeepsTheEditorOpenAndOffersRecovery() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                com.past9.phoneaos.ui.LocalSheetPreview.let { preview ->
                    androidx.compose.runtime.CompositionLocalProvider(preview provides true) {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { editorContent(noFix) }
                    }
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.places_locate)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.places_locate_timeout)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.places_locate)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.ui_retry)).assertExists()
    }

    /** A denied permission keeps the draft and points at Settings; the manual fields still work. */
    @Test fun deniedPermissionKeepsTheEditorAndOffersSettings() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { editorContent { it(PlaceLocationResult.PermissionDenied) } }
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.places_locate)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.places_locate_denied)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.places_open_settings)).assertExists()
    }

    @Test fun theTriggerEditorExplainsEachAction() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        TriggerEditor(com.past9.phoneaos.data.PlaceRow(id = 1, name = "Home", lat = 0.0, lng = 0.0, radiusM = 200, kind = "home", address = "", createdAt = 0L),
                            null, PlaceActions(), onDismiss = {}, onDone = {})
                    }
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.places_action_help_remind)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.places_action_task)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.places_action_help_task)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.places_action_wake)).performClick()
        rule.onNodeWithText(ctx.getString(R.string.places_action_help_wake)).assertIsDisplayed()
    }

    @androidx.compose.runtime.Composable
    private fun editorContent(onLocate: ((PlaceLocationResult) -> Unit) -> Unit) {
        PlaceEditor(null, ready, onDismiss = {}, onLocate = onLocate, onOpenSettings = {}, onOpenLocationSettings = {},
            onOpenMap = {}, onLookupAddress = { _, _, done -> done(null) }, onSave = { _, done -> done(PlaceSaveResult.Failed) })
    }
}
