package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.checkout.CheckoutContacts
import com.past9.phoneaos.data.AgentSettings
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.meetings.MeetingSharedDraft
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.CalendarActions
import com.past9.phoneaos.ui.screens.CalendarMeetingPrep
import com.past9.phoneaos.ui.screens.CalendarScreen
import com.past9.phoneaos.ui.screens.CheckoutApprovalCard
import com.past9.phoneaos.ui.screens.CheckoutApprovalState
import com.past9.phoneaos.ui.screens.CheckoutTrackingCard
import com.past9.phoneaos.ui.screens.CheckoutTrackingState
import com.past9.phoneaos.ui.screens.MeetingActions
import com.past9.phoneaos.ui.screens.MeetingBriefItemView
import com.past9.phoneaos.ui.screens.MeetingCitationView
import com.past9.phoneaos.ui.screens.MeetingDetailView
import com.past9.phoneaos.ui.screens.MeetingParse
import com.past9.phoneaos.ui.screens.MeetingRowView
import com.past9.phoneaos.ui.screens.MeetingScreen
import com.past9.phoneaos.ui.screens.MeetingState
import com.past9.phoneaos.ui.screens.MeetingSuggestionView
import com.past9.phoneaos.server.RemoteStreamFrame
import com.past9.phoneaos.server.RemoteStreamState
import com.past9.phoneaos.ui.screens.RemoteBrowserActions
import com.past9.phoneaos.ui.screens.RemoteBrowserControlState
import com.past9.phoneaos.ui.screens.RemoteBrowserParse
import com.past9.phoneaos.ui.screens.RemoteBrowserScreen
import com.past9.phoneaos.ui.screens.RemoteBrowserSessionView
import com.past9.phoneaos.ui.screens.RemoteBrowserState
import com.past9.phoneaos.ui.screens.Row_
import com.past9.phoneaos.ui.screens.group
import com.past9.phoneaos.ui.screens.RoomAgentRow
import com.past9.phoneaos.ui.screens.RoomDetailView
import com.past9.phoneaos.ui.screens.RoomFileRow
import com.past9.phoneaos.ui.screens.RoomMessageRow
import com.past9.phoneaos.ui.screens.RoomRowView
import com.past9.phoneaos.ui.screens.RoomTaskRow
import com.past9.phoneaos.ui.screens.RoomsActions
import com.past9.phoneaos.ui.screens.RoomsParse
import com.past9.phoneaos.ui.screens.RoomsScreen
import com.past9.phoneaos.ui.screens.RoomsState
import com.past9.phoneaos.ui.screens.RuntimeInfo
import com.past9.phoneaos.ui.screens.SettingsActions
import com.past9.phoneaos.ui.screens.SettingsLines
import com.past9.phoneaos.ui.screens.SettingsScreen
import com.past9.phoneaos.ui.theme.AppTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A7 screens: meetings, rooms, remote browser, checkout approval card and their Settings rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class A7ScreensTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int, vararg args: Any): String = ctx.getString(id, *args)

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

    @Test fun settingsRowsForMeetingsRoomsRemoteBrowserAreDisabledWithoutServerAndOpenWithOne() {
        var meetings = 0; var rooms = 0; var remote = 0
        show {
            SettingsScreen(
                AgentSettings(onboarded = true, agentName = "Nova"), RuntimeInfo(false, 0, false, ""), "1.0",
                SettingsActions(onMeetings = { meetings++ }, onRooms = { rooms++ }, onRemoteBrowser = { remote++ }),
                lines = SettingsLines(serverConfigured = false, serverAddress = null, paused = false),
            )
        }
        val required = s(R.string.settings_server_required)
        listOf("server-meetings", "server-rooms", "server-remote-browser").forEach { key ->
            val node = rule.onNode(hasTestTag("settings-item-$key") and hasAnyDescendant(hasText(required)), useUnmergedTree = true)
            node.assertExists(); node.assertIsNotEnabled()
        }
        assertEquals(listOf(0, 0, 0), listOf(meetings, rooms, remote))
    }

    @Test fun settingsRowsOpenWhenConnected() {
        var meetings = 0; var rooms = 0; var remote = 0
        show {
            SettingsScreen(
                AgentSettings(onboarded = true, agentName = "Nova"), RuntimeInfo(false, 0, false, ""), "1.0",
                SettingsActions(onMeetings = { meetings++ }, onRooms = { rooms++ }, onRemoteBrowser = { remote++ }),
                lines = SettingsLines(serverConfigured = true, serverAddress = "https://srv.example", paused = false),
            )
        }
        rule.onNodeWithTag("settings-item-server-meetings", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-server-rooms", useUnmergedTree = true).assertIsEnabled().performClick()
        rule.onNodeWithTag("settings-item-server-remote-browser", useUnmergedTree = true).assertIsEnabled().performClick()
        assertEquals(listOf(1, 1, 1), listOf(meetings, rooms, remote))
    }

    @Test fun meetingScreenRefusesWithoutServer() {
        show { MeetingScreen(MeetingState(loading = false, configured = false), MeetingActions()) }
        rule.onNodeWithTag("server-disabled").assertExists()
        rule.onNodeWithText(s(R.string.server_disabled_body)).assertExists()
    }

    @Test fun meetingScreenShowsBriefCitationsMinutesSuggestionsAndConfirmsOnlyOnTap() {
        var task: MeetingSuggestionView? = null; var memory: MeetingSuggestionView? = null; var deleted: String? = null; var uploaded: Pair<String, String>? = null
        val detail = MeetingDetailView(
            id = "m1", title = "Planning", startsAt = "2026-12-18T10:00:00Z", status = "scheduled",
            briefItems = listOf(MeetingBriefItemView("people", "Invoice history", "Last email thread", "open",
                MeetingCitationView("gmail", "thread", "Invoice", "https://mail.example/t1"))),
            briefCitations = 1, briefEmpty = false, briefNote = "", briefPreparedAt = "2026-12-17T10:00:00Z",
            retentionDays = 30,
            suggestions = listOf(
                MeetingSuggestionView("s1", "task", "Send deck", "by Friday", "pending"),
                MeetingSuggestionView("s2", "memory", "Budget decision", "Approved", "pending"),
                MeetingSuggestionView("s3", "followup_draft", "Follow-up", "Thanks all", "pending"),
            ),
            transcript = "Alice: we agreed on the budget", transcriptStatus = "done",
            summaryText = "Budget was approved.", decisions = listOf("Budget approved"), commitments = listOf("Send deck"), questions = listOf("When?"),
        )
        show {
            MeetingScreen(MeetingState(configured = true, loading = false, selected = detail), MeetingActions(
                onConfirmTask = { task = it }, onConfirmMemory = { memory = it },
                onDeleteTranscript = { deleted = it }, onUploadNotes = { id, text, _ -> uploaded = id to text },
            ))
        }
        rule.onNodeWithText("Planning").assertExists()
        rule.onNodeWithText("Invoice history").assertExists()
        rule.onNodeWithText("https://mail.example/t1").assertExists()
        rule.onNodeWithText("Budget was approved.").assertExists()
        rule.onNodeWithText("Alice: we agreed on the budget").assertExists()
        rule.onNodeWithText(s(R.string.meetings_no_bot)).assertExists()
        rule.onNodeWithTag("meeting-confirm-task-s1").performClick()
        assertEquals("s1", task?.id)
        rule.onNodeWithTag("meeting-confirm-memory-s2").performClick()
        assertEquals("s2", memory?.id)
        rule.onNodeWithText(s(R.string.meetings_followup_not_sent)).assertExists()
        rule.onNodeWithTag("meeting-notes-upload").assertIsNotEnabled()
        rule.onNodeWithTag("meeting-notes-text").performTextInput("notes here")
        rule.onNodeWithTag("meeting-notes-consent").performClick()
        rule.onNodeWithTag("meeting-notes-upload").assertIsEnabled().performClick()
        assertEquals("m1" to "notes here", uploaded)
        rule.onNodeWithTag("meeting-delete-transcript").performClick()
        rule.onAllNodesWithText(s(R.string.meetings_delete_transcript)).onLast().performClick()
        assertEquals("m1", deleted)
    }

    @Test fun meetingScreenHasSearchableMinutesAudioPickerAndConsentGatedLocalFallback() {
        val detail = MeetingDetailView(
            id = "m1", title = "Planning", startsAt = "2026-12-18T10:00:00Z", status = "scheduled",
            briefItems = emptyList(), briefCitations = 0, briefEmpty = true, briefNote = "", briefPreparedAt = "",
            retentionDays = 30, suggestions = emptyList(),
            transcript = "Alice: budget approved\nBob: send deck", transcriptStatus = "done",
            summaryText = "Budget was approved.", decisions = listOf("Budget approved"), commitments = emptyList(), questions = emptyList(),
        )
        show {
            MeetingScreen(MeetingState(configured = true, loading = false, selected = detail,
                sharedDraft = MeetingSharedDraft(text = "shared note", audioPath = "/tmp/rec.m4a", audioName = "rec.m4a", audioMime = "audio/mp4")),
                MeetingActions())
        }
        rule.onNodeWithTag("meeting-minutes-search").performTextInput("send deck")
        rule.onNodeWithText("Bob: send deck").assertExists()
        rule.onNodeWithText("Budget was approved.").assertDoesNotExist()
        rule.onNodeWithTag("meeting-notes-pick-audio").assertExists()
        rule.onNodeWithTag("meeting-audio-upload").assertIsNotEnabled()
        rule.onNodeWithTag("meeting-local-transcribe").assertIsNotEnabled()
        rule.onNodeWithText(s(R.string.meetings_audio_selected, "rec.m4a")).assertExists()
        rule.onNodeWithTag("meeting-notes-consent").performClick()
        rule.onNodeWithTag("meeting-audio-upload").assertIsEnabled()
        rule.onNodeWithTag("meeting-local-transcribe").assertIsEnabled()
    }

    @Test fun meetingScreenShowsLocalTranscriptionUnavailableExplicitly() {
        val detail = MeetingDetailView(
            id = "m1", title = "Planning", startsAt = "", status = "scheduled",
            briefItems = emptyList(), briefCitations = 0, briefEmpty = true, briefNote = "", briefPreparedAt = "",
            retentionDays = 30, suggestions = emptyList(), transcript = "", transcriptStatus = "none",
            summaryText = "", decisions = emptyList(), commitments = emptyList(), questions = emptyList(),
        )
        show { MeetingScreen(MeetingState(configured = true, loading = false, selected = detail, error = "local_transcription_unavailable"), MeetingActions()) }
        rule.onNodeWithText("local_transcription_unavailable").assertExists()
    }

    @Test fun calendarDetailShowsCitedMeetingPrepCardAndOfflineNote() {
        val prep = CalendarMeetingPrep(
            title = "Planning",
            items = listOf(MeetingBriefItemView("people", "Invoice history", "Last email thread", "open",
                MeetingCitationView("gmail", "thread", "Invoice", "https://mail.example/t1"))),
            citations = 1, empty = false,
        )
        show {
            CalendarScreen(emptyList(), emptyList(), emptyMap(), java.time.DayOfWeek.MONDAY,
                CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                meetingPrep = prep)
        }
        rule.onNodeWithTag("calendar-meeting-prep").assertExists()
        rule.onNodeWithText("Invoice history").assertExists()
        rule.onNodeWithText("https://mail.example/t1").assertExists()
    }

    @Test fun calendarDetailShowsOfflineMeetingPrepNoteWithoutServer() {
        show {
            CalendarScreen(emptyList(), emptyList(), emptyMap(), java.time.DayOfWeek.MONDAY,
                CalendarActions(onBack = {}, onOpenTask = {}, onOpenHabit = {}, onNewTask = {}, onPlanDay = {}),
                meetingPrep = CalendarMeetingPrep("Planning", offline = true))
        }
        rule.onNodeWithTag("calendar-meeting-prep-offline", useUnmergedTree = true).assertExists()
        rule.onNodeWithText(s(R.string.meetings_offline_note)).assertExists()
    }

    @Test fun meetingParseKeepsOnlyCitedBriefItemsAndReadsSuggestions() {
        val root = JSONObject().put("meeting", JSONObject()
            .put("id", "m1").put("title", "Standup").put("retentionDays", 30)
            .put("brief", JSONObject().put("citationsCount", 1).put("empty", false)
                .put("sections", JSONObject().put("people", org.json.JSONArray()
                    .put(JSONObject().put("title", "Cited").put("text", "t").put("citation", JSONObject().put("source", "mail").put("kind", "thread").put("title", "T")))
                    .put(JSONObject().put("title", "Uncited").put("text", "u"))))))
        val summary = JSONObject().put("suggestions", org.json.JSONArray()
            .put(JSONObject().put("id", "s1").put("kind", "task").put("payload", JSONObject().put("title", "Do it"))))
        val d = MeetingParse.detail(root, summary, JSONObject().put("transcript", "hello").put("transcriptStatus", "done"))
        assertEquals(1, d.briefItems.size); assertEquals("Cited", d.briefItems.single().title)
        assertEquals("mail", d.briefItems.single().citation?.source)
        assertEquals(1, d.suggestions.size); assertEquals("Do it", d.suggestions.single().title)
        assertEquals(listOf("m1"), MeetingParse.rows(JSONObject().put("meetings", org.json.JSONArray().put(JSONObject().put("id", "m1").put("title", "x")))).map { it.id })
        val rows = MeetingParse.rows(JSONObject().put("meetings", org.json.JSONArray().put(JSONObject().put("id", "m1").put("title", "x"))))
        assertEquals("m1", rows.single().id)
    }

    @Test fun roomsScreenRefusesWithoutServer() {
        show { RoomsScreen(RoomsState(loading = false, configured = false), RoomsActions()) }
        rule.onNodeWithTag("server-disabled").assertExists()
    }

    @Test fun roomsScreenListsPausesResumesCancelsAndShowsDetail() {
        val room = RoomRowView("r1", "Launch", "Ship v1", "active", 2, 4, 5000, 1250, 3, 10, "2026-12-17T09:00:00Z")
        val pausedRoom = room.copy(id = "r2", title = "Paused room", status = "paused")
        var paused: String? = null; var resumed: String? = null; var cancelled: String? = null; var opened: String? = null
        show {
            RoomsScreen(RoomsState(configured = true, loading = false, rooms = listOf(room, pausedRoom)), RoomsActions(
                onOpen = { opened = it }, onPause = { paused = it }, onResume = { resumed = it }, onCancel = { cancelled = it },
            ))
        }
        rule.onNodeWithText("Launch").assertExists()
        rule.onNodeWithText(s(R.string.rooms_agents_cap, 2, 4)).assertExists()
        rule.onNodeWithText(s(R.string.rooms_cost_line, "12.50", "50.00", 3, 10)).assertExists()
        rule.onNodeWithTag("room-open-r1").performClick(); assertEquals("r1", opened)
        rule.onNodeWithTag("room-pause-r1").performClick(); assertEquals("r1", paused)
        rule.onNodeWithTag("room-resume-r2").performClick(); assertEquals("r2", resumed)
        rule.onNodeWithTag("room-cancel-r1").performClick()
        rule.onAllNodesWithText(s(R.string.rooms_cancel_confirm)).onLast().performClick()
        assertEquals("r1", cancelled)
    }

    @Test fun roomsDetailShowsAgentsRolesCostTasksMessagesAndFiles() {
        val room = RoomRowView("r1", "Launch", "Ship v1", "paused", 1, 4, 5000, 1250, 3, 10, "2026-12-17T09:00:00Z")
        val detail = RoomDetailView(room,
            agents = listOf(RoomAgentRow("a1", "Ada", "researcher", "idle", "model-x", "room", 300, 2)),
            tasks = listOf(RoomTaskRow("t1", "Draft spec", "a1", "doing", "Two pages")),
            messages = listOf(RoomMessageRow("msg1", "a1", "Spec draft ready", "2026-12-17T09:10:00Z")),
            files = listOf(RoomFileRow("spec.md", 2048, "a1")),
        )
        var resumed: String? = null; var cancelled: String? = null
        show { RoomsScreen(RoomsState(configured = true, loading = false, selected = detail), RoomsActions(onResume = { resumed = it }, onCancel = { cancelled = it })) }
        rule.onNodeWithText("Ada · researcher").assertExists()
        rule.onNodeWithText("Draft spec").assertExists()
        rule.onNodeWithText("Spec draft ready").assertExists()
        rule.onNodeWithText(s(R.string.rooms_file_line, "spec.md", 2048, "a1")).assertExists()
        rule.onNodeWithTag("room-detail-resume").performClick(); assertEquals("r1", resumed)
        rule.onNodeWithTag("room-detail-cancel").performClick()
        rule.onAllNodesWithText(s(R.string.rooms_cancel_confirm)).onLast().performClick()
        assertEquals("r1", cancelled)
        val selected = RoomsParse.detail(JSONObject()
            .put("room", JSONObject().put("id", "r1").put("title", "Launch").put("status", "active").put("maxAgents", 4))
            .put("agents", org.json.JSONArray().put(JSONObject().put("id", "a1").put("name", "Ada").put("role", "researcher").put("status", "idle")))
            .put("messages", org.json.JSONArray().put(JSONObject().put("id", "m1").put("text", "hi"))))
        assertNotNull(selected); assertEquals(1, selected!!.agents.size); assertEquals(1, selected.messages.size)
    }

    @Test fun remoteBrowserScreenRefusesWithoutServer() {
        show { RemoteBrowserScreen(RemoteBrowserState(loading = false, configured = false), RemoteBrowserActions()) }
        rule.onNodeWithTag("server-disabled").assertExists()
    }

    @Test fun remoteBrowserScreenListsAndForgetsSessions() {
        var forgotten: String? = null
        var opened: String? = null
        val session = RemoteBrowserSessionView("bs1", "https://example.test", "https://example.test", "default", "active", "2026-12-17T10:00:00Z", "2099-01-01T00:00:00Z", true)
        show { RemoteBrowserScreen(RemoteBrowserState(configured = true, loading = false, sessions = listOf(session)), RemoteBrowserActions(onForget = { forgotten = it }, onSelect = { opened = it })) }
        rule.onNodeWithText("https://example.test").assertExists()
        rule.onNodeWithText(s(R.string.remote_browser_status, "active", "default")).assertExists()
        rule.onNodeWithTag("remote-session-open-bs1").performClick()
        assertEquals("bs1", opened)
        rule.onNodeWithTag("remote-session-forget-bs1").performClick()
        rule.onAllNodesWithText(s(R.string.remote_browser_forget)).onLast().performClick()
        assertEquals("bs1", forgotten)
        val parsed = RemoteBrowserParse.sessions(JSONObject().put("sessions", org.json.JSONArray().put(JSONObject().put("id", "bs1").put("site", "https://x.test").put("status", "active"))))
        assertEquals("bs1", parsed.single().id)
    }

    @Test fun remoteBrowserScreenShowsReadOnlyBadgeAndLocksInputWithoutGrant() {
        val session = RemoteBrowserSessionView("bs1", "https://example.test", "https://example.test", "default", "active", "2026-12-17T10:00:00Z", "2099-01-01T00:00:00Z", true)
        var takeover: String? = null; var pauseAgent: String? = null
        val control = RemoteBrowserControlState(selectedId = "bs1", stream = RemoteStreamState.Live(readOnly = true, frame = null))
        show {
            RemoteBrowserScreen(
                RemoteBrowserState(configured = true, loading = false, sessions = listOf(session), control = control),
                RemoteBrowserActions(onTakeover = { takeover = it }, onPauseAgent = { pauseAgent = it }),
            )
        }
        rule.onNodeWithTag("remote-browser-panel", useUnmergedTree = true).assertExists()
        rule.onNodeWithText(s(R.string.remote_browser_badge_read_only)).assertExists()
        rule.onNodeWithText(s(R.string.remote_browser_connection, s(R.string.remote_browser_conn_live))).assertExists()
        rule.onNodeWithTag("remote-browser-no-frame", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-input-locked", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-input-text", useUnmergedTree = true).assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-send").assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-x").assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-y").assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-click", useUnmergedTree = true).assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-key", useUnmergedTree = true).assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-key-send").assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-scroll-delta").assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-scroll", useUnmergedTree = true).assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-takeover", useUnmergedTree = true).assertIsEnabled().performClick()
        assertEquals("bs1", takeover)
        rule.onNodeWithTag("remote-browser-pause", useUnmergedTree = true).performClick()
        assertEquals("bs1", pauseAgent)
        rule.onNodeWithTag("remote-browser-badge", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun remoteBrowserScreenShowsHumanControlFrameAndSendsGrantedInput() {
        val session = RemoteBrowserSessionView("bs1", "https://example.test", "https://example.test", "default", "active", "2026-12-17T10:00:00Z", "2030-01-01T00:00:00Z", true)
        val bmp = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.RED)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
        val jpeg = out.toByteArray()
        assertTrue("test frame must be a JPEG", jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte())
        val frame = RemoteStreamFrame(1234L, 4, 4, jpeg)
        val inputs = mutableListOf<JSONObject>()
        var released: String? = null; var resumed: String? = null
        val control = RemoteBrowserControlState(
            selectedId = "bs1", stream = RemoteStreamState.Live(readOnly = false, frame = frame),
            takeoverActive = true, paused = true,
        )
        show {
            RemoteBrowserScreen(
                RemoteBrowserState(configured = true, loading = false, sessions = listOf(session), control = control),
                RemoteBrowserActions(
                    onRelease = { released = it }, onResumeAgent = { resumed = it },
                    onInput = { inputs += JSONObject(it.toString()) },
                ),
            )
        }
        rule.onNodeWithText(s(R.string.remote_browser_badge_human)).assertExists()
        // Frame decoding runs off the main thread; wait for the bitmap before tapping it.
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag("remote-browser-frame"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("remote-browser-frame", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-input-locked", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("remote-browser-input-text", useUnmergedTree = true).assertIsEnabled().performTextInput("hi there")
        rule.onNodeWithTag("remote-browser-input-send").assertIsEnabled().performClick()
        assertEquals("type", inputs.last().getString("type")); assertEquals("hi there", inputs.last().getString("text"))

        rule.onNodeWithTag("remote-browser-input-x").performTextInput("10")
        rule.onNodeWithTag("remote-browser-input-y").performTextInput("20")
        rule.onNodeWithTag("remote-browser-input-click", useUnmergedTree = true).assertIsEnabled().performClick()
        assertEquals("click", inputs.last().getString("type"))
        assertEquals(3.0, inputs.last().getDouble("x"), 0.001); assertEquals(3.0, inputs.last().getDouble("y"), 0.001)

        rule.onNodeWithTag("remote-browser-input-key", useUnmergedTree = true).performTextInput("Enter")
        rule.onNodeWithTag("remote-browser-input-key-send").assertIsEnabled().performClick()
        assertEquals("key", inputs.last().getString("type")); assertEquals("Enter", inputs.last().getString("key"))

        rule.onNodeWithTag("remote-browser-input-scroll-delta").performTextInput("120")
        rule.onNodeWithTag("remote-browser-input-scroll", useUnmergedTree = true).assertIsEnabled().performClick()
        assertEquals("scroll", inputs.last().getString("type")); assertEquals(120.0, inputs.last().getDouble("deltaY"), 0.001)

        // Tapping the frame maps to a clamped pointer/click action with coordinates in frame space.
        rule.onNodeWithTag("remote-browser-frame", useUnmergedTree = true).performTouchInput { click(center) }
        rule.waitForIdle()
        val pointer = inputs.last()
        assertEquals("pointer", pointer.getString("type"))
        assertTrue(pointer.getBoolean("click"))
        assertTrue(pointer.getDouble("x") in 0.0..3.0)
        assertTrue(pointer.getDouble("y") in 0.0..3.0)

        rule.onNodeWithTag("remote-browser-release", useUnmergedTree = true).assertIsEnabled().performClick()
        assertEquals("bs1", released)
        rule.onNodeWithTag("remote-browser-resume", useUnmergedTree = true).performClick()
        assertEquals("bs1", resumed)
        rule.onNodeWithTag("remote-browser-takeover", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun remoteBrowserInputIsLockedWhenStreamIsClosedEvenIfGrantSeemsActive() {
        val session = RemoteBrowserSessionView("bs1", "https://example.test", "https://example.test", "default", "active", "2026-12-17T10:00:00Z", "2030-01-01T00:00:00Z", true)
        val stale = RemoteBrowserControlState(
            selectedId = "bs1", stream = RemoteStreamState.Closed(4408, "idle_timeout"), takeoverActive = true,
        )
        assertTrue(!stale.canInput)
        assertTrue(stale.readOnly)
        // The route resets takeover on close; the screen with that state shows retry and locks every input.
        val control = RemoteBrowserControlState(
            selectedId = "bs1", stream = RemoteStreamState.Closed(4408, "idle_timeout"), takeoverActive = false,
        )
        show {
            RemoteBrowserScreen(
                RemoteBrowserState(configured = true, loading = false, sessions = listOf(session), control = control),
                RemoteBrowserActions(),
            )
        }
        rule.onNodeWithText(s(R.string.remote_browser_badge_read_only)).assertExists()
        rule.onNodeWithTag("remote-browser-retry", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-input-locked", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-input-text", useUnmergedTree = true).assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-send").assertIsNotEnabled()
        rule.onNodeWithTag("remote-browser-input-click", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test fun remoteBrowserScreenShowsApprovalRequiredAndResponds() {
        val session = RemoteBrowserSessionView("bs1", "https://example.test", "https://example.test", "default", "active", null, null, false)
        val decisions = mutableListOf<Pair<String, Boolean>>()
        val control = RemoteBrowserControlState(selectedId = "bs1", approvalRequired = true, approvalId = "ap1", stream = RemoteStreamState.Live(readOnly = true, frame = null))
        show {
            RemoteBrowserScreen(
                RemoteBrowserState(configured = true, loading = false, sessions = listOf(session), control = control),
                RemoteBrowserActions(onRespondApproval = { id, ok -> decisions += id to ok }),
            )
        }
        rule.onNodeWithTag("remote-browser-approval-pending", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("remote-browser-approve", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("remote-browser-decline", useUnmergedTree = true).performClick()
        assertEquals(listOf("ap1" to true, "ap1" to false), decisions)
    }

    @Test fun checkoutApprovalCardShowsQuoteOutsideModelAndRequiresExplicitConfirm() {
        var approved = 0; var denied = 0
        val state = CheckoutApprovalState("co-1", "Loja X", 12990, "BRL", listOf("CafÃ©", "Bolo"))
        show { CheckoutApprovalCard(state, onApprove = { approved++ }, onDeny = { denied++ }) }
        rule.onNodeWithText("Loja X").assertExists()
        rule.onNodeWithText(s(R.string.checkout_total, "129.90 BRL")).assertExists()
        rule.onNodeWithText(s(R.string.checkout_items, "CafÃ©, Bolo")).assertExists()
        rule.onNodeWithTag("checkout-approve").performClick()
        rule.onNodeWithTag("checkout-deny").performClick()
        assertEquals(1, approved); assertEquals(1, denied)
        assertTrue(!state.canAutoSubmitPayment)
    }

    @Test fun checkoutApprovalCardBlockedAndManualPurchaseStates() {
        var confirmed = 0
        val state = CheckoutApprovalState("co-1", "Loja X", 12990, "BRL", listOf("CafÃ©"), stage = "MANUAL_PURCHASE")
        show { CheckoutApprovalCard(state, onConfirmManualPurchase = { confirmed++ }) }
        rule.onNodeWithText(s(R.string.checkout_manual_instruction)).assertExists()
        rule.onNodeWithTag("checkout-confirm-manual").performClick()
        assertEquals(1, confirmed)
    }

    @Test fun checkoutApprovalCardBlockedDisablesApprove() {
        val state = CheckoutApprovalState("co-1", "Loja X", 12990, "BRL", listOf("CafÃ©"), stage = "BLOCKED", blocked = "paused")
        show { CheckoutApprovalCard(state, onApprove = {}, onDeny = {}) }
        rule.onNodeWithTag("checkout-approve").assertIsNotEnabled()
        rule.onNodeWithText(s(R.string.checkout_blocked, "paused")).assertExists()
    }

    @Test fun checkoutCardMetaParsesOutsideModelAndReadOnlyChatCardHidesActions() {
        val meta = JSONObject().put("checkout_card", JSONObject()
            .put("id", "co-1").put("merchant", "Loja X").put("totalCents", 12990).put("currency", "BRL")
            .put("items", org.json.JSONArray().put("CafÃ©").put("Bolo")).put("stage", "AWAIT_APPROVAL"))
        val state = CheckoutApprovalState.fromCard(meta.getJSONObject("checkout_card"))
        assertNotNull(state)
        assertEquals("Loja X", state!!.merchant)
        assertEquals("129.90 BRL", state.totalLine)
        assertEquals(listOf("CafÃ©", "Bolo"), state.items)
        assertTrue(state.canApprove)
        assertTrue(!state.canAutoSubmitPayment)
        show { CheckoutApprovalCard(state, onApprove = null, onDeny = null) }
        rule.onNodeWithTag("checkout-approval").assertExists()
        rule.onNodeWithText("Loja X").assertExists()
        rule.onNodeWithText(s(R.string.checkout_total, "129.90 BRL")).assertExists()
        rule.onNodeWithText(s(R.string.checkout_items, "CafÃ©, Bolo")).assertExists()
        rule.onNodeWithText(s(R.string.checkout_no_card_storage)).assertExists()
        rule.onNodeWithTag("checkout-approve").assertDoesNotExist()
        rule.onNodeWithTag("checkout-deny").assertDoesNotExist()

        val blocked = JSONObject().put("id", "co-2").put("merchant", "Loja X").put("totalCents", 12990)
            .put("currency", "BRL").put("stage", "BLOCKED").put("blocked", "paused")
        val blockedState = CheckoutApprovalState.fromCard(blocked)!!
        assertTrue(!blockedState.canApprove)
        assertEquals("paused", blockedState.blocked)
    }

    @Test fun checkoutApprovalCardReadOnlyHidesApproveAndDeny() {
        val state = CheckoutApprovalState("co-1", "Loja X", 12990, "BRL", listOf("Café")).copy(readOnly = true)
        show { CheckoutApprovalCard(state, onApprove = {}, onDeny = {}) }
        rule.onNodeWithTag("checkout-approve").assertDoesNotExist()
        rule.onNodeWithTag("checkout-deny").assertDoesNotExist()
    }

    @Test fun checkoutManualCardReadOnlyShowsInstructionWithoutConfirmButton() {
        val card = JSONObject().put("id", "co-1").put("merchant", "Loja X").put("totalCents", 12990)
            .put("currency", "BRL").put("items", org.json.JSONArray().put("CafÃ©")).put("stage", "MANUAL_PURCHASE")
        val state = CheckoutApprovalState.fromCard(card)!!
        show { CheckoutApprovalCard(state, onApprove = null, onDeny = null, onConfirmManualPurchase = null) }
        rule.onNodeWithText(s(R.string.checkout_manual_instruction)).assertExists()
        rule.onNodeWithTag("checkout-confirm-manual").assertDoesNotExist()
    }

    @Test fun settingsHasOptionalEncryptedCheckoutContactRowAndForm() {
        show {
            SettingsScreen(
                AgentSettings(onboarded = true, agentName = "Nova"), RuntimeInfo(false, 0, false, ""), "1.0",
                SettingsActions(),
                lines = SettingsLines(serverConfigured = false, serverAddress = null, paused = false),
            )
        }
        val row = rule.onNodeWithTag("settings-item-checkout-contact", useUnmergedTree = true)
        row.assertExists().assertIsEnabled().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasTestTag("checkout-contact-name"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("checkout-contact-name", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("checkout-contact-address1", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("checkout-contact-postal", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("checkout-contact-country", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("checkout-contact-save").assertExists()
        rule.onNodeWithTag("checkout-contact-clear").assertExists()
        rule.onNodeWithText(s(R.string.checkout_no_card_storage)).assertExists()
        // No card fields exist in the form.
        listOf("checkout-contact-card", "checkout-contact-pan", "checkout-contact-cvv").forEach {
            rule.onNodeWithTag(it, useUnmergedTree = true).assertDoesNotExist()
        }
        rule.onNodeWithTag("checkout-contact-name", useUnmergedTree = true).performTextInput("Ana Silva")
        rule.onNodeWithTag("checkout-contact-email", useUnmergedTree = true).performTextInput("ana@example.test")
        rule.onNodeWithTag("checkout-contact-postal", useUnmergedTree = true).performTextInput("01000-000")
        rule.onNodeWithTag("checkout-contact-save").performClick()
        rule.waitForIdle()
        val saved = CheckoutContacts.load(SettingsStore(ctx))
        assertEquals("Ana Silva", saved.name)
        assertEquals("ana@example.test", saved.email)
        assertEquals("01000-000", saved.postalCode)
        CheckoutContacts.clear(SettingsStore(ctx))
    }

    @Test fun checkoutTrackingCardParsesMetaAndShowsSourceReceiptIds() {
        val tracking = JSONObject().put("source", "user_confirmed_manual_purchase").put("merchant", "Loja X")
            .put("totalMinor", 12990).put("currency", "BRL").put("capturedOrigin", "https://loja.example")
            .put("receiptId", "checkout-receipt-abc").put("guardianId", "lg-1").put("libraryItemId", "li-1")
        val meta = JSONObject().put("checkout_tracking", tracking)
        val state = CheckoutTrackingState.fromMeta(meta)!!
        assertEquals("Loja X", state.merchant)
        assertEquals("user_confirmed_manual_purchase", state.source)
        assertEquals("129.90 BRL", state.totalLine)
        val rows = group(listOf(com.past9.phoneaos.data.ChatItem(id = 7, kind = "notice", text = "Receipt saved", meta = meta.toString())))
        assertTrue(rows.single() is Row_.Single)
        show { CheckoutTrackingCard(state) }
        rule.onNodeWithTag("checkout-tracking").assertExists()
        rule.onNodeWithText("Loja X").assertExists()
        rule.onNodeWithText(s(R.string.checkout_tracking_source, "user_confirmed_manual_purchase")).assertExists()
        rule.onNodeWithText(s(R.string.checkout_tracking_origin, "https://loja.example")).assertExists()
        rule.onNodeWithText(s(R.string.checkout_total, "129.90 BRL")).assertExists()
    }

    @Test fun checkoutApprovalCardHandlesNewStagesAndChatCardIsNotReadOnly() {
        val awaiting = CheckoutApprovalState.fromCard(JSONObject().put("id", "co-1").put("merchant", "Loja X")
            .put("totalCents", 12990).put("currency", "BRL").put("items", org.json.JSONArray().put("CafÃ©"))
            .put("stage", "CAPTURED").put("origin", "https://loja.example"))!!
        assertTrue(awaiting.canApprove)
        assertTrue(!awaiting.readOnly)
        var approved = 0; var confirmed = 0
        show {
            androidx.compose.foundation.layout.Column {
                CheckoutApprovalCard(awaiting, onApprove = { approved++ }, onDeny = {}, onConfirmManualPurchase = { confirmed++ })
                CheckoutApprovalCard(awaiting.copy(stage = "AWAITING_MANUAL_PURCHASE"), onConfirmManualPurchase = { confirmed++ })
            }
        }
        rule.onNodeWithTag("checkout-approve").performClick()
        rule.onNodeWithTag("checkout-confirm-manual").performClick()
        assertEquals(1, approved); assertEquals(1, confirmed)
        val done = awaiting.copy(stage = "RECEIPT")
        assertTrue(done.isDone)
        assertTrue(!done.canConfirmManualPurchase)
    }

    @Test fun remoteBrowserInputRequiresLiveStreamAndActiveLocalTakeover() {
        val ready = RemoteStreamState.Live(readOnly = true, frame = null)
        val withoutTakeover = RemoteBrowserControlState(selectedId = "bs1", stream = ready, takeoverActive = false)
        assertTrue("stream without an active grant stays read-only", !withoutTakeover.canInput)
        assertTrue(withoutTakeover.readOnly)
        val withTakeover = RemoteBrowserControlState(selectedId = "bs1", stream = ready, takeoverActive = true)
        assertTrue("active grant unlocks input on the server's default read-only ready state", withTakeover.canInput)
        assertTrue("active grant is not read-only", !withTakeover.readOnly)
        val notLive = RemoteBrowserControlState(selectedId = "bs1", stream = RemoteStreamState.Idle, takeoverActive = true)
        assertTrue("no live stream means no input", !notLive.canInput)
    }
}

