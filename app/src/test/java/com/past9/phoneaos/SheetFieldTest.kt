package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.data.TriggerRow
import com.past9.phoneaos.ui.ChoiceChips
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.SheetField
import com.past9.phoneaos.ui.screens.RoutineEditor
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The form vocabulary: a field announces its label, a chip is a 48dp target, a disabled primary says why. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SheetFieldTest {
    @get:Rule val rule = createComposeRule()

    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    private fun sheet(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
    }

    @Test
    fun fieldAnnouncesItsLabel() {
        sheet { SheetField(value = "", onChange = {}, label = "Title", placeholder = "What needs doing") }
        rule.onNodeWithContentDescription("Title").assertIsDisplayed()
    }

    @Test
    fun errorTextIsShownWhenInvalid() {
        sheet { SheetField(value = "", onChange = {}, label = "Title", isError = true, supportingText = "Say what it is") }
        rule.onNodeWithText("Say what it is").assertIsDisplayed()
    }

    @Test
    fun chipsAreAtLeast48dp() {
        sheet { ChoiceChips(listOf(Triple("a", "Today", null)), selected = "a", onSelect = {}) }
        rule.onNodeWithText("Today").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun disabledPrimaryAlwaysShowsWhy() {
        sheet { RoutineEditor(TriggerRow(name = "", prompt = "", kind = "daily", spec = "09:00"), onDismiss = {}, onSave = {}, onRunNow = null, onDelete = null) }
        rule.onNodeWithText(str(R.string.routines_need_fields)).assertIsDisplayed()
        rule.onNodeWithText(str(R.string.routines_start)).assertIsNotEnabled()
    }
}
