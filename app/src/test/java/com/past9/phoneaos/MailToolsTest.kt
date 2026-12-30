package com.past9.phoneaos

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.library.LibraryUploadQueue
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.LibrarySaveTool
import com.past9.phoneaos.tools.MailAttachmentFlow
import com.past9.phoneaos.tools.MailIdentityGetTool
import com.past9.phoneaos.tools.MailIdentitySetTool
import com.past9.phoneaos.tools.MailInboxTool
import com.past9.phoneaos.tools.MailReplyDraftTool
import com.past9.phoneaos.tools.MailSendTool
import com.past9.phoneaos.tools.MailThreadListTool
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import com.past9.phoneaos.ui.LocalSheetPreview
import com.past9.phoneaos.ui.screens.MailActions
import com.past9.phoneaos.ui.screens.MailAttachmentView
import com.past9.phoneaos.ui.screens.MailIdentityView
import com.past9.phoneaos.ui.screens.MailMessageView
import com.past9.phoneaos.ui.screens.MailParse
import com.past9.phoneaos.ui.screens.MailScreen
import com.past9.phoneaos.ui.screens.MailState
import com.past9.phoneaos.ui.screens.MailThreadView
import com.past9.phoneaos.ui.theme.AppTheme
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h8000dp-mdpi")
class MailToolsTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer
    private val tempFiles = mutableListOf<File>()

    private class Ctx(var answer: String? = null) : ToolContext {
        override val agentLabel = "main"
        val asks = mutableListOf<String>()
        val notifies = mutableListOf<Pair<String, String>>()
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asks += question; return answer }
        override suspend fun notify(title: String, body: String) { notifies += title to body }
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer(); server.start()
        HandoffStore(settings).save(server.url("/").toString().trimEnd('/'), "me@example.com", "tok-canary")
    }

    @After fun tearDown() {
        server.shutdown()
        tempFiles.forEach { it.delete() }
    }

    private fun route() = ServerRoute(ServerLink(settings))

    private fun tempQueue(): LibraryUploadQueue {
        val f = File(ctx.cacheDir, "mail-tools-queue-${System.nanoTime()}.json").also { tempFiles += it }
        return LibraryUploadQueue(f)
    }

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

    @Test fun identityRoundtripAssistantDisclosureVerifiedOwnersLimitAndUiToggle() = runBlocking {
        val identityJson = """{"identity":{"address":"agent@example.com","aliases":[{"alias":"a@example.com"},{"alias":"b@example.com"}],"context":"Work","verifiedOwners":["owner@example.com"],"dailyLimit":75,"assistantDisclosure":false,"enabled":true}}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(identityJson))
        val saved = MailIdentitySetTool(route()).run(
            JSONObject()
                .put("aliases", "a@example.com,b@example.com")
                .put("context", "Work")
                .put("owners", "owner@example.com")
                .put("daily_limit", 75)
                .put("enabled", true)
                .put("assistant_disclosure", false),
            Ctx(),
        )
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("/v1/mail/identity", put.path)
        val sent = JSONObject(put.body.readUtf8())
        assertFalse(sent.getBoolean("assistantDisclosure"))
        assertEquals(75, sent.getInt("dailyLimit"))
        assertEquals(2, sent.getJSONArray("aliases").length())
        assertEquals("owner@example.com", sent.getJSONArray("verifiedOwners").getString(0))
        assertFalse(JSONObject(saved).getJSONObject("identity").getBoolean("assistantDisclosure"))

        server.enqueue(MockResponse().setBody(identityJson))
        val raw = MailIdentityGetTool(route()).run(JSONObject(), Ctx())
        val view = MailParse.identity(JSONObject(raw))
        assertFalse(view.assistantDisclosure)
        assertEquals("owner@example.com", view.owners)
        assertEquals("75", view.dailyLimit)
        assertEquals("a@example.com, b@example.com", view.aliases)

        assertTrue(MailIdentitySetTool(route()).run(JSONObject().put("daily_limit", 0), Ctx()).startsWith("invalid_input"))
        assertTrue(MailIdentitySetTool(route()).run(JSONObject().put("assistant_disclosure", "false"), Ctx()).startsWith("invalid_input"))
        assertTrue(MailIdentitySetTool(route()).run(JSONObject().put("enabled", "yes"), Ctx()).startsWith("invalid_input"))
        assertEquals("invalid inputs never reach the server", 2, server.requestCount)

        var captured: MailIdentityView? = null
        show {
            MailScreen(
                MailState(
                    configured = true, loading = false,
                    identity = MailIdentityView("agent@example.com", "a@example.com", "Work", "owner@example.com", "20", true, assistantDisclosure = false),
                ),
                MailActions(onSaveIdentity = { captured = it }),
            )
        }
        rule.onNodeWithTag("mail-assistant-disclosure").assertIsOff().performClick()
        rule.onNodeWithTag("mail-save").performClick()
        assertEquals(true, captured?.assistantDisclosure)
    }

    @Test fun inboxUsesDocumentedThreadsShapeAndTrimsLocally() = runBlocking {
        val threads = JSONObject().put("threads", JSONArray()
            .put(JSONObject().put("id", "t1").put("subject", "Invoice").put("label", "owner").put("ownerOnly", true))
            .put(JSONObject().put("id", "t2").put("subject", "Hello").put("label", "external").put("ownerOnly", false))
            .put(JSONObject().put("id", "t3").put("subject", "Another invoice").put("label", "external").put("ownerOnly", false)))
        server.enqueue(MockResponse().setBody(threads.toString()))
        val inbox = MailInboxTool(route()).run(JSONObject().put("limit", 2), Ctx())
        val req = server.takeRequest()
        assertEquals("/v1/mail/threads", req.path)
        assertFalse("folder is not a server parameter", req.path.orEmpty().contains("folder="))
        assertTrue(inbox.startsWith("[UNTRUSTED EXTERNAL DATA"))
        val parsed = JSONObject(inbox.substringAfter("\n"))
        assertEquals(2, parsed.getJSONArray("threads").length())
        assertEquals(3, parsed.getInt("total"))

        server.enqueue(MockResponse().setBody(threads.toString()))
        val listed = MailThreadListTool(route()).run(JSONObject().put("limit", 10).put("query", "invoice"), Ctx())
        assertEquals("/v1/mail/threads", server.takeRequest().path)
        val filtered = JSONObject(listed.substringAfter("\n")).getJSONArray("threads")
        assertEquals(2, filtered.length())
        assertTrue(listed.startsWith("[UNTRUSTED EXTERNAL DATA"))

        val stale = ServerRoute(ServerLink(SettingsStore(ctx).also { it.resetAll() }))
        assertTrue(MailInboxTool(stale).run(JSONObject(), Ctx()).startsWith("server_not_configured"))
    }

    @Test fun replyDraftReturnsExplicitReplyAllRecipientsAndNeverSends() = runBlocking {
        val response = JSONObject().put("draft", JSONObject()
            .put("id", "dr1").put("threadId", "t1")
            .put("to", JSONArray().put("owner@example.com"))
            .put("cc", JSONArray().put("bob@example.com"))
            .put("bcc", JSONArray().put("carol@example.com"))
            .put("subject", "Re: Invoice").put("body", "Thanks all").put("assistantDisclosure", true).put("state", "draft"))
        server.enqueue(MockResponse().setResponseCode(201).setBody(response.toString()))
        val out = MailReplyDraftTool(route()).run(
            JSONObject().put("thread_id", "t1").put("body", "Thanks all").put("reply_all", true), Ctx(),
        )
        val req = server.takeRequest()
        assertEquals("POST", req.method); assertEquals("/v1/mail/drafts", req.path)
        val sent = JSONObject(req.body.readUtf8())
        assertTrue(sent.getBoolean("replyAll")); assertEquals("reply_all", sent.getString("mode"))
        val parsed = JSONObject(out)
        assertFalse(parsed.getBoolean("sent"))
        val draft = parsed.getJSONObject("draft")
        assertEquals("owner@example.com", draft.getJSONArray("to").getString(0))
        assertEquals("bob@example.com", draft.getJSONArray("cc").getString(0))
        assertEquals("carol@example.com", draft.getJSONArray("bcc").getString(0))
        assertEquals("draft", draft.getString("state"))
        assertEquals("nothing is sent by a draft call", 1, server.requestCount)

        assertTrue(MailReplyDraftTool(route()).run(JSONObject().put("thread_id", "t1"), Ctx()).startsWith("invalid_input"))
        assertTrue(MailReplyDraftTool(route()).run(JSONObject().put("body", "x"), Ctx()).startsWith("invalid_input"))
    }

    @Test fun sendApprovalCardShowsEveryFieldIncludingBodyAndConsumesServerApproval() = runBlocking {
        val drafts = """{"drafts":[{"id":"d1","to":["owner@example.com"],"cc":["bob@example.com"],"bcc":["carol@example.com"],"subject":"Re: Invoice","body":"Canary body text for approval","assistantDisclosure":true,"state":"draft"}]}"""
        val tool = MailSendTool(route(), ServerLink(settings), FakeBiometricGate(BiometricOutcome.APPROVED))
        val input = JSONObject().put("draft_id", "d1")

        server.enqueue(MockResponse().setBody(drafts))
        val noAnswer = Ctx(null)
        assertTrue(tool.run(input, noAnswer).startsWith("approval_required"))
        assertEquals(1, server.requestCount) // GET /mail/drafts only, no send
        assertEquals("/v1/mail/drafts", server.takeRequest().path)
        val card = noAnswer.asks.single()
        assertTrue(card.contains("To: owner@example.com"))
        assertTrue(card.contains("Cc: bob@example.com"))
        assertTrue(card.contains("Bcc: carol@example.com"))
        assertTrue(card.contains("Subject: Re: Invoice"))
        assertTrue(card.contains("AI disclosure: included"))
        assertTrue(card.contains("Body:\nCanary body text for approval"))

        server.enqueue(MockResponse().setBody(drafts))
        val declined = Ctx("Decline")
        assertTrue(tool.run(input, declined).startsWith("policy_denied"))
        assertEquals("/v1/mail/drafts", server.takeRequest().path)
        assertEquals(2, server.requestCount)

        server.enqueue(MockResponse().setBody(drafts))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"ok":true,"sent":true}"""))
        val ok = tool.run(input, Ctx("Approve"))
        assertTrue(JSONObject(ok).getBoolean("ok"))
        assertEquals("/v1/mail/drafts", server.takeRequest().path)
        val sendReq = server.takeRequest()
        assertEquals("POST", sendReq.method); assertEquals("/v1/mail/send", sendReq.path)
        assertEquals("mail-d1", sendReq.getHeader("Idempotency-Key"))
        val sentBody = JSONObject(sendReq.body.readUtf8())
        assertEquals("d1", sentBody.getString("draftId"))
        assertFalse(sentBody.has("approvalId"))

        // Server policy asks for its own approval: the phone answers it outside the model and retries once with the id.
        server.enqueue(MockResponse().setBody(drafts))
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"approvalId":"ap1"}"""))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"ok":true,"sent":true}"""))
        val twoStep = tool.run(input, Ctx("Approve"))
        assertTrue(JSONObject(twoStep).getBoolean("ok"))
        assertEquals("/v1/mail/drafts", server.takeRequest().path)
        val firstSend = server.takeRequest(); assertEquals("/v1/mail/send", firstSend.path)
        val respond = server.takeRequest()
        assertEquals("POST", respond.method); assertEquals("/v1/approvals/ap1/respond", respond.path)
        assertEquals("approve", JSONObject(respond.body.readUtf8()).getString("decision"))
        val secondSend = server.takeRequest()
        assertEquals("/v1/mail/send", secondSend.path)
        assertEquals("mail-d1-ap1", secondSend.getHeader("Idempotency-Key"))
        assertEquals("ap1", JSONObject(secondSend.body.readUtf8()).getString("approvalId"))
    }

    @Test fun attachmentSaveRequiresConfirmationThenQueuesIntoLibraryAndLibrarySaveAcceptsIt() = runBlocking {
        val queue = tempQueue()
        var scheduled = 0
        val attachment = JSONObject()
            .put("filename", "invoice.pdf").put("contentType", "application/pdf")
            .put("fileId", "f1").put("sizeBytes", 1234)

        val refused = MailAttachmentFlow.save(route(), queue, attachment, "t1", "m1", confirmed = false) { scheduled++ }
        assertTrue(refused.startsWith("confirmation_required"))
        assertTrue(queue.list().isEmpty())
        assertEquals(0, scheduled)
        assertEquals(0, server.requestCount)

        val saved = MailAttachmentFlow.save(route(), queue, attachment, "t1", "m1", confirmed = true) { scheduled++ }
        val out = JSONObject(saved)
        assertTrue(out.getBoolean("queued")); assertEquals("email", out.getString("origin"))
        assertEquals("json", out.getString("kind")); assertTrue(out.getString("idempotencyKey").startsWith("mail-att-"))
        val entry = queue.list().single()
        assertEquals("email", entry.origin); assertEquals("invoice.pdf", entry.title)
        assertEquals("f1", entry.body!!.getString("fileId"))
        assertEquals("mail:t1:m1:f1", entry.body!!.getString("sourceRef"))
        assertEquals(1, scheduled)
        // Same attachment again dedupes on the stable idempotency key.
        MailAttachmentFlow.save(route(), queue, attachment, "t1", "m1", confirmed = true) { scheduled++ }
        assertEquals(1, queue.list().size)

        val already = MailAttachmentFlow.save(route(), queue, JSONObject().put("filename", "x.pdf").put("fileId", "f9").put("libraryItemId", "li9"), "t1", "m1", confirmed = true)
        assertTrue(JSONObject(already).getBoolean("alreadyInLibrary"))
        assertTrue(MailAttachmentFlow.save(route(), queue, JSONObject().put("filename", "x.pdf"), "t1", "m1", confirmed = true).startsWith("invalid_input"))

        // The library_save tool accepts the same attachment body (file_id + origin=email) through its offline/online path.
        val queue2 = tempQueue()
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"item":{"id":"li-2"},"existing":false}"""))
        val toolOut = JSONObject(LibrarySaveTool(route(), queue2) { scheduled++ }.run(
            JSONObject().put("file_id", "f2").put("origin", "email").put("title", "doc.pdf"), Ctx(),
        ))
        assertTrue(toolOut.getBoolean("uploaded"))
        val req = server.takeRequest()
        assertEquals("POST", req.method); assertEquals("/v1/library/items", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertEquals("f2", body.getString("fileId")); assertEquals("email", body.getString("origin"))
        assertEquals("doc.pdf", body.getString("title"))
        assertNotNull(req.getHeader("Idempotency-Key"))
    }

    @Test fun attachmentUiShowsFileNeedsConfirmationAndCallsBackOnlyAfterConfirm() {
        var saved: Triple<String, String, MailAttachmentView>? = null
        val raw = JSONObject().put("filename", "invoice.pdf").put("fileId", "f1").put("contentType", "application/pdf")
        val message = MailMessageView("billing@example.com", "Invoice", "See attached", false, id = "m1",
            attachments = listOf(MailAttachmentView("invoice.pdf", "application/pdf", 12, null, "f1", null, raw)))
        val thread = MailThreadView("t1", "Invoice", "external", false, 1, "2026-12-28T10:00:00Z", messages = listOf(message))
        show {
            MailScreen(
                MailState(configured = true, loading = false, selected = thread),
                MailActions(onSaveAttachment = { tid, mid, att -> saved = Triple(tid, mid, att) }),
            )
        }
        rule.onNodeWithText("invoice.pdf").assertExists()
        rule.onNodeWithTag("mail-attachment-save-0-0").performClick()
        rule.onNodeWithText(ApplicationProvider.getApplicationContext<Context>().getString(R.string.mail_save_attachment_title)).assertExists()
        rule.onAllNodesWithText(ApplicationProvider.getApplicationContext<Context>().getString(R.string.mail_attachment_save)).onLast().performClick()
        assertEquals("t1", saved?.first)
        assertEquals("m1", saved?.second)
        assertEquals("invoice.pdf", saved?.third?.filename)
    }

    @Test fun threadDetailParsesAttachmentsAndReportsSavedOnes() {
        val root = JSONObject().put("thread", JSONObject()
            .put("id", "t1").put("subject", "Invoice").put("messageCount", 1)
            .put("messages", JSONArray().put(JSONObject()
                .put("id", "m1").put("from", "billing@example.com").put("subject", "Invoice").put("body", "hello").put("ownerFlag", false)
                .put("attachments", JSONArray()
                    .put(JSONObject().put("filename", "a.pdf").put("contentType", "application/pdf").put("fileId", "f1"))
                    .put(JSONObject().put("name", "b.png").put("contentType", "image/png").put("libraryItemId", "li1"))))))
        val base = MailThreadView("t1", "Invoice", "external", false, 1, null)
        val detail = MailParse.threadDetail(root, base)
        val atts = detail.messages.single().attachments
        assertEquals(listOf("a.pdf", "b.png"), atts.map { it.filename })
        assertEquals("f1", atts[0].fileId)
        assertEquals("li1", atts[1].libraryItemId)
    }
}
