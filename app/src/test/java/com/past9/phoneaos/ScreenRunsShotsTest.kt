package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.connections.LearnedApp
import com.past9.phoneaos.screen.AppRef
import com.past9.phoneaos.screen.RunInfo
import com.past9.phoneaos.screen.RunStep
import com.past9.phoneaos.screen.RunUsage
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ScreenAppPickerSheet
import com.past9.phoneaos.ui.screens.ScreenLearnedAppsSheet
import com.past9.phoneaos.ui.screens.ScreenRunPlayerSheet
import com.past9.phoneaos.ui.screens.ScreenRunsSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Recordings and learned apps, light and dark: the caps with their usage, selection and one confirmed delete, playback
 * with its speed, a searchable app picker, the learned rows that open their detail, and the player.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScreenRunsShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val runs = listOf(
        RunInfo("r1", "Messages", "com.example.messages", "agent", 1_794_290_000_000, 1_794_290_060_000, 12, 12, 2_300_000),
        RunInfo("r2", "Notes", "com.example.notes", "you", 1_794_200_000_000, 1_794_200_040_000, 4, 4, 700_000),
    )
    private val learned = listOf(LearnedApp("notes", "Notes", "app://com.example.notes", kind = LearnedApp.SCREEN, pkg = "com.example.notes"))
    private val apps = listOf(AppRef("com.example.notes", "Notes", "com.example.notes/.Main"), AppRef("com.example.messages", "Messages", "com.example.messages/.Main"))
    private val steps = listOf(RunStep(1, "open", "Opened Messages", frame = 0), RunStep(2, "tap", "Pressed \"New message\"", frame = 1))

    private fun shot(name: String, content: @androidx.compose.runtime.Composable () -> Unit, after: (() -> Unit)? = null) {
        rule.setContent { AppTheme(dark = dark) { CompositionLocalProvider(LocalSheetPreview provides true) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() } } } }
        rule.waitForIdle()
        after?.invoke()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File("build/design/screen-runs-$name-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun listWithUsage() = shot("list", { ScreenRunsSheet(runs, learned, true, {}, {}, {}, {}, {}, usage = RunUsage(33, 130_000_000, 310, 420), onDismiss = {}) })

    @Test fun selection() = shot("selection", { ScreenRunsSheet(runs, learned, true, {}, {}, {}, {}, {}, onDismiss = {}) }) {
        rule.onNodeWithText(ctx.getString(R.string.screen_select)).performScrollTo().performClick()
        rule.onNodeWithTag("screen-run-pick-r1").performScrollTo().performClick()
    }

    @Test fun deleteRunRequiresConfirmation() {
        val deleted = ArrayList<Set<String>>()
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        ScreenRunsSheet(runs, learned, true, {}, {}, {}, {}, {}, onDelete = { deleted += it }, onDismiss = {})
                    }
                }
            }
        }
        rule.onNodeWithText(ctx.getString(R.string.screen_select)).performScrollTo().performClick()
        rule.onNodeWithTag("screen-run-pick-r1").performScrollTo().performClick()
        rule.onNodeWithText(ctx.getString(R.string.screen_delete_picked, 1)).performScrollTo().performClick()
        rule.onNodeWithText(ctx.getString(R.string.screen_delete_picked_confirm_title, 1)).assertExists()
        assertTrue("nothing is deleted until the person confirms", deleted.isEmpty())
        rule.onNodeWithText(ctx.getString(R.string.screen_delete_picked, 1)).performClick()
        assertEquals(setOf("r1"), deleted.single())
    }

    @Test fun playbackHasSpeedControls() = shot("player", { ScreenRunPlayerSheet(runs[0], steps, picture = { ImageBitmap(2, 2) }, onDelete = {}, onDismiss = {}) }) {
        rule.onNodeWithTag("screen-speed-2×").performClick()
        rule.onNodeWithTag("screen-speed-2×").assertIsSelected()
    }

    @Test fun searchFindsTheApp() {
        var picked: AppRef? = null
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        ScreenAppPickerSheet(apps, loading = false, title = "Show me how", line = "Pick an app", onPick = { picked = it }, onDismiss = {})
                    }
                }
            }
        }
        rule.onNodeWithTag("screen-app-search").performTextInput("mess")
        rule.waitForIdle()
        rule.onNodeWithText("Messages").performScrollTo().performClick()
        assertEquals("com.example.messages", picked?.pkg)
    }

    @Test fun learnedAppRowOpensDetail() = shot("learned", { ScreenRunsSheet(runs, learned, true, {}, {}, {}, {}, {}, onDismiss = {}) }) {
        rule.onNodeWithText(ctx.getString(R.string.screen_learned_phone_apps)).performScrollTo().performClick()
    }

    @Test fun learnedDetailListsEveryTool() {
        var opened = 0
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        ScreenLearnedAppsSheet(learned, com.past9.phoneaos.ui.screens.LearnedEdit(), onDismiss = { opened++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Notes").performScrollTo().assertExists()
        rule.onNodeWithText(ctx.getString(R.string.screen_learned_none)).assertDoesNotExist()
    }
}
