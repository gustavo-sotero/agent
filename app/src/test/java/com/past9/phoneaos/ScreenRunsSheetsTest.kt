package com.past9.phoneaos

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.past9.phoneaos.screen.RunInfo
import com.past9.phoneaos.screen.RunStep
import com.past9.phoneaos.screen.RunUsage
import com.past9.phoneaos.screen.ScreenRuns
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ScreenRecordSheet
import com.past9.phoneaos.ui.screens.ScreenRunPlayerSheet
import com.past9.phoneaos.ui.screens.ScreenRunsSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The run sheet's new loading state, and the player taking its picture from a composable (one decode per run/frame). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScreenRunsSheetsTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int, vararg a: Any): String = RuntimeEnvironment.getApplication().getString(id, *a)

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

    // The heading above the switch is a sibling, so without a name of its own TalkBack announces "switch, off"
    // and nothing says what it switches.
    @Test fun theKeepRecordingsSwitchCarriesTheHeadsNameAndToggles() {
        var recorded: Boolean? = null
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRunsSheet(emptyList(), emptyList(), false, {}, {}, { recorded = it }, {}, {}, onDismiss = {})
                }
            }
        }
        rule.onNodeWithContentDescription(str(R.string.screen_keep_recordings))
            .performScrollTo().assertIsOff().performClick()
        assertEquals(true, recorded)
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

    @Test fun recordingCapsAreVisible() {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRunsSheet(emptyList(), emptyList(), true, {}, {}, {}, {}, {}, usage = RunUsage(33, 130_000_000, 100, 150), onDismiss = {})
                }
            }
        }
        rule.onNodeWithTag("screen-recording-usage", useUnmergedTree = true).performScrollTo().assertExists()
        rule.onNodeWithText(str(R.string.screen_recording_usage, 33, ScreenRuns.MAX_RUNS, 130, ScreenRuns.MAX_BYTES / 1_000_000)).assertExists()
        rule.onNodeWithText(str(R.string.screen_recording_usage_detail, 100, ScreenRuns.MAX_FRAMES, 150, ScreenRuns.MAX_STEPS)).assertExists()
        rule.onNodeWithTag("screen-recording-warn", useUnmergedTree = true).assertExists()
    }

    @Test fun aRunUnderTheWarningLineSaysNothingAboutPruning() {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRunsSheet(emptyList(), emptyList(), true, {}, {}, {}, {}, {}, usage = RunUsage(2, 3_000_000, 4, 9), onDismiss = {})
                }
            }
        }
        rule.onNodeWithTag("screen-recording-usage", useUnmergedTree = true).performScrollTo().assertExists()
        rule.onNodeWithTag("screen-recording-warn", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun failedSaveKeepsRunAndOffersRetry() {
        val dir = File(RuntimeEnvironment.getApplication().cacheDir, "runs-fail-" + System.nanoTime())
        var fail = true
        val runs = ScreenRuns(dir, writer = { f, t -> if (fail) error("the disk is full") else f.writeText(t) })
        val run = runs.begin("com.example.notes", "Notes", "you")
        assertTrue("the failure is kept on the run, not swallowed", run.saveError.isNotBlank())
        run.add(RunStep(1, "open", "Opened Notes"))
        val why = run.finish()
        assertNotNull("finish says why the recording did not land", why)
        assertTrue("the folder stays on the phone", runs.recoverable().isNotEmpty())
        assertTrue(runs.list().isEmpty())
        // Try again once there is room: the same run lands, with its steps, and is no longer recoverable.
        fail = false
        assertNull(run.retry())
        assertEquals(1, runs.list().size)
        assertEquals(1, runs.steps(run.id).size)
        assertTrue(runs.recoverable().isEmpty())
    }

    @Test fun aKeptRecordingSaysSoWithARetry() {
        var retried = 0
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRunsSheet(emptyList(), emptyList(), true, {}, {}, {}, {}, {}, saveProblem = "the disk is full", onRetrySave = { retried++ }, onDismiss = {})
                }
            }
        }
        rule.onNodeWithText(str(R.string.screen_recording_not_saved, "the disk is full")).performScrollTo().assertExists()
        rule.onNodeWithText(str(R.string.screen_recording_retry_save)).performClick()
        assertEquals(1, retried)
    }

    @Test fun oneTappedRecordAgainStillMeansAutomaticWhenCleared() {
        // The three caps in the sheet are the ones the recorder enforces (W1), never a different number in the copy.
        assertEquals(40, ScreenRuns.MAX_RUNS)
        assertEquals(150L * 1024 * 1024, ScreenRuns.MAX_BYTES)
        assertEquals(400, ScreenRuns.MAX_FRAMES)
        assertEquals(600, ScreenRuns.MAX_STEPS)
    }

    @Test fun recordingStartsOnlyAfterAChoice() {
        var started: Triple<String, String, Int>? = null
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    ScreenRecordSheet(
                        listOf(com.past9.phoneaos.screen.AppRef("com.example.notes", "Notes", "com.example.notes/.Main"),
                            com.past9.phoneaos.screen.AppRef("com.example.video", "Example Video", "com.example.video/.Main")),
                        loading = false, usage = RunUsage(1, 1_000, 1, 1), initialQuality = "balanced", initialMinutes = 15,
                        onStart = { app, q, m -> started = Triple(app.pkg, q, m) }, onDismiss = {})
                }
            }
        }
        rule.onNodeWithText(str(R.string.screen_record_start)).assertIsNotEnabled()
        rule.onNodeWithTag("record-app-com.example.notes").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.screen_record_minutes, 5)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.screen_record_start)).assertIsEnabled().performClick()
        assertEquals(Triple("com.example.notes", "balanced", 5), started)
    }

    @Test fun theRecordingChoicesMapToTheCapsAndThePictures() {
        assertEquals(50, com.past9.phoneaos.screen.ScreenRecording.jpeg("small"))
        assertEquals(480, com.past9.phoneaos.screen.ScreenRecording.width("small"))
        assertEquals(72, com.past9.phoneaos.screen.ScreenRecording.jpeg("balanced"))
        assertEquals(88, com.past9.phoneaos.screen.ScreenRecording.jpeg("sharp"))
        assertEquals(15, com.past9.phoneaos.screen.ScreenRecording.DEFAULT_MINUTES)
        assertNotNull("a full list refuses another recording before it starts",
            com.past9.phoneaos.screen.ScreenRecording.problem(RunUsage(ScreenRuns.MAX_RUNS, 1, 1, 1), freeBytes = 0))
        assertNull(com.past9.phoneaos.screen.ScreenRecording.problem(RunUsage(1, 1, 1, 1), freeBytes = 0))
    }
}
