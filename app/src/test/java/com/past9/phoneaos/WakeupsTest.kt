package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.triggers.LocalWakes
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.WakeEditorSheet
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > Wake-ups > New: one moment, refused with a reason when the phone has no exact alarm or the list is full. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WakeupsTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg a: Any) = ctx.getString(id, *a)

    private var saved: LocalWakes.Draft? = null

    private fun show(exact: Boolean, active: Int) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        WakeEditorSheet(exact, active, onSave = { saved = it; null }, onDismiss = {})
                    }
                }
            }
        }
    }

    @Test fun localWakeRequiresExactAlarm() {
        show(exact = false, active = 0)
        rule.onNodeWithText(s(R.string.wake_why_no_exact)).performScrollTo().assertExists()
        rule.onNodeWithText(s(R.string.machines_save)).assertIsNotEnabled()
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        assertEquals(null, saved)
    }

    @Test fun aReasonIsRequiredBeforeSave() {
        show(exact = true, active = 0)
        rule.onNodeWithText(s(R.string.machines_save)).assertIsNotEnabled()
        rule.onNodeWithTag("wake-time").performScrollTo().assertExists()
        rule.onNodeWithContentDescription(s(R.string.wake_local_reason)).performTextInput("Call the dentist")
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.machines_save)).assertIsEnabled()
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        rule.waitForIdle()
        assertEquals("Call the dentist", saved?.reason)
        assertEquals("one look only", LocalWakes.MAX_TRIES, LocalWakes.wake(saved!!, System.currentTimeMillis()).maxTries)
    }

    @Test fun wakeListCapsAt24() {
        show(exact = true, active = 24)
        rule.onNodeWithText(s(R.string.wake_why_full, 24, LocalWakes.MAX_ACTIVE)).performScrollTo().assertExists()
        rule.onNodeWithText(s(R.string.wake_local_capacity, 24, LocalWakes.MAX_ACTIVE)).assertExists()
        rule.onNodeWithText(s(R.string.machines_save)).assertIsNotEnabled()
        assertEquals(LocalWakes.Why.FULL, LocalWakes.problem(LocalWakes.Draft("Call the dentist", System.currentTimeMillis() + 3_600_000), System.currentTimeMillis(), 24, exactAlarms = true))
    }
}
