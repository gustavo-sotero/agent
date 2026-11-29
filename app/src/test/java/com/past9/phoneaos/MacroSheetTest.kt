package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.automation.IntentRuleError
import com.past9.phoneaos.automation.IntentRules
import com.past9.phoneaos.automation.MacroRuleError
import com.past9.phoneaos.automation.MacroRules
import com.past9.phoneaos.automation.RuleProblem
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.MacroActions
import com.past9.phoneaos.ui.screens.MacroSheet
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

/** Automation allowlists: a malformed line is shown with its number and never replaces the saved list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MacroSheetTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg args: Any) = ctx.getString(id, *args)

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    private class Fake(initialAllow: String = "", initialIntents: String = "") {
        var allow = initialAllow
        var intents = initialIntents
        var savedAllow: String? = null
        var savedIntents: String? = null
        val actions: MacroActions by lazy {
            MacroActions(
                allowlist = { allow }, setAllowlist = { savedAllow = it; allow = it },
                intents = { intents }, setIntents = { savedIntents = it; intents = it },
            )
        }
    }

    private fun show(f: Fake) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { MacroSheet(f.actions) {} }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun allowField() = rule.onAllNodes(hasSetTextAction())[1]
    private fun intentField() = rule.onAllNodes(hasSetTextAction())[0]

    @Test fun invalidMacroLineShowsInlineErrorAndDoesNotSave() {
        val f = Fake(); show(f)
        allowField().performTextClearance()
        allowField().performTextInput("A".repeat(81))
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.macro_error_too_long, 1)).assertExists()
        assertEquals("the invalid text must not replace the saved list", null, f.savedAllow)
    }

    @Test fun invalidIntentLineShowsInlineErrorAndDoesNotSave() {
        val f = Fake(); show(f)
        intentField().performTextClearance()
        intentField().performTextInput("com.example.DO | bad package")
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.intent_error_invalid_package, 1)).assertExists()
        assertEquals(null, f.savedIntents)
    }

    @Test fun validMacroAndIntentLinesPersist() {
        val f = Fake(); show(f)
        intentField().performTextClearance()
        intentField().performTextInput("android.intent.action.SEND | com.whatsapp")
        allowField().performTextClearance()
        allowField().performTextInput("Wifi off")
        rule.waitForIdle()
        assertEquals("nothing is written while typing", null, f.savedAllow)
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        rule.waitForIdle()
        assertEquals("Wifi off", f.savedAllow)
        assertEquals("android.intent.action.SEND | com.whatsapp", f.savedIntents)
        rule.onNodeWithText(s(R.string.intent_error_invalid_package, 1)).assertDoesNotExist()
    }

    @Test fun oneSaveCommitsEachListOnce() {
        val f = Fake()
        var allowWrites = 0
        var intentWrites = 0
        val counting = MacroActions(
            allowlist = { f.allow }, setAllowlist = { allowWrites++; f.savedAllow = it; f.allow = it },
            intents = { f.intents }, setIntents = { intentWrites++; f.savedIntents = it; f.intents = it })
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { MacroSheet(counting) {} }
                }
            }
        }
        rule.waitForIdle()
        allowField().performTextClearance(); allowField().performTextInput("Wifi off")
        intentField().performTextClearance(); intentField().performTextInput("c.D")
        rule.waitForIdle()
        assertEquals(0, allowWrites)
        assertEquals(0, intentWrites)
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        rule.waitForIdle()
        assertEquals(1, allowWrites)
        assertEquals(1, intentWrites)
    }

    @Test fun theParsedSummarySaysWhatTheEditorUnderstood() {
        val f = Fake(initialAllow = "Wifi off, Lights on", initialIntents = "android.intent.action.SEND | *\nc.D | com.whatsapp")
        show(f)
        rule.onNodeWithText(s(R.string.macro_parsed_macros, 2, "Wifi off, Lights on")).assertExists()
        rule.onNodeWithText(s(R.string.macro_parsed_intents, 2, 1)).assertExists()
    }

    @Test fun anActionWithoutAPackageIsRejected() {
        val f = Fake(); show(f)
        intentField().performTextClearance()
        intentField().performTextInput("send | com.whatsapp")
        rule.waitForIdle()
        rule.onNodeWithText(s(R.string.intent_error_unknown_action, 1)).assertExists()
        rule.onNodeWithText(s(R.string.machines_save)).assertIsNotEnabled()
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        assertEquals(null, f.savedIntents)
    }

    @Test fun storedInvalidLineIsShownButNotDeleted() {
        val long = "A".repeat(81)
        val f = Fake(initialAllow = long); show(f)
        rule.onNodeWithText(s(R.string.macro_error_too_long, 1)).assertExists()
        assertEquals("a stored invalid line is not rewritten until edited", long, f.allow)
        assertEquals(null, f.savedAllow)
    }

    @Test fun bareActionAndStarRemainValid() {
        assertTrue(IntentRules.problems("c.D\na.B | *").isEmpty())
        assertEquals(listOf(IntentRules.Pair("c.D", "*"), IntentRules.Pair("a.B", "*")), IntentRules.parseAllowlist("c.D\na.B | *"))
    }

    @Test fun componentOnlyIntentLineRemainsValid() {
        assertTrue(IntentRules.problems("com.example/.Main | *").isEmpty())
    }

    @Test fun problemsReportLineNumbers() {
        val problems = IntentRules.problems("android.intent.action.SEND | com.whatsapp\nbroken action | com.whatsapp")
        assertEquals(listOf(2), problems.map { it.line })
        assertEquals(IntentRuleError.INVALID_ACTION, (problems.single() as RuleProblem.Intent).reason)
        val macros = MacroRules.problems("Wifi off\n" + "A".repeat(81))
        assertEquals(listOf(2), macros.map { it.line })
        assertEquals(MacroRuleError.TOO_LONG, macros.single().reason)
    }

    @Test fun blankLinesAndTrailingNewlineAreNotProblems() {
        assertTrue(MacroRules.problems("Wifi off\n,,\n").isEmpty())
        assertTrue(IntentRules.problems("\n# a note\nc.D\n").isEmpty())
    }
}
