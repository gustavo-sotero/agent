package com.past9.phoneaos

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.past9.phoneaos.screen.RunInfo
import com.past9.phoneaos.screen.RunStep
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ScreenRunPlayerSheet
import com.past9.phoneaos.ui.screens.ScreenRunsSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The run sheet's new loading state, and the player taking its picture from a composable (one decode per run/frame). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScreenRunsSheetsTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test fun whileTheRunListLoadsTheSheetDoesNotClaimThereAreNone() {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRunsSheet(emptyList(), emptyList(), true, {}, {}, {}, {}, {}, loading = true, onDismiss = {})
                }
            }
        }
        rule.onNodeWithText(str(R.string.screen_recordings_empty)).assertDoesNotExist()
    }

    @Test fun anEmptyListAfterLoadingDoesShowTheEmptyState() {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRunsSheet(emptyList(), emptyList(), true, {}, {}, {}, {}, {}, onDismiss = {})
                }
            }
        }
        rule.onNodeWithText(str(R.string.screen_recordings_empty)).assertExists()
    }

    @Test fun thePlayerDrawsThePictureTheCallSiteDecoded() {
        val info = RunInfo("r1", "Notes", "com.example.notes", "you", 1_794_290_000_000, 1_794_290_040_000, 1, 1, 198_000)
        val steps = listOf(RunStep(1, "open", "Opened Notes", frame = 0))
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRunPlayerSheet(info, steps, picture = { ImageBitmap(2, 2) }, onDelete = {}, onDismiss = {})
                }
            }
        }
        rule.onNodeWithContentDescription(str(R.string.screen_run_picture_cd)).assertExists()
    }
}
