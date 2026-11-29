package com.past9.phoneaos

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.past9.phoneaos.ui.ChoiceCard
import com.past9.phoneaos.ui.MorphIconButton
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The shared controls every screen builds on (part B1 of the UI/UX remediation): a choice says whether it is the
 * chosen one and is a button, and a compact icon button still offers a full 48dp target.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SharedComponentsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun choiceCardExposesSelectedRoleAnd48dpTarget() {
        var tapped = 0
        rule.setContent {
            AppTheme(dark = false) {
                Surface(Modifier.fillMaxSize()) {
                    Column {
                        ChoiceCard(Icons.Rounded.Alarm, "Soft", "One short nudge, once", selected = true, onClick = { tapped++ })
                        ChoiceCard(Icons.Rounded.Alarm, "Alarm", "Keeps ringing until you open it", selected = false, onClick = {})
                    }
                }
            }
        }
        rule.waitForIdle()
        val chosen = rule.onNodeWithText("Soft")
        chosen.assertIsDisplayed()
        chosen.assertIsSelected()
        chosen.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        chosen.assertHeightIsAtLeast(48.dp)
        chosen.assertWidthIsAtLeast(48.dp)
        chosen.performClick()
        assertEquals(1, tapped)

        val other = rule.onNodeWithText("Alarm")
        other.assertIsNotSelected()
        other.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        other.assertHeightIsAtLeast(48.dp)
    }

    @Test fun morphIconButtonKeepsCompactVisualAnd48dpTarget() {
        var clicks = 0
        rule.setContent {
            AppTheme(dark = false) {
                MorphIconButton(onClick = { clicks++ }, size = 32.dp) { Text("32") }
            }
        }
        rule.waitForIdle()
        val button = rule.onAllNodes(hasClickAction()).onFirst()
        // The caller asked for a 32dp visual; the node that takes the tap is still a full Android target.
        button.assertHeightIsAtLeast(48.dp)
        button.assertWidthIsAtLeast(48.dp)
        // The compact content is drawn inside it, not blown up to the target.
        rule.onNodeWithText("32").assertIsDisplayed()
        button.performClick()
        assertEquals(1, clicks)
    }
}
