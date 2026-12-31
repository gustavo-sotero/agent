package com.past9.phoneaos

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.calendar.MeetingCalendar
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.meetings.LocalSpeechEngine
import com.past9.phoneaos.meetings.LocalTranscribeOutcome
import com.past9.phoneaos.meetings.LocalTranscriptionUnavailable
import com.past9.phoneaos.meetings.MeetingLocalTranscribe
import com.past9.phoneaos.meetings.MeetingShare
import com.past9.phoneaos.meetings.MeetingTransfers
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.share.Prepared
import com.past9.phoneaos.share.ShareKind
import com.past9.phoneaos.share.ShareMeetingHandoff
import com.past9.phoneaos.tools.MeetingNotesUploadTool
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.triggers.EventInfo
import com.past9.phoneaos.ui.screens.MeetingSuggestionRunner
import com.past9.phoneaos.ui.screens.MeetingSuggestionView
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A7.3 meetings: consented multipart upload, approval decline, local fallback, calendar hook and share hook. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeetingA73Test {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    private class Ctx(private val answer: String?) : ToolContext {
        val asked = mutableListOf<String>()
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asked += question; return answer }
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer(); server.start()
    }

    @After fun tearDown() { server.shutdown() }

    private fun connect(flag: Boolean = true): ServerLink {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        return ServerLink(settings).also { if (flag) it.setFlag("meetings", true) }
    }

    private fun tempFile(name: String, content: String): File =
        File(ctx.cacheDir, "meeting-test-$name").also { it.writeText(content) }

    private fun event(id: Long = 7, title: String = "Planning", begin: Long = 1_800_100_000_000L) =
        EventInfo(id = id, title = title, begin = begin, end = begin + 3_600_000L, attendees = 2, online = false)

    @Test fun toolRejectsModelSuppliedFilePathAndMultipartUploads() = runBlocking {
        val link = connect()
        val file = tempFile("meeting-audio.m4a", "canary-audio-bytes")
        val out = MeetingNotesUploadTool(ServerRoute(link)).run(
            JSONObject().put("meeting_id", "mt1").put("consent", true).put("file_path", file.absolutePath)
                .put("consent_at", "2026-12-18T10:00:00Z"),
            Ctx("Approve"),
        )
        assertTrue(out.startsWith("unsupported_argument"))
        assertEquals(0, server.requestCount)
        assertNull(server.takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS))
    }

    @Test fun consentAndApprovalBlockUploadAndJsonTextPathStaysCompatible() = runBlocking {
        val link = connect()
        val route = ServerRoute(link)
        val tool = MeetingNotesUploadTool(route)
        val noConsent = tool.run(JSONObject().put("meeting_id", "mt1").put("consent", false).put("text", "notes"), Ctx("Approve"))
        assertTrue(noConsent.startsWith("consent_required"))
        val declined = tool.run(JSONObject().put("meeting_id", "mt1").put("consent", true).put("text", "notes"), Ctx("Decline"))
        assertTrue(declined.startsWith("policy_denied"))
        val noAnswer = tool.run(JSONObject().put("meeting_id", "mt1").put("consent", true).put("text", "notes"), Ctx(null))
        assertTrue(noAnswer.startsWith("approval_required"))
        assertEquals(0, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"media":{"id":"mm2","status":"ready"}}"""))
        val jsonOut = tool.run(JSONObject().put("meeting_id", "mt1").put("consent", true).put("file_id", "f1").put("text", "notes"), Ctx("Approve"))
        assertTrue(jsonOut, jsonOut.contains("mm2"))
        val req = server.takeRequest()
        assertEquals("/v1/meetings/mt1/notes", req.path)
        assertTrue(req.getHeader("Content-Type").orEmpty().startsWith("application/json"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("notes", body.getString("text"))
        assertTrue(body.getBoolean("consent"))

        val pathRejected = tool.run(JSONObject().put("meeting_id", "mt1").put("consent", true).put("file_path", "/tmp/missing.m4a"), Ctx("Approve"))
        assertTrue(pathRejected.startsWith("unsupported_argument"))
        assertEquals(0, server.requestCount - 1)
    }

    @Test fun textNotesUploadIsMultipartTextPlainWithConsentFields() = runBlocking {
        val link = connect()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"media":{"id":"mm3","status":"ready"}}"""))
        val out = MeetingTransfers.uploadTextNotes(ServerClient(), link.url!!, link.token!!, "mt1", "decided: ship", "2026-12-18T11:00:00Z", consent = true, tempDir = ctx.cacheDir)
        assertTrue(out.toString().contains("mm3"))
        val req = server.takeRequest()
        assertEquals("/v1/meetings/mt1/notes", req.path)
        assertTrue(req.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        assertTrue("text notes upload sends an Idempotency-Key", !req.getHeader("Idempotency-Key").isNullOrBlank())
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("name=\"file\""))
        assertTrue(body, body.contains("decided: ship"))
        assertTrue(body, body.contains("text/plain"))
        assertTrue(body, body.contains("name=\"consent\""))
        assertTrue(body, body.contains("name=\"consent_at\""))
        assertTrue(body, body.contains("2026-12-18T11:00:00Z"))

        // Missing consent is rejected in the helper before any network call.
        val before = server.requestCount
        val err = runCatching {
            MeetingTransfers.uploadTextNotes(ServerClient(), link.url!!, link.token!!, "mt1", "secret notes", "2026-12-18T11:00:00Z", consent = false, tempDir = ctx.cacheDir)
        }.exceptionOrNull()
        assertEquals("consent_required", (err as? com.past9.phoneaos.server.ServerException)?.code)
        assertEquals(before, server.requestCount)
        val fieldErr = runCatching { MeetingTransfers.multipartFields("2026-12-18T11:00:00Z", "audio/mp4", "a.m4a", consent = false) }.exceptionOrNull()
        assertEquals("consent_required", (fieldErr as? com.past9.phoneaos.server.ServerException)?.code)
    }

    @Test fun emptyRecordingStopDeletesCacheTemp() {
        val f = File(ctx.cacheDir, "meeting-recordings-empty-test.m4a").apply { writeText("") }
        val rec = com.past9.phoneaos.meetings.MeetingNotesUpload.Recording("m1", f)
        assertNull(rec.stop())
        assertFalse("empty recording temp must be deleted", f.exists())
    }

    @Test fun localTranscriptionNeedsConsentIsShortOnlyAndNeverInventsText() = runBlocking {
        val file = tempFile("local-note.m4a", "short-audio")
        assertEquals(LocalTranscribeOutcome.Failed("consent_required"), MeetingLocalTranscribe.transcribe(file, consent = false, engine = null))
        assertEquals(LocalTranscribeOutcome.Failed("local_transcription_unavailable"), MeetingLocalTranscribe.transcribe(file, consent = true, engine = null))
        val missing = object : LocalSpeechEngine { override suspend fun transcribe(file: File): String = throw LocalTranscriptionUnavailable() }
        assertEquals(LocalTranscribeOutcome.Failed("local_transcription_unavailable"), MeetingLocalTranscribe.transcribe(file, consent = true, engine = missing))
        assertEquals(LocalTranscribeOutcome.Failed("local_transcription_too_long"), MeetingLocalTranscribe.transcribe(file, consent = true, engine = null, durationMs = 120_000L))
        assertEquals(LocalTranscribeOutcome.Failed("local_transcription_too_long"), MeetingLocalTranscribe.transcribe(file, consent = true, engine = null, maxBytes = 1))
        val ok = object : LocalSpeechEngine { override suspend fun transcribe(file: File): String = "hello meeting" }
        assertEquals(LocalTranscribeOutcome.Ok("hello meeting"), MeetingLocalTranscribe.transcribe(file, consent = true, engine = ok))

        val link = connect()
        val tool = MeetingNotesUploadTool(ServerRoute(link))
        val rejected = tool.run(JSONObject().put("meeting_id", "mt1").put("consent", true)
            .put("file_path", file.absolutePath).put("local_transcribe", true), Ctx(null))
        assertTrue(rejected.startsWith("unsupported_argument"))
        assertFalse(rejected.contains("hello meeting"))
        assertEquals(0, server.requestCount)
    }

    @Test fun calendarHookNoOpsWhenOffAndPreparesBriefWhenOn() = runBlocking {
        val off = connect(flag = false)
        val ev = event()
        assertEquals(MeetingCalendar.HookResult.Disabled, MeetingCalendar.onEvent(settings, off, ev))
        assertEquals(0, server.requestCount)
        assertNull(MeetingCalendar.mappedMeetingId(settings, ev))

        val on = connect(flag = true)
        val briefJson = """{"citationsCount":1,"empty":false,"sections":{"people":[{"title":"Ada","text":"Met last week","citation":{"source":"app","kind":"people","title":"Ada"}}]}}"""
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"meeting":{"id":"mt9"}}"""))
        server.enqueue(MockResponse().setBody("""{"meeting":{"id":"mt9"},"brief":$briefJson}"""))
        val prepared = MeetingCalendar.onEvent(settings, on, ev)
        assertTrue(prepared is MeetingCalendar.HookResult.Prepared)
        val p = prepared as MeetingCalendar.HookResult.Prepared
        assertEquals("mt9", p.meetingId)
        assertEquals(1, p.brief?.optInt("citationsCount"))
        assertEquals("mt9", MeetingCalendar.mappedMeetingId(settings, ev))
        val create = server.takeRequest()
        assertEquals("POST", create.method); assertEquals("/v1/meetings", create.path)
        val createBody = JSONObject(create.body.readUtf8())
        assertEquals("Planning", createBody.getString("title"))
        assertEquals(com.past9.phoneaos.server.MeetingCalendarHook.keyFor(ev), createBody.getString("eventId"))
        assertTrue(createBody.get("attendees") is org.json.JSONArray)
        assertTrue(createBody.getString("startsAt").contains("T"))
        val prep = server.takeRequest()
        assertEquals("POST", prep.method); assertEquals("/v1/meetings/mt9/brief/prepare", prep.path)
        assertEquals(2, server.requestCount)

        assertEquals(MeetingCalendar.HookResult.Cached("mt9"), MeetingCalendar.onEvent(settings, on, ev))
        assertEquals(2, server.requestCount)

        val changed = ev.copy(title = "Planning v2")
        server.enqueue(MockResponse().setBody("""{"meeting":{"id":"mt9"}}"""))
        server.enqueue(MockResponse().setBody("""{"meeting":{"id":"mt9"},"brief":$briefJson}"""))
        assertTrue(MeetingCalendar.onEvent(settings, on, changed) is MeetingCalendar.HookResult.Prepared)
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method); assertEquals("/v1/meetings/mt9", patch.path)
        assertEquals("Planning v2", JSONObject(patch.body.readUtf8()).getString("title"))
        assertEquals("/v1/meetings/mt9/brief/prepare", server.takeRequest().path)

        // The legacy MeetingCalendar entry and MeetingCalendarHook share the same startsAt-qualified key and map:
        // after the legacy path prepared the event, the hook treats it as cached instead of creating a duplicate.
        val fake = com.past9.phoneaos.server.MeetingCalendarHook.FakeHookClient()
        val synced = com.past9.phoneaos.server.MeetingCalendarHook.sync(ctx, now = ev.begin - 60_000L, events = listOf(changed), client = fake)
        assertEquals(1, synced.cached)
        assertEquals(0, synced.synced)
        assertTrue(fake.bodies.isEmpty())
        assertEquals("mt9", MeetingCalendar.mappedMeetingId(settings, ev))

        // No server configured: no network and a local offline marker.
        settings.resetAll()
        val none = ServerLink(settings)
        assertFalse(MeetingCalendar.enabled(none))
        val offline = MeetingCalendar.prepForEvent(settings, none, ev)
        assertTrue(offline.offline); assertNull(offline.brief)
        assertEquals(0, server.requestCount - 4)
    }

    @Test fun calendarPrepReturnsBriefWhenEnabledAndOfflineWhenFlagOff() = runBlocking {
        val ev = event()
        val off = connect(flag = false)
        assertTrue(MeetingCalendar.prepForEvent(settings, off, ev).offline)
        assertEquals(0, server.requestCount)

        val on = connect(flag = true)
        val briefJson = """{"citationsCount":1,"empty":false,"sections":{"docs":[]}}"""
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"meeting":{"id":"mt8"}}"""))
        server.enqueue(MockResponse().setBody("""{"meeting":{"id":"mt8"},"brief":$briefJson}"""))
        val prep = MeetingCalendar.prepForEvent(settings, on, ev)
        assertFalse(prep.offline)
        assertEquals("mt8", prep.meetingId)
        assertNotNull(prep.brief)
        assertEquals(1, prep.brief?.optInt("citationsCount"))
        assertEquals("/v1/meetings", server.takeRequest().path)
        assertEquals("/v1/meetings/mt8/brief/prepare", server.takeRequest().path)
    }

    @Test fun shareHookOffersMeetingNotesOnlyWhenRelevantAndBuildsDraftWithoutUpload() {
        val audio = Prepared(ShareKind.AUDIO, "meeting.m4a", "/tmp/meeting.m4a", "audio/mp4", 1200)
        val image = Prepared(ShareKind.IMAGE, "photo.jpg", "/tmp/photo.jpg", "image/jpeg", 400)
        assertTrue(MeetingShare.offersMeetingNotes(true, true, listOf(audio), null))
        assertTrue(MeetingShare.offersMeetingNotes(true, true, emptyList(), "notes text"))
        assertFalse(MeetingShare.offersMeetingNotes(false, true, listOf(audio), null))
        assertFalse(MeetingShare.offersMeetingNotes(true, false, listOf(audio), null))
        assertFalse(MeetingShare.offersMeetingNotes(true, true, listOf(image), null))
        val draft = MeetingShare.draftFrom(listOf(audio), "raw", "Planning", "note")
        assertNotNull(draft)
        assertEquals("/tmp/meeting.m4a", draft!!.audioPath)
        assertEquals("meeting.m4a", draft.audioName)
        assertEquals("audio/mp4", draft.audioMime)
        assertTrue(draft.text!!.contains("Planning")); assertTrue(draft.text!!.contains("note"))
        val textOnly = MeetingShare.draftFrom(listOf(image), "just notes", null, null)
        assertEquals("just notes", textOnly?.text); assertNull(textOnly?.audioPath)
        MeetingShare.put(draft)
        assertEquals(draft, MeetingShare.takePending())
        assertNull(MeetingShare.takePending())
    }

    @Test fun shareExtraMeetingIdHandsDraftToMeetingScreenAndNeverUploadsBeforeConsent() = runBlocking {
        val intent = Intent().putExtra(MeetingShare.EXTRA_MEETING_ID, "mt-9")
        assertEquals("mt-9", ShareMeetingHandoff.meetingId(intent))
        assertNull(ShareMeetingHandoff.meetingId(Intent().putExtra(MeetingShare.EXTRA_MEETING_ID, "  ")))
        assertNull(ShareMeetingHandoff.meetingId(null))
        val audio = Prepared(ShareKind.AUDIO, "meeting.m4a", "/tmp/meeting.m4a", "audio/mp4", 1200)
        val draft = MeetingShare.draftFrom(listOf(audio), "raw notes", "Planning", "follow-up", "mt-9")
        assertNotNull(draft)
        assertEquals("mt-9", draft!!.meetingId)
        assertEquals("/tmp/meeting.m4a", draft.audioPath)
        assertTrue(draft.text!!.contains("Planning"))
        assertFalse("meeting-bound shares never auto-enqueue a background library upload", ShareMeetingHandoff.autoEnqueueLibrary(true))
        assertTrue(ShareMeetingHandoff.autoEnqueueLibrary(false))
        val target = ShareMeetingHandoff.openIntent(ctx)
        assertEquals("meetings", target.getStringExtra("open"))
        assertEquals(MainActivity::class.java.name, target.component?.className)

        val link = connect()
        assertEquals("no network on the handoff itself", 0, server.requestCount)
        MeetingShare.put(draft)
        assertEquals("mt-9", MeetingShare.takePending()?.meetingId)
        assertEquals(0, server.requestCount)

        // The consent checkbox is still required before MeetingTransfers will send anything.
        val err = runCatching {
            MeetingTransfers.uploadTextNotes(ServerClient(), link.url!!, link.token!!, "mt-9", "notes text", "2026-12-18T11:00:00Z", consent = false, tempDir = ctx.cacheDir)
        }.exceptionOrNull()
        assertEquals("consent_required", (err as? com.past9.phoneaos.server.ServerException)?.code)
        assertEquals(0, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"media":{"id":"mm-shared","status":"ready"}}"""))
        MeetingTransfers.uploadTextNotes(ServerClient(), link.url!!, link.token!!, "mt-9", "notes text", "2026-12-18T11:00:00Z", consent = true, tempDir = ctx.cacheDir)
        assertEquals(1, server.requestCount)
        val req = server.takeRequest()
        assertEquals("/v1/meetings/mt-9/notes", req.path)
        assertTrue(req.body.readUtf8().contains("notes text"))
    }

    @Test fun meetingSuggestionConfirmationGoesThroughPolicyGateBeforeWriting() = runBlocking {
        val db = AppDb.inMemory(ctx)
        try {
            val task = MeetingSuggestionView("s1", "task", "Send deck", "by Friday", "pending")
            val memory = MeetingSuggestionView("s2", "memory", "Budget decision", "Approved", "pending")
            PolicyStore(settings).save("""{"version":1,"rules":[{"id":"ask-task","scope":"global","tool":"task_add","decision":"ask"},{"id":"ask-memory","scope":"global","tool":"memory_save","decision":"ask"}]}""")

            val noAnswer = Ctx(null)
            assertTrue(MeetingSuggestionRunner.confirmTask(db, settings, task, noAnswer).contains("approval_required"))
            assertTrue("nothing written without an interactive approval", db.tasks().allTasks().isEmpty())
            assertTrue(noAnswer.asked.single().startsWith("APPROVAL|"))

            val declined = Ctx("Decline")
            assertTrue(MeetingSuggestionRunner.confirmTask(db, settings, task, declined).contains("policy_denied"))
            assertTrue("nothing written after decline", db.tasks().allTasks().isEmpty())

            val approved = Ctx("Approve")
            val taskResult = MeetingSuggestionRunner.confirmTask(db, settings, task, approved)
            assertTrue(taskResult, taskResult.startsWith("Task #"))
            assertEquals(1, approved.asked.size)
            assertTrue("policy card names the tool", approved.asked.single().contains("task_add"))
            val row = db.tasks().allTasks().single()
            assertEquals("Send deck", row.title)
            assertEquals("by Friday", row.notes)
            assertEquals("meeting", row.source)
            assertEquals("s1", row.sourceRef)

            val memNo = Ctx(null)
            assertTrue(MeetingSuggestionRunner.confirmMemory(db, settings, memory, memNo).contains("approval_required"))
            assertTrue(db.memory().list().isEmpty())
            val memDecline = Ctx("Decline")
            assertTrue(MeetingSuggestionRunner.confirmMemory(db, settings, memory, memDecline).contains("policy_denied"))
            assertTrue(db.memory().list().isEmpty())
            val memApprove = Ctx("Approve")
            val memResult = MeetingSuggestionRunner.confirmMemory(db, settings, memory, memApprove)
            assertTrue(memResult, memResult.startsWith("Saved page #"))
            val saved = db.memory().list().single()
            assertEquals("Budget decision", saved.title)
            assertEquals("Approved", saved.body)
            assertTrue(saved.topics.contains("meeting"))
        } finally {
            db.close()
        }
    }
}
