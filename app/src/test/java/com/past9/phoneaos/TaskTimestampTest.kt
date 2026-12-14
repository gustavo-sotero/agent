package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.past9.phoneaos.data.GoalRow
import com.past9.phoneaos.data.TaskRow
import com.past9.phoneaos.triggers.ReminderEscalation
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.WhenRow
import com.past9.phoneaos.ui.dueLabel
import com.past9.phoneaos.ui.screens.TaskActions
import com.past9.phoneaos.ui.screens.TasksScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A due time is a moment, not a chip.
 *
 * The editor used to read the stored instant back as the nearest preset (14:00 tomorrow â†’ "tomorrow" â†’ 09:00), so
 * merely opening and saving a task silently moved its reminder. These tests pin the exact round trip and the fact
 * that a reminder edit waits for Save.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class TaskTimestampTest {

    @org.junit.Before fun freshDrafts() {
        com.past9.phoneaos.data.DraftStore.openAt(java.io.File(RuntimeEnvironment.getApplication().cacheDir, "task-timestamp-" + System.nanoTime()))
        android.provider.Settings.System.putString(
            RuntimeEnvironment.getApplication().contentResolver,
            android.provider.Settings.System.TIME_12_24,
            "24",
        )
    }

    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private val zone = ZoneId.systemDefault()
    private val afternoon: Long = ZonedDateTime.now(zone).toLocalDate().plusDays(1)
        .atTime(LocalTime.of(14, 0)).atZone(zone).toInstant().toEpochMilli()

    private fun show(task: TaskRow, actions: TaskActions) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        TasksScreen(listOf(GoalRow(id = 1, title = "Move house")), listOf(task), actions)
                    }
                }
            }
        }
    }

    @Test
    fun editingKeepsTheExactTimeInsteadOfTheNearestPreset() {
        var saved: TaskRow? = null
        show(TaskRow(id = 7, title = "Dentist", owner = "user", dueAt = afternoon), TaskActions(onSave = { saved = it }))
        rule.onNodeWithText("Dentist").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithText(str(R.string.chat_save)).performClick()
        assertEquals(afternoon, saved?.dueAt)
    }

    @Test
    fun theExactTimeIsShownInTheRow() {
        val text = dueLabel(RuntimeEnvironment.getApplication(), afternoon, zone)
        assertTrue("14:00 must be drawn with its time: $text", text.contains("14"))
    }

    @Test
    fun reminderEditWaitsForSave() {
        var saved: TaskRow? = null
        var immediate = 0
        show(
            TaskRow(id = 8, title = "Water plants", owner = "user", dueAt = afternoon, reminder = ReminderEscalation.OFF),
            TaskActions(onSave = { saved = it }, onReminder = { _, _, _ -> immediate++ }),
        )
        rule.onNodeWithText("Water plants").performClick()
        rule.onNodeWithText(str(R.string.tasks_edit)).performClick()
        rule.onNodeWithTag("task-reminder-row").performScrollTo().performClick()
        rule.onNodeWithText(str(R.string.svc_reminder_intensity_insistent)).performScrollTo().performClick()
        assertEquals("a chip is an edit, not a write", 0, immediate)
        rule.onNodeWithText(str(R.string.chat_save)).performClick()
        assertEquals(ReminderEscalation.INSISTENT, saved?.reminder)
        assertEquals(afternoon, saved?.dueAt)
    }

    /** A3: the one date row also leads back to no date, and the row says so. */
    @Test
    fun theWhenRowClearsTheDateAndSaysNoDate() {
        val due = mutableStateOf<Long?>(System.currentTimeMillis() + 3_600_000)
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    WhenRow(due.value, { due.value = it })
                }
            }
        }
        rule.onNodeWithTag("task-when").performClick()
        rule.onNodeWithText(str(R.string.tasks_no_date)).performClick()
        rule.waitForIdle()
        assertNull("the pick clears the instant", due.value)
        rule.onNodeWithTag("task-when").assertTextContains(str(R.string.tasks_no_date))
    }

    /** A4: a quick chip lands as the exact instant, not as "some time tomorrow". */
    @Test
    fun aQuickChipWritesAnExactInstant() {
        val due = mutableStateOf<Long?>(null)
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    WhenRow(due.value, { due.value = it })
                }
            }
        }
        rule.onNodeWithTag("task-when").performClick()
        rule.onNodeWithText(str(R.string.tasks_tomorrow)).performClick()
        rule.waitForIdle()
        val picked = java.time.Instant.ofEpochMilli(due.value!!).atZone(zone)
        assertEquals(java.time.LocalDate.now(zone).plusDays(1), picked.toLocalDate())
        assertEquals(LocalTime.of(9, 0), picked.toLocalTime())
    }
}
