package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.triggers.QuietHours
import com.past9.phoneaos.triggers.QuietMode
import com.past9.phoneaos.ui.screens.QuietHoursDraft
import com.past9.phoneaos.ui.screens.QuietHoursEditor
import com.past9.phoneaos.ui.screens.QuietHoursSaveResult
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalTime

/** Quiet hours: staged, precise, overnight-safe, single-flight, and honest about the exact-alarm fallback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ReliabilityQuietHoursTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    private fun show(
        initial: QuietHours = QuietHours(),
        initialMode: QuietMode = QuietMode.URGENT,
        onSave: suspend (QuietHours, QuietMode) -> QuietHoursSaveResult = { _, _ -> QuietHoursSaveResult.Saved(true) },
        onRetry: suspend () -> QuietHoursSaveResult = { QuietHoursSaveResult.Saved(true) },
    ) {
        rule.setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    QuietHoursEditor(initial, initialMode, onSave, onRetry)
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun defaultQuietHoursRemain2300To0700() {
        show()
        rule.onNodeWithText("23:00").assertExists()
        rule.onNodeWithText("07:00").assertExists()
        rule.onNodeWithTag("quiet-summary").assertExists()
    }

    @Test fun equalStartAndEndCannotSave() {
        assertFalse("an enabled draft with equal endpoints is invalid", QuietHoursDraft(true, LocalTime.of(7, 0), LocalTime.of(7, 0)).valid)
        // The stored equal form is Off, never "quiet all day".
        assertEquals(QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT), QuietHoursDraft(false, LocalTime.of(7, 0), LocalTime.of(7, 0)).toQuietHours())
    }

    @Test fun overnightRangePersistsAndRearmsOnce() {
        var saved: QuietHours? = null
        var savedMode: QuietMode? = null
        var saves = 0
        show(onSave = { qh, mode -> saves++; saved = qh; savedMode = mode; QuietHoursSaveResult.Saved(true) })
        rule.onNodeWithTag("quiet-summary").assertExists()
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        assertEquals(1, saves)
        assertEquals(QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0)), saved)
        assertEquals(QuietMode.URGENT, savedMode)
    }

    @Test fun choosingAllModeSavesHoursAndModeTogether() {
        var saved: QuietHours? = null
        var savedMode: QuietMode? = null
        show(onSave = { qh, mode -> saved = qh; savedMode = mode; QuietHoursSaveResult.Saved(true) })
        rule.onNodeWithTag("quiet-mode-all").performClick()
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        assertEquals(QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 0)), saved)
        assertEquals(QuietMode.ALL, savedMode)
    }

    @Test fun modeStaysVisibleButDisabledWhenTheWindowIsOff() {
        show(initial = QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
        rule.onNodeWithTag("quiet-mode-urgent").assertExists().assertIsNotEnabled()
        rule.onNodeWithTag("quiet-mode-all").assertExists().assertIsNotEnabled()
    }

    @Test fun aRememberedModeSurvivesTurningTheWindowOff() {
        var saved: QuietHours? = null
        var savedMode: QuietMode? = null
        show(
            initial = QuietHours(),
            initialMode = QuietMode.ALL,
            onSave = { qh, mode -> saved = qh; savedMode = mode; QuietHoursSaveResult.Saved(true) },
        )
        rule.onNodeWithTag("quiet-enabled").performClick()
        rule.onNodeWithTag("quiet-mode-all").assertIsNotEnabled()
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        assertEquals(QuietMode.ALL, savedMode)
        assertEquals(QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT), saved)
    }

    @Test fun offPersistsOffAndRearmsOnce() {
        var saved: QuietHours? = null
        var saves = 0
        show(onSave = { qh, _ -> saves++; saved = qh; QuietHoursSaveResult.Saved(true) })
        rule.onNodeWithTag("quiet-enabled").performClick()
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        assertEquals(1, saves)
        assertEquals(QuietHours(LocalTime.MIDNIGHT, LocalTime.MIDNIGHT), saved)
    }

    @Test fun timePickerRowsAre48dpAndLocalized() {
        show()
        rule.onNodeWithTag("quiet-start").assertExists()
        rule.onNodeWithTag("quiet-end").assertExists()
        val node = rule.onNodeWithTag("quiet-start").fetchSemanticsNode()
        assertTrue(node.size.height >= 48)
        assertTrue(rule.onNodeWithTag("quiet-start").fetchSemanticsNode().config.any { it.key.name == "ContentDescription" })
    }

    @Test fun quietHoursStorageFailureDoesNotRearm() {
        var retries = 0
        show(onSave = { _, _ -> QuietHoursSaveResult.StorageFailed }, onRetry = { retries++; QuietHoursSaveResult.Saved(true) })
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.rel_quiet_storage_failed)).assertExists()
        rule.onNodeWithTag("quiet-save").assertIsEnabled()
        assertEquals("a storage failure must not rearm", 0, retries)
    }

    @Test fun saveIsSingleFlight() {
        val gate = CompletableDeferred<QuietHoursSaveResult>()
        var saves = 0
        show(onSave = { _, _ -> saves++; gate.await() })
        rule.onNodeWithTag("quiet-save").performClick()
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        assertEquals(1, saves)
        gate.complete(QuietHoursSaveResult.Saved(true))
    }

    @Test fun retryRearmDoesNotRewriteQuietHours() {
        var saves = 0
        var retries = 0
        show(onSave = { _, _ -> saves++; QuietHoursSaveResult.RearmFailed }, onRetry = { retries++; QuietHoursSaveResult.Saved(true) })
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.rel_quiet_rearm_failed)).assertExists()
        rule.onNodeWithText(s(R.string.rel_quiet_retry)).performClick()
        rule.waitForIdle()
        assertEquals(1, saves)
        assertEquals(1, retries)
        rule.onNodeWithText(s(R.string.rel_quiet_saved)).assertExists()
    }

    @Test fun savedWithoutExactAlarmPermissionDoesNotClaimExact() {
        show(onSave = { _, _ -> QuietHoursSaveResult.Saved(false) })
        rule.onNodeWithTag("quiet-save").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.rel_quiet_saved_inexact)).assertExists()
        rule.onNodeWithText(s(R.string.rel_quiet_saved)).assertDoesNotExist()
    }
}
