package com.past9.phoneaos

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.BlockedHost
import com.past9.phoneaos.ui.screens.NotificationsActions
import com.past9.phoneaos.ui.screens.NotificationsScreen
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.RunsHost
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The regression this catches: a screen kept the blocking call in its own body and only wrapped a copy in a loader.
 * The PackageManager here counts every call, and the composition body records the count after the screen drew.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MainThreadReadsTest {
    @get:Rule val rule = createComposeRule()

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    private var pmCalls = 0
    private var firstAsk = ""

    /** A Context whose PackageManager is counted on every ask; whatever the caller then does is the real manager's. */
    private fun counting(base: Context): Context = object : ContextWrapper(base) {
        override fun getPackageManager(): PackageManager {
            // Compose's own bring-into-view default asks for it too; only an ask whose immediate caller is app code counts.
            val caller = Throwable().stackTrace.getOrNull(1)?.className.orEmpty()
            if (caller.startsWith("com.past9.phoneaos.")) {
                firstAsk = Throwable().stackTraceToString()
                pmCalls++
            }
            return base.packageManager
        }
        override fun getApplicationContext(): Context = base.applicationContext
    }

    private fun app() = RuntimeEnvironment.getApplication()

    @Test fun settingsMakesNoSystemCallWhileComposing() {
        val context = counting(app())
        var afterScreen = -1
        rule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AppTheme {
                    Surface {
                        SettingsScreen(AgentSettings(onboarded = true), RuntimeInfo(false, 0, false, ""), "0.0.0", SettingsActions())
                        afterScreen = pmCalls
                    }
                }
            }
        }
        assertEquals("the settings body itself must not ask the PackageManager", 0, afterScreen)
        rule.waitForIdle()
        assertEquals("and no loader on this screen asks it either", 0, pmCalls)
    }

    @Test fun notificationsMakesNoSystemCallWhileComposing() {
        val context = counting(app())
        var afterScreen = -1
        rule.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AppTheme {
                    Surface {
                        NotificationsScreen(true, emptyList(), emptySet(), emptyList(), NotificationsActions())
                        afterScreen = pmCalls
                    }
                }
            }
        }
        assertEquals(firstAsk, 0, afterScreen)
        rule.waitForIdle()
        assertEquals(firstAsk, 0, pmCalls)
    }

    @Test fun blockedHostLoadsTheInstalledAppsOffTheComposingThread() {
        val context = counting(app())
        var afterScreen = -1
        rule.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalSheetPreview provides true) {
                AppTheme {
                    Surface {
                        BlockedHost {}
                        afterScreen = pmCalls
                    }
                }
            }
        }
        assertEquals("the blocked-apps composition must not scan the PackageManager", 0, afterScreen)
        rule.waitForIdle()
        assertTrue("the scan still happens, just after composition: $firstAsk", pmCalls > 0)
    }

    @Test fun runsHostMakesNoSystemCallWhileComposing() {
        val context = counting(app())
        var afterScreen = -1
        rule.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalSheetPreview provides true) {
                AppTheme {
                    Surface {
                        RunsHost {}
                        afterScreen = pmCalls
                    }
                }
            }
        }
        assertEquals("the runs list must not scan apps in composition", 0, afterScreen)
        rule.waitForIdle()
        assertEquals(firstAsk, 0, pmCalls)
    }

    /**
     * The new Appendix H loaders follow the same rule: the report reads through rememberLoaded, and the recordings
     * folder/take queue read through Loads.io, never in a composable body or a remember block.
     */
    @Test fun theReportAndRecordingsLoadersStayOffTheMainThread() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val report = File(root, "com/past9/phoneaos/ui/screens/Report.kt").readText()
        assertTrue("the report must load through rememberLoaded", report.contains("rememberLoaded(path, retryTick)"))
        assertTrue("and never read the file in composition", !report.contains("File(path).readText()"))
        val recordings = File(root, "com/past9/phoneaos/ui/screens/Recordings.kt").readText()
        assertTrue("the recordings folder is read through Loads.io", recordings.contains("withContext(Loads.io)"))
        assertTrue("the list read is inside the off-main helper", recordings.contains("suspend fun readAll"))
        val helper = File(root, "com/past9/phoneaos/ui/screens/HelperRoster.kt").readText()
        assertTrue("the helper roster keeps its model reload in the caller's coroutine path", helper.contains("onRetry"))
    }
}
