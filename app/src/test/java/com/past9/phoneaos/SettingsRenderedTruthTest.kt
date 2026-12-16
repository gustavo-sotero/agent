package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.SettingsGuide
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.SubKind
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsCatalog
import com.past9.phoneaos.ui.screens.SettingsLines
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The rendered Settings screen uses the same localized row titles SettingsCatalog reports to open_settings,
 * in English and pt-BR, across both API-key and subscription modes with an installed runtime.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class SettingsRenderedTruthTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun checkRenderedRows() {
        val runtime = RuntimeInfo(available = true, installedBytes = 5_000_000L, signedIn = false, note = "Ready")
        val api = AgentSettings(mode = PowerMode.API_KEY, agentName = "Nova", subKind = SubKind.OPENCODE)
        val sub = AgentSettings(mode = PowerMode.SUBSCRIPTION, agentName = "Nova", subKind = SubKind.OPENCODE)
        val state = mutableStateOf(api)
        val screens = mutableStateOf(false)
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        SettingsScreen(state.value, runtime, "1.0", SettingsActions(), lines = SettingsLines(screensOn = screens.value))
                    }
                }
            }
        }
        rule.waitForIdle()
        val keys = SettingsGuide.sections.flatMap { s -> s.settings.map { it.key } }
        fun assertMode(mode: AgentSettings) {
            val visible = keys.filter { SettingsCatalog.rowVisible(it, mode, runtime.installedBytes, screens.value) }
            assertTrue("expected rows to render", visible.isNotEmpty())
            visible.forEach { key ->
                val expected = SettingsCatalog.rowTitle(ctx, key, mode)
                assertTrue("missing catalog title for $key", !expected.isNullOrBlank())
                val tag = "settings-item-$key"
                // Tall viewport puts every row in composition; fall back to scroll if a device clip leaves it off-screen.
                runCatching { rule.onNodeWithTag("settings-list").performScrollToNode(hasTestTag(tag)) }
                rule.onNode(hasTestTag(tag) and hasAnyDescendant(hasText(expected!!)), useUnmergedTree = true).assertExists()
            }
            val hidden = keys - visible.toSet()
            hidden.forEach { key ->
                assertTrue("hidden row rendered: $key", rule.onAllNodes(hasTestTag("settings-item-$key")).fetchSemanticsNodes().isEmpty())
            }
        }
        assertMode(api)
        rule.runOnIdle { screens.value = true }
        rule.waitForIdle()
        assertMode(api)
        rule.runOnIdle { state.value = sub }
        rule.waitForIdle()
        assertMode(sub)
        rule.runOnIdle { screens.value = false }
        rule.waitForIdle()
        assertMode(sub)
    }

    @Test fun englishRowsMatchCatalogTitlesInBothModes() {
        checkRenderedRows()
    }

    @Test
    @Config(qualifiers = "pt-rBR-w411dp-h8000dp-mdpi")
    fun ptBrRowsMatchCatalogTitlesInBothModes() {
        checkRenderedRows()
    }
}
