package com.past9.phoneaos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.GeofenceTriggerRow
import com.past9.phoneaos.data.PlaceRow
import com.past9.phoneaos.ui.screens.PlaceActions
import com.past9.phoneaos.ui.screens.PlacesScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.ParameterizedRobolectricTestRunner
import java.io.File

@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PlacesShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun data() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    private fun shot(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-xxhdpi")
        rule.mainClock.autoAdvance = false
        rule.setContent { AppTheme(dark = dark) { Box(Modifier.fillMaxSize()) { content() } } }
        rule.mainClock.advanceTimeBy(900)
        rule.onRoot().captureRoboImage(File("build/design/$name-${if (dark) "dark" else "light"}.png").path)
    }

    private val casa = PlaceRow(id = 1, name = "Casa", lat = 38.7, lng = -9.1, radiusM = 150, kind = "home", createdAt = 1)
    private val ginásio = PlaceRow(id = 2, name = "Ginásio", lat = 38.72, lng = -9.15, radiusM = 200, createdAt = 2)
    private val triggers = listOf(
        GeofenceTriggerRow(id = 10, placeId = 1, event = "exit", action = "remind", text = "Fechar a porta"),
        GeofenceTriggerRow(id = 11, placeId = 2, event = "enter", action = "task", text = "Treinar pernas"),
    )

    @Test fun placesList() = shot("places") {
        PlacesScreen(listOf(casa, ginásio), triggers, com.past9.phoneaos.places.PlaceEnvironment(playServices = true, fineLocation = true, backgroundLocation = true, locationEnabled = true), PlaceActions())
    }

    @Test fun newPlaceSheet() = shot("places-new") {
        androidx.compose.runtime.CompositionLocalProvider(com.past9.phoneaos.ui.LocalSheetPreview provides true) {
            com.past9.phoneaos.ui.screens.PlaceEditor(null, com.past9.phoneaos.places.PlaceEnvironment(playServices = true, fineLocation = true, backgroundLocation = true, locationEnabled = true),
                onDismiss = {}, onLocate = { it(com.past9.phoneaos.places.PlaceLocationResult.Timeout) }, onOpenSettings = {}, onOpenLocationSettings = {},
                onOpenMap = {}, onLookupAddress = { _, _, done -> done(null) }, onSave = { _, _ -> })
        }
    }
}
