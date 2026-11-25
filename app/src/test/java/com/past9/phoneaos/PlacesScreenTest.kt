package com.past9.phoneaos

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.screens.PlaceActions
import com.past9.phoneaos.ui.screens.PlacesScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class PlacesScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun withoutBackgroundLocationTheScreenExplains() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        rule.setContent {
            AppTheme {
                PlacesScreen(
                    places = emptyList(),
                    triggers = emptyList(),
                    available = true,
                    canEnable = false,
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
                PlacesScreen(places = emptyList(), triggers = emptyList(), available = false, canEnable = false, actions = PlaceActions())
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.places_no_play)).assertIsDisplayed()
    }
}
