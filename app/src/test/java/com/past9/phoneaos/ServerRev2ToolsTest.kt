package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.LibrarySearchTool
import com.past9.phoneaos.tools.MailSendTool
import com.past9.phoneaos.tools.MeetingNotesUploadTool
import com.past9.phoneaos.tools.ServerRev2Tools
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.VaultFillTool
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerRev2ToolsTest {
    private lateinit var settings: SettingsStore
    private class Ctx(private val answer: String?) : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = answer
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() { settings = SettingsStore(ApplicationProvider.getApplicationContext()); settings.resetAll() }

    @Test fun noServerMeansNoServerToolsAndStaleCallsRefuseHonestly() = runBlocking {
        val link = ServerLink(settings)
        assertTrue(ServerRev2Tools.all(link).isEmpty())
        val route = ServerRoute(link)
        val r = LibrarySearchTool(route).run(JSONObject().put("query", "x"), Ctx(null))
        assertTrue(r.startsWith("server_not_configured"))
        assertEquals(30, ServerRev2Tools.names.size)
        assertEquals(listOf(
            "mail_identity_get", "mail_identity_set", "mail_thread_list", "mail_thread_get", "mail_reply_draft", "mail_inbox", "mail_send",
            "mail_draft_list", "mail_draft_cancel",
            "library_save", "library_search", "library_get", "library_share", "library_delete", "library_share_list", "library_share_revoke",
            "watch_topic_create", "watch_topic_list", "watch_topic_pause", "watch_topic_delete", "watch_topic_evidence",
            "receipt_list", "receipt_get", "subscription_list", "subscription_update", "subscription_cancel", "subscription_dispute",
            "obligation_list", "obligation_ack", "obligation_snooze",
        ), ServerRev2Tools.names)
        assertEquals(30, ServerRev2Tools.names.toSet().size)
    }

    @Test fun advancedFamiliesStayOffUntilTheirFlagIsEnabled() {
        HandoffStore(settings).save("http://127.0.0.1:9", "a@b.c", "tok")
        val link = ServerLink(settings)
        val local = LocalVault(settings)
        val names = ServerRev2Tools.advanced(link, local).map { it.spec.name }.toSet()
        assertTrue(names.none { it.startsWith("connection_") || it.startsWith("meeting_") || it.startsWith("room_") || it.startsWith("browser_session_") })
        assertTrue("vault_item_list" in names)
        link.setFlag("connections", true)
        link.setFlag("meetings", true)
        link.setFlag("rooms", true)
        link.setFlag("remote_browser", true)
        val opened = ServerRev2Tools.advanced(link, local).map { it.spec.name }.toSet()
        assertTrue("connection_list" in opened)
        assertTrue("meeting_brief_prepare" in opened)
        assertTrue("room_list" in opened)
        assertTrue("browser_session_list" in opened)
    }

    @Test fun libraryDeleteNeedsExplicitApproval() = runBlocking {
        HandoffStore(settings).save("http://127.0.0.1:9", "a@b.c", "tok")
        val tool = com.past9.phoneaos.tools.LibraryDeleteTool(ServerRoute(ServerLink(settings)), FakeBiometricGate(BiometricOutcome.APPROVED))
        assertTrue(tool.run(JSONObject().put("id", "i1"), Ctx(null)).startsWith("approval_required"))
        assertTrue(tool.run(JSONObject().put("id", "i1"), Ctx("Decline")).startsWith("policy_denied"))
    }

    @Test fun meetingNotesUploadRejectsFilePathAndLocalTranscribe() = runBlocking {
        HandoffStore(settings).save("http://127.0.0.1:9", "a@b.c", "tok")
        val tool = MeetingNotesUploadTool(ServerRoute(ServerLink(settings)))
        val withPath = tool.run(
            JSONObject().put("meeting_id", "mt1").put("consent", true).put("file_path", "/tmp/meeting.m4a"),
            Ctx("Approve"),
        )
        assertTrue(withPath.startsWith("unsupported_argument"))
        val local = tool.run(
            JSONObject().put("meeting_id", "mt1").put("consent", true).put("text", "notes").put("local_transcribe", true),
            Ctx("Approve"),
        )
        assertTrue(local.startsWith("unsupported_argument"))
        val empty = tool.run(
            JSONObject().put("meeting_id", "mt1").put("consent", true),
            Ctx("Approve"),
        )
        assertTrue(empty.startsWith("invalid_input"))
        val noConsent = tool.run(
            JSONObject().put("meeting_id", "mt1").put("consent", false).put("file_path", "/tmp/meeting.m4a"),
            Ctx("Approve"),
        )
        assertTrue(noConsent.startsWith("consent_required"))
    }

    @Test fun lookalikeLocalhostAddressIsRejected() {
        val failure = runCatching { ServerLink(settings).signIn("http://localhost.evil.example", "a@b.c", "pw") }.exceptionOrNull()
        assertTrue(failure != null && failure.message.orEmpty().contains("https://"))
    }

    @Test fun sendAndVaultFillRequireConfirmationAndNeverAcceptSecrets() = runBlocking {
        HandoffStore(settings).save("http://127.0.0.1:9", "a@b.c", "tok")
        val link = ServerLink(settings)
        val route = ServerRoute(link)
        val denied = MailSendTool(route, link).run(JSONObject().put("draft_id", "d1"), Ctx(null))
        assertTrue(denied.startsWith("approval_required"))
        val local = LocalVault(settings)
        val secret = local.put("Login", "https://example.com", "login", "canary-not-leaked").getOrThrow()
        val bad = VaultFillTool(route, local).run(JSONObject().put("item_id", secret.id).put("secret", "x"), Ctx("Approve"))
        assertTrue(bad.startsWith("forbidden"))
        val ok = VaultFillTool(route, local).run(JSONObject().put("item_id", secret.id).put("browser_session_id", "b1").put("origin", "https://example.com").put("selector", "#p"), Ctx(null))
        assertEquals("biometric_denied", JSONObject(ok).getString("error"))
        assertTrue(!ok.contains("canary-not-leaked"))
    }
}
