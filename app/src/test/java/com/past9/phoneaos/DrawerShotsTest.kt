package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.ui.AppDrawerContent
import com.past9.phoneaos.ui.NavCounts
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The rebuilt drawer on a 360x640 phone, light and dark: fixed primary/footer, open groups and subtitles. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
class DrawerShotsTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    @get:Rule val rule = createComposeRule()

    @Test fun drawerShots() {
        val counts = NavCounts(tasks = 2, memories = 5, routines = 2, apps = 3, habits = 1, habitsTarget = 2, approvals = 3, inbox = 4)
        rule.setContent {
            AppTheme(dark = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    AppDrawerContent("Your agent", counts, current = "calendar") { }
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File("build/screens/drawer-day-${if (dark) "dark" else "light"}.png").path)
        rule.onNodeWithTag("drawer-group-agent").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("drawer-row-connections").performScrollTo()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage(File("build/screens/drawer-agent-${if (dark) "dark" else "light"}.png").path)
    }
}
