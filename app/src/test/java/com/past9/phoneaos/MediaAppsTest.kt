package com.past9.phoneaos

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.MediaAppRow
import com.past9.phoneaos.ui.screens.MediaAppsActions
import com.past9.phoneaos.ui.screens.MediaAppsSheet
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > Media apps: search, the visible automatic mode, 48dp chips, and a permission state that follows a resume. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MediaAppsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg a: Any) = ctx.getString(id, *a)

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    private val rows = listOf(
        MediaAppRow("test.music.one", "Example Music", playFromSearch = true, audioFiles = true, sessionNow = true),
        MediaAppRow("test.video.one", "Example Video", videoLinks = true),
    )

    private class Store(var music: String = "", var video: String = "", var access: Boolean = true) {
        var accessReads = 0
        fun actions(rows: List<MediaAppRow>) = MediaAppsActions(rows = { rows }, music = { music }, setMusic = { music = it },
            video = { video }, setVideo = { video = it }, hasSessionAccess = { accessReads++; access }, openSessionAccess = {})
    }

    private fun show(store: Store, rows: List<MediaAppRow> = this.rows) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { MediaAppsSheet(store.actions(rows)) {} }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun mediaAppsSearchFindsByName() {
        show(Store())
        rule.onNodeWithTag("media-search").performTextInput("example video")
        rule.waitForIdle()
        rule.onNodeWithText("Example Video").performScrollTo().assertExists()
        rule.onNodeWithText("Example Music").assertDoesNotExist()
        // The package finds it too, for a person who has that rather than the name.
        rule.onNodeWithTag("media-search").performTextClearance()
        rule.onNodeWithTag("media-search").performTextInput("music.one")
        rule.waitForIdle()
        rule.onNodeWithText("Example Music").performScrollTo().assertExists()
        rule.onNodeWithTag("media-search").performTextClearance()
        rule.onNodeWithTag("media-search").performTextInput("nothing here")
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.media_none_matching, "nothing here")).assertExists()
    }

    @Test fun automaticModeHasVisibleReset() {
        val store = Store(music = "test.music.one", video = "test.video.one")
        show(store)
        rule.onNodeWithTag("media-auto-reset").performScrollTo().assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals("resetting automatic clears the music choice", "", store.music)
        assertEquals("resetting automatic clears the video choice", "", store.video)
        rule.onNodeWithTag("media-auto-reset").assertIsNotEnabled()
    }

    @Test fun everyMediaChipIsAtLeastFortyEightDp() {
        show(Store())
        rule.onNodeWithTag("music-test.music.one").performScrollTo().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("video-test.video.one").assertHeightIsAtLeast(48.dp)
    }

    @Test fun notificationAccessIsAskedAgainWhenTheSheetResumes() {
        val store = Store(access = false)
        show(store)
        rule.onNodeWithText(s(R.string.media_access_off)).assertExists()
        val before = store.accessReads
        store.access = true
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.media_access_off)).assertDoesNotExist()
        assertEquals("the resume must ask the system again, not keep the first answer", true, store.accessReads > before)
    }
}
