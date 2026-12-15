package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsLines
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings: search, stable row keys, and a name that cannot be saved blank or untrimmed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsInteractionTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int) = ctx.getString(id)

    private fun show(
        actions: SettingsActions = SettingsActions(),
        settings: AgentSettings = AgentSettings(onboarded = true, agentName = "Nova"),
        lines: SettingsLines = SettingsLines(),
    ) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        SettingsScreen(settings, RuntimeInfo(false, 0, false, ""), "1.0", actions, lines = lines)
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun search(text: String) {
        rule.onNodeWithTag("settings-search").performTextInput(text)
        rule.waitForIdle()
    }

    @Test fun searchFiltersRowsAndKeepsSectionHeaders() {
        show()
        search("reminders")
        rule.onNodeWithTag("settings-item-background-reliability", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("settings-section-BACKGROUND", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("settings-item-you-name", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun searchNoMatchOffersClearAction() {
        show()
        search("zzzz")
        rule.onNodeWithText(s(R.string.settings_no_results_title)).assertExists()
        rule.onNodeWithText(s(R.string.settings_search_clear)).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("settings-item-you-name", useUnmergedTree = true).assertExists()
    }

    @Test fun blankNameCannotSave() {
        var saves = 0
        show(SettingsActions(setUserName = { saves++ }), AgentSettings(onboarded = true, userName = "Sam"))
        rule.onNodeWithTag("settings-item-you-name", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.settings_your_name)).performTextClearance()
        rule.onNodeWithContentDescription(s(R.string.settings_your_name)).performTextInput("   ")
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.settings_name_required)).assertExists()
        rule.onNodeWithText(s(R.string.settings_save)).assertIsNotEnabled()
        assertEquals(0, saves)
    }

    @Test fun validNameIsTrimmedAndSavedOnce() {
        var saved: String? = null
        var saves = 0
        show(SettingsActions(setUserName = { saves++; saved = it }), AgentSettings(onboarded = true, userName = "Sam"))
        rule.onNodeWithTag("settings-item-you-name", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(s(R.string.settings_your_name)).performTextClearance()
        rule.onNodeWithContentDescription(s(R.string.settings_your_name)).performTextInput("  Sam  ")
        rule.onNodeWithText(s(R.string.settings_save)).performClick()
        rule.waitForIdle()
        assertEquals(1, saves)
        assertEquals("Sam", saved)
    }

    @Test fun settingsSummariesUseLocalizedSeparator() {
        show()
        // The double-encoded separator the audit found must never appear anywhere on the screen.
        rule.onNodeWithText("\u00c2\u00b7", substring = true).assertDoesNotExist()
    }

    @Test fun morningTimeControlOpensTheClockAndSavesThePickedTime() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = App.graph(ctx).settings
        val old = store.extra("morning_summary_at")
        val oldOn = store.extra("morning_summary")
        runCatching { androidx.work.WorkManager.initialize(ctx, androidx.work.Configuration.Builder().build()) }
        try {
            store.setExtraNow("morning_summary_at", "06:00")
            store.setExtraNow("morning_summary", "true")
            show(settings = AgentSettings(onboarded = true), lines = SettingsLines(morning = true, morningAt = java.time.LocalTime.of(7, 15)))
            rule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("morning-summary-time"))
            rule.onNodeWithTag("morning-summary-time").performClick()
            rule.waitForIdle()
            rule.onNodeWithText(s(R.string.settings_morning_time)).assertExists()
            rule.onNodeWithText(s(R.string.settings_save)).performClick()
            rule.waitForIdle()
            assertEquals("saving the sheet stores the chosen time", "07:15", store.extra("morning_summary_at"))
            val work = androidx.work.WorkManager.getInstance(ctx)
                .getWorkInfosForUniqueWork(com.past9.phoneaos.triggers.MorningSummary.WORK).get()
            assertEquals("saving also reschedules the morning summary worker", 1, work.size)
        } finally {
            store.setExtraNow("morning_summary_at", old)
            store.setExtraNow("morning_summary", oldOn)
        }
    }

    @Test fun settingsRowsKeepStableKeys() {
        show()
        listOf("settings-item-you-name", "settings-item-you-agent-name", "settings-item-power-api-key", "settings-item-power-subscription")
            .forEach { rule.onNodeWithTag(it, useUnmergedTree = true).assertExists() }
    }
}
