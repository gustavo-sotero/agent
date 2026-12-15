package com.past9.phoneaos

import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsLines
import com.past9.phoneaos.ui.screens.SettingsLoaders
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
import org.robolectric.annotation.Config
import java.time.LocalTime

/** The three lines a sheet can change are loaded off-main, once per entry, and never again for a plain recomposition. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsLinesTest {
    @get:Rule val rule = createComposeRule()

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    @Test fun everyLoaderRunsOnceOnEntryAndShowsItsValue() {
        var macro = 0
        var media = 0
        var browser = 0
        val loaders = SettingsLoaders(
            macro = { macro++; "Two macros allowed" },
            media = { media++; "Spotify" },
            browser = { browser++; listOf("https://example.com") },
        )
        val tick = mutableIntStateOf(0)
        rule.setContent {
            AppTheme {
                Surface {
                    SettingsScreen(AgentSettings(onboarded = true), RuntimeInfo(false, 0, false, ""), "0.0.0", SettingsActions(), loaders = loaders)
                    tick.intValue
                }
            }
        }
        rule.waitForIdle()
        assertEquals(1, macro)
        assertEquals(1, media)
        assertEquals(1, browser)
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Spotify"))
        rule.onNodeWithText("Spotify").assertExists()
    }

    @Test fun aRecompositionDoesNotRunTheLoadersAgain() {
        var macro = 0
        var media = 0
        var browser = 0
        val loaders = SettingsLoaders(
            macro = { macro++; "Two macros allowed" },
            media = { media++; "Spotify" },
            browser = { browser++; listOf("https://example.com") },
        )
        val tick = mutableIntStateOf(0)
        rule.setContent {
            AppTheme {
                Surface {
                    SettingsScreen(AgentSettings(onboarded = true), RuntimeInfo(false, 0, false, ""), "0.0.0", SettingsActions(), loaders = loaders)
                    tick.intValue
                }
            }
        }
        rule.waitForIdle()
        tick.intValue++
        rule.waitForIdle()
        tick.intValue++
        rule.waitForIdle()
        assertEquals("a recomposition must not re-read what did not change", 1, macro)
        assertEquals(1, media)
        assertEquals(1, browser)
    }

    @Test fun aLoadingRuntimeShowsTheRowsOwnSubtitleNotAnInventedValue() {
        val tick = mutableIntStateOf(0)
        rule.setContent {
            AppTheme {
                Surface {
                    SettingsScreen(AgentSettings(onboarded = true, mode = com.past9.phoneaos.data.PowerMode.SUBSCRIPTION), null, "0.0.0", SettingsActions())
                    tick.intValue
                }
            }
        }
        rule.waitForIdle()
        // No runtime note while the folder walk is still in flight: the subscription row keeps its honest subtitle.
        rule.onNodeWithText("Claude, ChatGPT or OpenCode plan", substring = true).assertExists()
    }

    @Test fun aRotationAsksTheRouteToReloadAndShowsTheNewToken() {
        var reloads = 0
        rule.setContent {
            AppTheme {
                Surface {
                    SettingsScreen(AgentSettings(onboarded = true), RuntimeInfo(true, 1L, true, "1 GB"), "0.0.0",
                        SettingsActions(rotateAutomationToken = { "new-token" }),
                        automation = com.past9.phoneaos.ui.screens.AutomationInfo(
                            url = "http://127.0.0.1:8787", token = "old-token", allowed = true, running = true),
                        onReload = { reloads++ })
                }
            }
        }
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Automation from other apps"))
        rule.onNodeWithText("Automation from other apps").performScrollTo().performClick()
        rule.onNodeWithText("New token").performScrollTo().performClick()
        rule.onNodeWithText("Make a new token").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("only a rotate reloads the automation line, and it asks the route once", 1, reloads)
        rule.onNodeWithText("new-token").assertExists()
    }

    @Test fun spokenAndMorningExplainThemselvesAndShowTheMorningTime() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val spokenSub = ctx.getString(R.string.settings_spoken_sub)
        val morningSub = ctx.getString(R.string.settings_morning_sub, com.past9.phoneaos.system.TimeText.clock(LocalTime.of(7, 15)))
        rule.setContent {
            AppTheme {
                Surface {
                    SettingsScreen(AgentSettings(onboarded = true), RuntimeInfo(false, 0, false, ""), "0.0.0",
                        SettingsActions(), lines = SettingsLines(spoken = true, morning = true, morningAt = LocalTime.of(7, 15)))
                }
            }
        }
        rule.waitForIdle()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(spokenSub))
        rule.onNodeWithText(spokenSub).assertExists()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(morningSub))
        rule.onNodeWithText(morningSub).assertExists()
        rule.onNodeWithTag("morning-summary-time").assertExists()
        assertTrue(spokenSub.isNotBlank())
        assertTrue(morningSub.contains("07:15"))
    }
}
