package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.contracts.ContractFixtures
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.RemoteStreamState
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.RemoteBrowserActions
import com.past9.phoneaos.ui.screens.RemoteBrowserControlState
import com.past9.phoneaos.ui.screens.RemoteBrowserParse
import com.past9.phoneaos.ui.screens.RemoteBrowserScreen
import com.past9.phoneaos.ui.screens.RemoteBrowserSessionSelection
import com.past9.phoneaos.ui.screens.RemoteBrowserState
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Remote browser session list restore and persisted selection. The route loads the server list off the main
 * thread; [RemoteBrowserSessionSelection] is the state/persistence layer it uses (only the session id is saved,
 * no grant), and the Compose tests pin how the restored list/selection renders.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class RemoteBrowserScreenTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var settings: SettingsStore

    @Before fun setUp() {
        settings = SettingsStore(ctx)
        settings.resetAll()
    }

    @After fun tearDown() {
        settings.resetAll()
    }

    private fun show(content: @Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun sessionsResponse(): JSONObject {
        val summary = ContractFixtures.load("browser_session_summary")
        val second = JSONObject(summary.toString()).put("id", "bs-2").put("site", "https://shop.test").put("status", "active")
        return JSONObject().put("sessions", JSONArray().put(summary).put(second))
    }

    @Test fun persistedSessionSelectionSurvivesASettingsReopenAndRestoresFromTheServerList() {
        val selection = RemoteBrowserSessionSelection(settings)
        selection.save("bs-1")

        // A new SettingsStore instance is what the screen gets after the process reopens.
        val reopened = RemoteBrowserSessionSelection(SettingsStore(ctx))
        assertEquals("bs-1", reopened.persistedId())
        val restored = reopened.resolve(sessionsResponse())
        assertEquals(listOf("bs-1", "bs-2"), restored.sessions.map { it.id })
        assertEquals("bs-1", restored.selectedId)
        assertEquals("https://example.test", restored.sessions.first().site)
        assertEquals("bs-1", reopened.persistedId())
    }

    @Test fun missingPersistedSessionIsClearedAndFallsBackToTheList() {
        val selection = RemoteBrowserSessionSelection(settings)
        selection.save("gone-session")
        val restored = selection.resolve(sessionsResponse())
        assertNull("a session gone from the server must not be reselected", restored.selectedId)
        assertEquals(2, restored.sessions.size)
        assertNull("the stale persisted id is cleared", selection.persistedId())
        assertNull(SettingsStore(ctx).remoteBrowserSelectedSession())
    }

    @Test fun selectingAndClosingASessionPersistsAndClearsTheSelection() {
        val selection = RemoteBrowserSessionSelection(settings)
        selection.save("bs-2")
        assertEquals("bs-2", RemoteBrowserSessionSelection(SettingsStore(ctx)).persistedId())
        selection.save(null)
        assertNull(RemoteBrowserSessionSelection(SettingsStore(ctx)).persistedId())
        selection.save("   ")
        assertNull(selection.persistedId())
    }

    @Test fun restoredServerSessionListIsShownImmediately() {
        val selection = RemoteBrowserSessionSelection(settings)
        selection.save("bs-1")
        val restored = selection.resolve(sessionsResponse())
        show {
            RemoteBrowserScreen(
                RemoteBrowserState(configured = true, loading = false, sessions = restored.sessions),
                RemoteBrowserActions(),
            )
        }
        rule.onNodeWithTag("remote-browser-list", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-session-bs-1", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-session-bs-2", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("https://example.test").assertExists()
        rule.onNodeWithText("https://shop.test").assertExists()
    }

    @Test fun persistedSessionIsReselectedIntoTheControlPanelWhenStillPresent() {
        val selection = RemoteBrowserSessionSelection(settings)
        selection.save("bs-1")
        val restored = selection.resolve(sessionsResponse())
        val live = RemoteStreamState.Live(readOnly = true, frame = null)
        show {
            RemoteBrowserScreen(
                RemoteBrowserState(
                    configured = true, loading = false, sessions = restored.sessions,
                    control = RemoteBrowserControlState(selectedId = restored.selectedId, stream = live),
                ),
                RemoteBrowserActions(),
            )
        }
        rule.onNodeWithTag("remote-browser-panel", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-list", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("remote-browser-badge", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("https://example.test").assertExists()
    }

    @Test fun stalePersistedSessionShowsTheListWithoutAPanel() {
        val selection = RemoteBrowserSessionSelection(settings)
        selection.save("gone-session")
        val restored = selection.resolve(sessionsResponse())
        assertNull(restored.selectedId)
        show {
            RemoteBrowserScreen(
                RemoteBrowserState(configured = true, loading = false, sessions = restored.sessions),
                RemoteBrowserActions(),
            )
        }
        rule.onNodeWithTag("remote-browser-list", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-panel", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun remoteBrowserParseReadsOptionalSessionFields() {
        val root = JSONObject().put("sessions", JSONArray()
            .put(JSONObject().put("id", "bs-1").put("site", "https://example.test").put("origin", "https://example.test")
                .put("profile", "default").put("status", "active").put("hasProfile", true)))
        val parsed = RemoteBrowserParse.sessions(root)
        assertEquals(1, parsed.size)
        assertTrue(parsed.single().hasProfile)
        assertEquals("default", parsed.single().profile)
    }
}
