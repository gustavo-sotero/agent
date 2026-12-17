package com.past9.phoneaos

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.github.takahirom.roborazzi.captureRoboImage
import com.past9.phoneaos.data.AgentProfile
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.AgentTeamActions
import com.past9.phoneaos.ui.screens.AgentsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The named agent team screen: fields render, toggle and edit/save/delete work (light and dark). */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
class AgentsScreenTest(private val dark: Boolean) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }
    @get:Rule val rule = createComposeRule()
    private val agent = AgentProfile("p1", "Researcher", emptyList(), "", "mint", role = "Scout",
        instructions = "Always cite sources.", memoryScope = "work", model = "claude-haiku-4-5", avatar = "R", enabled = true)

    private fun show(actions: AgentTeamActions) {
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        AgentsScreen(listOf(agent), emptyList(), actions)
                    }
                }
            }
        }
    }

    @Test fun rendersTeamAndTogglesOff() {
        var toggled: Pair<AgentProfile, Boolean>? = null
        show(AgentTeamActions(onToggle = { p, on -> toggled = p to on }))
        rule.onNodeWithText("Researcher").assertExists()
        rule.onNodeWithText("Scout", substring = true).assertExists()
        rule.onNodeWithText("Always cite sources.").assertExists()
        rule.onNodeWithText("work", substring = true).assertExists()
        rule.onNodeWithTag("agent-toggle-p1").performClick()
        assertEquals("p1", toggled?.first?.id)
        assertEquals(false, toggled?.second)
        File("build/audit/390").mkdirs()
        rule.onRoot().captureRoboImage(File("build/audit/390/agents-screen-${if (dark) "dark" else "light"}.png").path)
    }

    @Test fun editsAndSavesFields() {
        var saved: AgentProfile? = null; var deleted: String? = null
        show(AgentTeamActions(onSave = { saved = it }, onDelete = { deleted = it }))
        rule.onNodeWithTag("agent-row-p1").performClick()
        rule.onNodeWithTag("agent-role").performScrollTo().performTextClearance()
        rule.onNodeWithTag("agent-role").performTextInput("Analyst")
        rule.onNodeWithTag("agent-save").performScrollTo().performClick()
        assertEquals("Analyst", saved?.role)
        assertEquals("Always cite sources.", saved?.instructions)
        assertEquals("work", saved?.memoryScope)
        assertEquals("claude-haiku-4-5", saved?.model)
        assertEquals("R", saved?.avatar)

        rule.onNodeWithTag("agent-row-p1").performClick()
        rule.onNodeWithTag("agent-delete").performScrollTo().performClick()
        assertEquals("p1", deleted)
    }

    @Test fun addsNewAgent() {
        var added: AgentProfile? = null
        show(AgentTeamActions(onAdd = { added = it }))
        rule.onNodeWithTag("agents-add").performClick()
        rule.onNodeWithTag("agent-name").performScrollTo().performTextInput("Researcher")
        rule.onNodeWithTag("agent-role").performScrollTo().performTextInput("Scout")
        rule.onNodeWithTag("agent-instructions").performScrollTo().performTextInput("Cite sources.")
        rule.onNodeWithTag("agent-memory-scope").performScrollTo().performTextClearance()
        rule.onNodeWithTag("agent-memory-scope").performTextInput("work")
        rule.onNodeWithTag("agent-model").performScrollTo().performTextInput("haiku")
        rule.onNodeWithTag("agent-avatar").performScrollTo().performTextInput("R")
        rule.onNodeWithTag("agent-save").performScrollTo().performClick()
        assertEquals("Researcher", added?.name)
        assertEquals("Scout", added?.role)
        assertEquals("Cite sources.", added?.instructions)
        assertEquals("work", added?.memoryScope)
        assertEquals("haiku", added?.model)
        assertEquals("R", added?.avatar)
        assertTrue(added?.enabled == true)
    }

    @Test fun turnsAgentBackOn() {
        var toggled: Pair<AgentProfile, Boolean>? = null
        val off = agent.copy(enabled = false)
        rule.setContent {
            AppTheme(dark = dark) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        AgentsScreen(listOf(off), emptyList(), AgentTeamActions(onToggle = { p, on -> toggled = p to on }))
                    }
                }
            }
        }
        rule.onNodeWithTag("agent-toggle-p1").performClick()
        assertEquals(true, toggled?.second)
        assertFalse(toggled == null)
    }
}
