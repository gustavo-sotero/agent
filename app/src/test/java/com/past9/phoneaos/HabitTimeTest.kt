package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.past9.phoneaos.data.HabitRow
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.HabitEditor
import com.past9.phoneaos.ui.screens.parseClock
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalTime

/** A habit's time is validated, never quietly replaced by 08:00 (Appendix B task A11). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class HabitTimeTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test
    fun timesAreParsedAndNonsenseIsRejected() {
        assertEquals(LocalTime.of(7, 5), parseClock("7:05"))
        assertEquals(LocalTime.of(7, 5), parseClock("07:05"))
        assertEquals(LocalTime.of(7, 5), parseClock("7.05"))
        assertEquals(LocalTime.of(23, 59), parseClock("23:59"))
        assertNull(parseClock("24:00"))
        assertNull(parseClock("07:60"))
        assertNull(parseClock("seven"))
        assertNull(parseClock(""))
    }

    @Test
    fun aStoredNonsenseTimeBlocksSaveAndSaysSo() {
        var saved = 0
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        HabitEditor(
                            HabitRow(id = 4, title = "Stretch", frequency = "daily", preferredTime = "banana", createdAt = 1),
                            onSave = { saved++ }, onDismiss = {},
                        )
                    }
                }
            }
        }
        // A value saved before the picker existed is not quietly replaced by 08:00: it is shown as invalid.
        rule.onNodeWithText(str(R.string.habits_time_invalid)).assertExists()
        rule.onNodeWithText(str(R.string.settings_save)).assertIsNotEnabled()
        assertEquals(0, saved)
        // The only way to set a time is the picker, so a typo cannot be typed into existence.
        rule.onNodeWithText(str(R.string.routines_pick_time)).assertExists()
        // Title and unit are the two free-text fields; the time is never one.
        assertEquals("title and unit", 2, rule.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNodes().size)
    }

    @Test
    fun anExistingHabitKeepsItsTime() {
        var saved: HabitRow? = null
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        HabitEditor(HabitRow(id = 3, title = "Walk", frequency = "daily", preferredTime = "18:45", createdAt = 1), onSave = { saved = it }, onDismiss = {})
                    }
                }
            }
        }
        rule.onNodeWithText(str(R.string.settings_save)).performClick()
        assertEquals("18:45", saved?.preferredTime)
    }

    /** B1: the water preset shows the whole day in one line before it is saved. */
    @Test
    fun aTargetWindowStatesTheDayBeforeSaving() {
        var saved: HabitRow? = null
        val water = HabitRow(id = 5, title = "Água", frequency = "daily", preferredTime = "08:00", windowEnd = "22:00",
            everyMin = 120, dailyTarget = 8, unit = "copos", createdAt = 1)
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        HabitEditor(water, onSave = { saved = it }, onDismiss = {})
                    }
                }
            }
        }
        val ctx = RuntimeEnvironment.getApplication()
        rule.onNodeWithText(ctx.getString(R.string.habits_preview, "08:00–22:00"), substring = true).assertExists()
        rule.onNodeWithText(ctx.resources.getQuantityString(R.plurals.habits_cadence_count, 8, 8), substring = true).assertExists()
        rule.onNodeWithText(str(R.string.settings_save)).assertIsEnabled().performClick()
        assertEquals("22:00", saved?.windowEnd)
        assertEquals(120, saved?.everyMin)
        assertEquals(8, saved?.dailyTarget)
        assertEquals("copos", saved?.unit)
    }

    /** B1: a window that ends before it starts blocks Save and says why. */
    @Test
    fun aBackwardsWindowBlocksSave() {
        val broken = HabitRow(id = 6, title = "Água", frequency = "daily", preferredTime = "18:00", windowEnd = "09:00",
            everyMin = 60, dailyTarget = 1, createdAt = 1)
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        HabitEditor(broken, onSave = {}, onDismiss = {})
                    }
                }
            }
        }
        rule.onNodeWithText(str(R.string.habits_time_invalid)).assertExists()
        rule.onNodeWithText(str(R.string.settings_save)).assertIsNotEnabled()
    }

    /** B1: a target above what the window can send is named as a mismatch, not hidden. */
    @Test
    fun aTargetAboveTheSlotCountShowsTheMismatch() {
        val thirsty = HabitRow(id = 7, title = "Água", frequency = "daily", preferredTime = "08:00", windowEnd = "10:00",
            everyMin = 60, dailyTarget = 8, createdAt = 1)
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        HabitEditor(thirsty, onSave = {}, onDismiss = {})
                    }
                }
            }
        }
        rule.onNodeWithText(str(R.string.habits_target_mismatch)).assertExists()
    }

    /** B1: the urgent switch is offered only where it can act, and turning it on is what saves it. */
    @Test
    fun theUrgentSwitchExistsOnlyForInsistentAndIsSaved() {
        var saved: HabitRow? = null
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        HabitEditor(
                            HabitRow(id = 8, title = "Walk", frequency = "daily", preferredTime = "18:00",
                                reminderIntensity = "insistent", createdAt = 1),
                            onSave = { saved = it }, onDismiss = {},
                        )
                    }
                }
            }
        }
        rule.onNodeWithText(str(R.string.svc_reminder_dnd_label_quiet)).performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.settings_save)).performClick()
        assertEquals(true, saved?.urgent)
    }

    @Test
    fun aGentleHabitOffersNoBreakThrough() {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        HabitEditor(
                            HabitRow(id = 9, title = "Walk", frequency = "daily", preferredTime = "18:00",
                                reminderIntensity = "gentle", createdAt = 1),
                            onSave = {}, onDismiss = {},
                        )
                    }
                }
            }
        }
        // Quiet hours are part of a gentle promise; no switch may suggest otherwise.
        assertEquals(0, rule.onAllNodesWithText(str(R.string.svc_reminder_dnd_label_quiet)).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText(str(R.string.svc_reminder_dnd_label_total)).fetchSemanticsNodes().size)
    }
}
