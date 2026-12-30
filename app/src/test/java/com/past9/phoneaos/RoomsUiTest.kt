package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.meetings.MeetingSharedDraft
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.RoomAgentRow
import com.past9.phoneaos.ui.screens.MeetingActions
import com.past9.phoneaos.ui.screens.MeetingDetailView
import com.past9.phoneaos.ui.screens.MeetingScreen
import com.past9.phoneaos.ui.screens.MeetingState
import com.past9.phoneaos.ui.screens.RoomsActions
import com.past9.phoneaos.ui.screens.RoomsParse
import com.past9.phoneaos.ui.screens.RoomsScreen
import com.past9.phoneaos.ui.screens.RoomsState
import com.past9.phoneaos.ui.screens.VaultActions
import com.past9.phoneaos.ui.screens.VaultMetaView
import com.past9.phoneaos.ui.screens.VaultParse
import com.past9.phoneaos.ui.screens.VaultScreen
import com.past9.phoneaos.ui.screens.VaultState
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A7.3/A7.4 UI gates: meeting shared draft consent and rooms surface behavior. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class RoomsUiTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            AppTheme(dark = false) {
                CompositionLocalProvider(LocalSheetPreview provides true) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { content() }
                }
            }
        }
        rule.waitForIdle()
    }

    private val detail = MeetingDetailView(
        id = "m1", title = "Planning", startsAt = "2026-12-18T10:00:00Z", status = "scheduled",
        briefItems = emptyList(), briefCitations = 0, briefEmpty = true, briefNote = "", briefPreparedAt = "",
        retentionDays = 30, suggestions = emptyList(), transcript = "", transcriptStatus = "none",
        summaryText = "", decisions = emptyList(), commitments = emptyList(), questions = emptyList(),
    )

    @Test fun sharedMeetingDraftShowsTextAndStaysDisabledUntilVisibleConsent() {
        var uploaded: Triple<String, String, Boolean>? = null
        show {
            MeetingScreen(
                MeetingState(configured = true, loading = false, selected = detail,
                    sharedDraft = MeetingSharedDraft(text = "shared meeting notes", meetingId = "m1")),
                MeetingActions(onUploadNotes = { id, text, consent -> uploaded = Triple(id, text, consent) }),
            )
        }
        rule.onNodeWithTag("meeting-notes-upload").assertIsNotEnabled()
        rule.onNodeWithTag("meeting-notes-consent").performClick()
        rule.onNodeWithTag("meeting-notes-upload").assertIsEnabled().performClick()
        assertEquals(Triple("m1", "shared meeting notes", true), uploaded)
    }

    @Test fun sharedMeetingDraftAudioAlsoRequiresConsent() {
        var uploaded: Pair<String, String>? = null
        show {
            MeetingScreen(
                MeetingState(configured = true, loading = false, selected = detail,
                    sharedDraft = MeetingSharedDraft(text = null, audioPath = "/tmp/shared.m4a", audioName = "shared.m4a", audioMime = "audio/mp4", meetingId = "m1")),
                MeetingActions(onUploadNotes = { id, text, _ -> uploaded = id to text }),
            )
        }
        rule.onNodeWithTag("meeting-notes-upload").assertIsNotEnabled()
        rule.onNodeWithTag("meeting-audio-upload").assertIsNotEnabled()
        rule.onNodeWithTag("meeting-notes-consent").performClick()
        rule.onNodeWithTag("meeting-audio-upload").assertIsEnabled()
    }

    @Test fun roomsSummaryFixtureAndServerVaultMetadataRevokeSurface() {
        val fixture = com.past9.phoneaos.contracts.ContractFixtures.load("room_summary")
        val room = RoomsParse.room(fixture)
        assertEquals("room-1", room.id)
        assertEquals(3, room.agentCount)
        assertEquals(4, room.maxAgents)

        val parsed = VaultParse.items(JSONObject().put("items", org.json.JSONArray().put(JSONObject()
            .put("id", "sv1").put("label", "Bank").put("origin", "https://bank.example").put("kind", "login")
            .put("secret", "server-secret-canary"))))
        assertEquals(1, parsed.size)
        assertEquals("sv1", parsed.single().id)
        assertFalse(parsed.toString().contains("server-secret-canary"))
        var revoked: String? = null
        var added: List<String>? = null
        show {
            VaultScreen(
                VaultState(
                    local = listOf(VaultMetaView("v1", "Mail login", "https://mail.example", "login", true)),
                    serverConfigured = true, loading = false,
                    server = listOf(VaultMetaView("sv1", "Bank", "https://bank.example", "login", false)),
                ),
                VaultActions(onAdd = { l, o, k, s -> added = listOf(l, o, k, s) }, onRevokeServer = { revoked = it }),
                gate = com.past9.phoneaos.vaultgate.FakeBiometricGate(),
            )
        }
        rule.onNodeWithText("Bank").assertExists()
        rule.onNodeWithTag("vault-server-delete-sv1").performClick()
        assertEquals("sv1", revoked)
        rule.onNodeWithTag("vault-add").performClick()
        rule.onNodeWithTag("vault-add-label").performTextInput("Shop")
        rule.onNodeWithTag("vault-add-origin").performTextInput("https://shop.example")
        rule.onNodeWithTag("vault-add-secret").performTextInput("local-secret")
        rule.onNodeWithTag("vault-add-consent").performClick()
        rule.onNodeWithTag("vault-add-save").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Shop", "https://shop.example", "login", "local-secret"), added)
    }
}
