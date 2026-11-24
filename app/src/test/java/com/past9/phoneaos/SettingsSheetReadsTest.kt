package com.past9.phoneaos

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.AssistantSheet
import com.past9.phoneaos.ui.screens.BrowserSettingsActions
import com.past9.phoneaos.ui.screens.BrowserSheet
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
import org.robolectric.annotation.Config

/**
 * The settings sheets read their own source through [com.past9.phoneaos.ui.rememberLoaded]: once per open, off the
 * main thread, and never again for a plain recomposition. Counters stand in for the preferences and the system calls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsSheetReadsTest {
    @get:Rule val rule = createComposeRule()

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    @Test fun browserSheetReadsEachSourceOnceAndNotOnRecomposition() {
        var origins = 0
        var voice = 0
        var numbers = 0
        var testOn = 0
        val actions = BrowserSettingsActions(
            origins = { origins++; listOf("https://example.com") },
            callVoiceOn = { voice++; false },
            testNumbers = { numbers++; emptyList() },
            testCallingOn = { testOn++; false },
        )
        val tick = mutableIntStateOf(0)
        rule.setContent {
            AppTheme {
                Surface {
                    BrowserSheet(actions) {}
                    tick.intValue
                }
            }
        }
        rule.waitForIdle()
        assertEquals(1, origins)
        assertEquals(1, voice)
        assertEquals(1, numbers)
        assertEquals(1, testOn)
        rule.onNodeWithText("example.com").assertExists()

        tick.intValue++
        rule.waitForIdle()
        tick.intValue++
        rule.waitForIdle()
        assertEquals("a recomposition must not re-read the browser sheet's source", 1, origins)
        assertEquals(1, voice)
        assertEquals(1, numbers)
        assertEquals(1, testOn)
    }

    @Test fun closingAndReopeningTheBrowserSheetReadsItAgain() {
        var origins = 0
        val actions = BrowserSettingsActions(origins = { origins++; emptyList() })
        var open by mutableStateOf(true)
        rule.setContent {
            AppTheme {
                Surface {
                    if (open) BrowserSheet(actions) {}
                }
            }
        }
        rule.waitForIdle()
        assertEquals(1, origins)
        open = false
        rule.waitForIdle()
        open = true
        rule.waitForIdle()
        assertEquals("a new entry is a new read", 2, origins)
    }

    @Test fun assistantSheetReadsPreferencesOutsideCompositionAndNotOnRecomposition() {
        var reads = 0
        val base = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val counting = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int) = run { reads++; super.getSharedPreferences(name, mode) }
        }
        val tick = mutableIntStateOf(0)
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true, LocalContext provides counting) {
                    Surface {
                        AssistantSheet("Nova", onDismiss = {})
                        tick.intValue
                    }
                }
            }
        }
        rule.waitForIdle()
        val first = reads
        assertTrue("the assistant sheet's switches still read their preferences", first > 0)

        tick.intValue++
        rule.waitForIdle()
        tick.intValue++
        rule.waitForIdle()
        assertEquals("a recomposition must not re-read the assistant sheet's preferences", first, reads)
    }
}
