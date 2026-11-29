package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.screen.ScreenRules
import com.past9.phoneaos.ui.Loads
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.ScreenSetupActions
import com.past9.phoneaos.ui.screens.ScreenSetupInfo
import com.past9.phoneaos.ui.screens.ScreenSetupSheet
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

/** Background-screen rules: typed rows, a bad value named in place, and one Save that writes the whole list once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ScreenSheetTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun s(id: Int, vararg a: Any) = ctx.getString(id, *a)

    @Before fun unconfined() { Loads.io = Dispatchers.Unconfined }
    @After fun reset() { Loads.io = Dispatchers.IO }

    private var writes = 0
    private var last = ""

    private fun show(rules: String) {
        rule.setContent {
            AppTheme {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        ScreenSetupSheet(ScreenSetupInfo(rules = rules, installed = setOf("com.example.chat")), ScreenSetupActions(
                            onRules = { writes++; last = it }, onWords = {}), onDismiss = {})
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun anUnknownRuleValueIsRejectedInsteadOfBecomingAsk() {
        val problems = ScreenRules.problems("com.example.chat | sometimes")
        assertEquals(ScreenRules.Error.UNKNOWN_RULE, problems.single().reason)
        // The stored reader is unchanged: existing text still means Ask.
        assertEquals(ScreenRules.Rule.ASK, ScreenRules.parse("com.example.chat | sometimes")["com.example.chat"])
    }

    @Test fun invalidRuleDoesNotSave() {
        show("com.example.chat | sometimes")
        rule.onNodeWithText(s(R.string.screen_rule_error_rule, 1)).performScrollTo().assertExists()
        rule.onNodeWithText(s(R.string.machines_save)).assertIsNotEnabled()
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        assertEquals("a rule the phone could not apply is never written", 0, writes)
    }

    @Test fun aValidRuleIsSavedOnce() {
        show("com.example.chat | allow")
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        rule.waitForIdle()
        assertEquals(1, writes)
        assertEquals("com.example.chat | allow", last)
        // The row shows the three choices; picking one only changes the draft until Save.
        rule.onNodeWithTag("screen-rule-com.example.chat-never").performScrollTo().performClick()
        assertEquals("nothing is written by picking a rule", 1, writes)
        rule.onNodeWithText(s(R.string.machines_save)).performClick()
        rule.waitForIdle()
        assertEquals(2, writes)
        assertEquals("com.example.chat | never", last)
    }

    @Test fun aRuleForAnAppThatIsNotHereIsNamed() {
        show("com.example.missing | ask")
        rule.onNodeWithText(s(R.string.screen_rule_error_unknown, 1)).performScrollTo().assertExists()
        rule.onNodeWithText(s(R.string.machines_save)).assertIsNotEnabled()
        assertTrue(ScreenRules.problems("com.example.missing | ask", setOf("com.example.chat")).any { it.reason == ScreenRules.Error.UNKNOWN_PACKAGE })
    }

    @Test fun everyRuleControlIsAtLeastFortyEightDp() {
        show("com.example.chat | ask")
        rule.onNodeWithTag("screen-rule-com.example.chat-allow").performScrollTo().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithTag("screen-rule-com.example.chat-never").assertHeightIsAtLeast(48.dp)
    }

    @Test fun settingARuleKeepsEveryOtherLineAndTheStoredForm() {
        val text = "# mine\ncom.example.chat | ask\n* | allow"
        assertEquals("com.example.chat | never", ScreenRules.withRule(text, "com.example.chat", ScreenRules.Rule.NEVER).lines()[1])
        assertTrue("* | allow" in ScreenRules.withRule(text, "com.example.chat", ScreenRules.Rule.NEVER))
        assertEquals("* | allow", ScreenRules.without(text, "com.example.chat").lines().last())
        assertTrue(ScreenRules.problems(ScreenRules.withRule(text, "com.example.chat", ScreenRules.Rule.NEVER), setOf("com.example.chat")).isEmpty())
    }
}
