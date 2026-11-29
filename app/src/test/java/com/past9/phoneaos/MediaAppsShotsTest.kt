package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextInput
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.MediaAppRow
import com.past9.phoneaos.ui.screens.MediaAppsActions
import com.past9.phoneaos.ui.screens.MediaAppsSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Media apps, light and dark: the automatic mode explained with its reset, and a search that narrows the list. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MediaAppsShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()

    private val rows = listOf(
        MediaAppRow("test.music.one", "Example Music", playFromSearch = true, audioFiles = true, sessionNow = true),
        MediaAppRow("test.music.two", "Example Player", playFromSearch = true),
        MediaAppRow("test.video.one", "Example Video", videoLinks = true),
    )

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    private fun show(music: String = "", video: String = "", query: String = "", name: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        MediaAppsSheet(MediaAppsActions(rows = { rows }, music = { music }, video = { video })) {}
                    }
                }
            }
        }
        rule.mainClock.advanceTimeBy(1200)
        if (query.isNotBlank()) {
            rule.onNodeWithTag("media-search").performTextInput(query)
            rule.mainClock.advanceTimeBy(600)
        }
        rule.onRoot().captureRoboImage(File("build/design/media-apps-$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun automaticWithItsReset() = show(name = "auto")

    @Test fun twoChoicesChosen() = show(music = "test.music.one", video = "test.video.one", name = "chosen")

    @Test fun searching() = show(query = "example video", name = "search")
}
