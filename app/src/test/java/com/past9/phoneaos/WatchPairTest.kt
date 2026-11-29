package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.WatchCamera
import com.past9.phoneaos.ui.screens.WatchLink
import com.past9.phoneaos.ui.screens.WatchPairSheetView
import com.past9.phoneaos.ui.screens.WatchPairState
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > Watch: the live status, pairing another watch, confirming an unpair, and the way back from a refused camera. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WatchPairTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg a: Any) = ctx.getString(id, *a)

    private var pairedAnother = 0
    private var unpaired = 0
    private var openedSettings = 0

    private fun show(state: WatchPairState, cameraAllowed: Boolean = true, denials: Int = 0) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        WatchPairSheetView(state, "", {}, false, {}, cameraAllowed, {}, camera = {},
                            onPair = {}, onUnpair = { unpaired++ }, onRetry = {}, onDismiss = {},
                            cameraDenials = denials, onOpenSettings = { openedSettings++ }, onPairAnother = { pairedAnother++ })
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun aPairedWatchShowsItsLiveStatusAndCanPairAnother() {
        show(WatchPairState.Paired("Galaxy Watch4", WatchLink.CONNECTED))
        rule.onNodeWithText(s(R.string.watch_status_connected)).assertExists()
        rule.onNodeWithText(s(R.string.watch_pair_another)).performClick()
        assertEquals(1, pairedAnother)
        assertEquals("pairing another must not unpair the current watch", 0, unpaired)
    }

    @Test fun anAwayWatchSaysSoInsteadOfClaimingItIsReady() {
        show(WatchPairState.Paired("Galaxy Watch4", WatchLink.AWAY))
        rule.onNodeWithText(s(R.string.watch_status_away)).assertExists()
        rule.onNodeWithText(s(R.string.watch_status_connected)).assertDoesNotExist()
    }

    @Test fun unpairRequiresConfirmation() {
        show(WatchPairState.Paired("Galaxy Watch4"))
        rule.onNodeWithText(s(R.string.watch_pair_unpair)).performScrollTo().performClick()
        rule.onNodeWithText(s(R.string.watch_unpair_confirm_title)).assertExists()
        assertEquals("nothing is unpaired until the person confirms", 0, unpaired)
        rule.onNodeWithText(s(R.string.watch_pair_unpair)).performClick()
        assertEquals(1, unpaired)
    }

    @Test fun permanentCameraDenialOpensSettings() {
        // Only from the second refusal on: the first one can still be answered by the system dialog.
        assertFalse(WatchCamera.needsSettings(1, granted = false))
        assertTrue(WatchCamera.needsSettings(2, granted = false))
        assertFalse("a granted camera needs no route", WatchCamera.needsSettings(2, granted = true))

        show(WatchPairState.Ready, cameraAllowed = false, denials = 2)
        rule.onNodeWithText(s(R.string.watch_camera_off_again)).assertExists()
        rule.onNodeWithText(s(R.string.watch_camera_open_settings)).performScrollTo().performClick()
        assertEquals(1, openedSettings)
    }

    @Test fun everyScannerControlIsAtLeastFortyEightDp() {
        show(WatchPairState.Ready, cameraAllowed = true)
        rule.onNodeWithContentDescription(s(R.string.watch_sheet_torch)).assertHeightIsAtLeast(48.dp)
    }
}
