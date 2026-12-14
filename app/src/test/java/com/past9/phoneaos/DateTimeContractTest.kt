package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.ui.DateSheet
import com.past9.phoneaos.ui.DateTimeSheet
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.Snooze
import com.past9.phoneaos.ui.SnoozeSheet
import com.past9.phoneaos.ui.clockAt
import com.past9.phoneaos.ui.combineDateTime
import com.past9.phoneaos.ui.dateTimeParts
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The shared date, time and snooze controls, pinned to their exact contract (A3): a day and a time become one
 * instant, the same instant opens the editor again, Clear is an action and not a hidden preset, and a snooze is
 * bounded to a single day.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1400dp-xxhdpi")
class DateTimeContractTest {
    @get:Rule val rule = createComposeRule()

    private fun s(id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<android.app.Application>().getString(id, *args)

    private fun sheet(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize()) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun combineDateTimeKeepsTheLocalDayAndExactMinute() {
        val zone = ZoneId.of("Africa/Johannesburg")
        val day = LocalDate.of(2026, 11, 27)

        // Date-only means midnight on that day, in the reader's own zone.
        assertEquals(ZonedDateTime.of(day, LocalTime.MIDNIGHT, zone).toInstant().toEpochMilli(),
            combineDateTime(day, 0, 0, zone))
        // An exact time is the minute the person picked, never a hidden preset.
        val exact = ZonedDateTime.of(day, LocalTime.of(14, 30), zone).toInstant().toEpochMilli()
        assertEquals(exact, combineDateTime(day, 14, 30, zone))
        assertEquals("14:30 is not 09:00", 5 * 3_600_000L + 30 * 60_000L,
            combineDateTime(day, 14, 30, zone) - combineDateTime(day, 9, 0, zone))
    }

    @Test
    fun storedInstantOpensAsTheSameDayAndTime() {
        val zone = ZoneId.of("Europe/Lisbon")
        val at = LocalDateTime.of(2026, 3, 29, 7, 5)
        val ms = at.atZone(zone).toInstant().toEpochMilli()
        assertEquals(LocalDate.of(2026, 3, 29) to LocalTime.of(7, 5), dateTimeParts(ms, zone))

        // No stored value: the editor opens on now, not on a fixed fallback hour.
        val before = System.currentTimeMillis()
        val (today, time) = dateTimeParts(null, ZoneId.systemDefault())
        val after = System.currentTimeMillis()
        assertEquals(LocalDate.now(ZoneId.systemDefault()), today)
        val rendered = ZonedDateTime.of(today, time, ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertTrue(rendered in before - 60_000..after + 60_000)
    }

    @Test
    fun dateTimeSheetReturnsTheExactEpoch() {
        val zone = ZoneId.systemDefault()
        val initial = combineDateTime(LocalDate.of(2026, 11, 27), 14, 30, zone)
        var picked: Long? = null
        sheet {
            DateTimeSheet(title = "Remind me", initial = initial, onDismiss = {}, onPick = { picked = it })
        }
        rule.onNodeWithText(s(R.string.chat_save)).assertIsEnabled().performClick()
        rule.waitForIdle()

        assertNotNull(picked)
        assertEquals(initial, picked)
        assertEquals(LocalDate.of(2026, 11, 27) to LocalTime.of(14, 30), dateTimeParts(picked, zone))
    }

    @Test
    fun theDateSheetLeavesNoDateToTheWhenSheet() {
        sheet {
            DateTimeSheet(title = "Remind me", initial = null, onDismiss = {}, onPick = {})
        }
        rule.onNodeWithText(s(R.string.tasks_no_date)).assertDoesNotExist()
    }

    @Test
    fun dateSheetReturnsOneCalendarDay() {
        var picked: LocalDate? = null
        sheet { DateSheet(title = "Birthday", initial = LocalDate.of(2026, 2, 28), onDismiss = {}, onPick = { picked = it }) }
        rule.onNodeWithText(s(R.string.chat_save)).assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(LocalDate.of(2026, 2, 28), picked)
    }

    @Test
    fun snoozeRejectsMoreThan24Hours() {
        val now = 1_800_000_000_000L
        assertEquals(1, Snooze.clamp(0))
        assertEquals(1, Snooze.clamp(-30))
        assertEquals(Snooze.MAX_MINUTES, Snooze.clamp(1_441))
        assertEquals(Snooze.MAX_MINUTES, Snooze.clamp(Int.MAX_VALUE))
        // A value past a day lands a day away at most: it never becomes a reschedule.
        assertEquals(now + Snooze.MAX_MINUTES * 60_000L, Snooze.until(now, 10_000))
        assertEquals(now + 60_000L, Snooze.until(now, 1))
        assertEquals(listOf("10 min", "1 hour", "2 hours", "1 h 30 min"), listOf(10, 60, 120, 90).map(Snooze::label))
    }

    @Test
    fun snoozeSheetOffersThePresetsAndABoundedCustomValue() {
        val now = ZonedDateTime.of(2026, 11, 27, 9, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
        var picked: Int? = null
        sheet { SnoozeSheet(title = "Remind me", now = now, onDismiss = {}, onPick = { picked = it }) }

        // Both presets and the custom form, with the landing time said in words.
        rule.onNodeWithText(s(R.string.snooze_ten)).assertExists()
        rule.onNodeWithText(s(R.string.snooze_hour)).assertExists()
        rule.onNodeWithText(s(R.string.snooze_until, Snooze.label(60), clockAt(ApplicationProvider.getApplicationContext(), now + 60 * 60_000L))).assertExists()
        saveSnooze().assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(60, picked)

        // A custom value beyond a day is refused inline and cannot be saved.
        rule.onNodeWithText(s(R.string.snooze_custom)).performClick()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).performTextInput("1441")
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.snooze_too_long)).assertExists()
        saveSnooze().assertIsNotEnabled()

        // Inside the bound it saves exactly what was typed.
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNode(hasSetTextAction()).performTextInput("90")
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.snooze_until, Snooze.label(90), clockAt(ApplicationProvider.getApplicationContext(), now + 90 * 60_000L))).assertExists()
        saveSnooze().assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(90, picked)
    }

    /** The save button, not the sheet title: both say "Snooze". */
    private fun saveSnooze() = rule.onNode(hasText(s(R.string.snooze_save)) and hasClickAction())
}
