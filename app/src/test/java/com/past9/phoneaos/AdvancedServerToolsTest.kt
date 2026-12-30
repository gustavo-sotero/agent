package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ServerRev2Tools
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.VaultFillTool
import com.past9.phoneaos.tools.VaultItemListTool
import com.past9.phoneaos.tools.VaultTotpTool
import com.past9.phoneaos.ui.screens.deleteVaultServerItem
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.FakeBiometricGate
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A7.4/A7.5 server vault tools: metadata-only listing, approval path when server policy asks, failure sanitization. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdvancedServerToolsTest {
    private lateinit var ctx: Context
    private lateinit var settings: SettingsStore
    private lateinit var server: MockWebServer

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        settings = SettingsStore(ctx); settings.resetAll()
        server = MockWebServer(); server.start()
    }

    @After fun tearDown() { server.shutdown() }

    private fun link(): ServerLink {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        return ServerLink(settings)
    }

    @Test fun vaultItemListReturnsLocalAndSanitizedServerMetadataOnly() = runBlocking {
        val local = LocalVault(settings)
        val localItem = local.put("Shop login", "https://shop.example", "login", "local-secret-canary").getOrThrow()
        val route = ServerRoute(link())
        server.enqueue(MockResponse().setBody(JSONObject().put("items", JSONArray().put(JSONObject()
            .put("id", "sv1").put("label", "Bank").put("origin", "https://bank.example").put("kind", "login")
            .put("createdAt", "2026-12-20T10:00:00Z").put("secret", "server-secret-canary")
            .put("ciphertext", "ciphertext-canary").put("nonce", "nonce-canary"))).toString()))
        val out = JSONObject(VaultItemListTool(route, local).run(JSONObject(), Ctx()))
        val localArr = out.getJSONArray("local")
        assertEquals(1, localArr.length())
        assertEquals(localItem.id, localArr.getJSONObject(0).getString("id"))
        val serverArr = out.getJSONArray("server")
        assertEquals(1, serverArr.length())
        val sv = serverArr.getJSONObject(0)
        assertEquals("sv1", sv.getString("id"))
        assertEquals("Bank", sv.getString("label"))
        assertEquals("https://bank.example", sv.getString("origin"))
        assertFalse(sv.has("secret")); assertFalse(sv.has("ciphertext")); assertFalse(sv.has("nonce"))
        val text = out.toString()
        listOf("local-secret-canary", "server-secret-canary", "ciphertext-canary", "nonce-canary").forEach {
            assertFalse("leaked $it", text.contains(it))
        }
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/v1/vault/items", req.path)
    }

    @Test fun vaultServerRevokeCallsRealDeleteRouteWithEncodedId() {
        val link = link()
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        deleteVaultServerItem(link, "sv 1/β")
        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/v1/vault/items/sv%201%2F%CE%B2", req.path)
        assertEquals("Bearer tok", req.getHeader("Authorization"))
    }

    @Test fun vaultItemListKeepsLocalItemsWhenServerMetadataFails() = runBlocking {
        val local = LocalVault(settings)
        local.put("Shop login", "https://shop.example", "login", "local-secret-canary").getOrThrow()
        val route = ServerRoute(link())
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"internal_error","message":"server-secret-canary failed"}}"""))
        val out = JSONObject(VaultItemListTool(route, local).run(JSONObject(), Ctx()))
        assertEquals(1, out.getJSONArray("local").length())
        assertEquals(0, out.getJSONArray("server").length())
        assertEquals("http_500", out.getJSONObject("serverError").getString("code"))
        assertFalse("server error text is bounded and never carries secret canaries", out.toString().contains("server-secret-canary"))

        // No server configured: local still listed and a clear server error code is returned without network.
        settings.resetAll()
        val offline = JSONObject(VaultItemListTool(ServerRoute(ServerLink(settings)), LocalVault(settings)).run(JSONObject(), Ctx()))
        assertEquals(0, offline.getJSONArray("local").length())
        assertEquals("server_not_configured", offline.getJSONObject("serverError").getString("code"))
    }

    @Test fun vaultFillUsesServerApprovalWhenPolicyAsksAndReturnsOnlyFilledBool() = runBlocking {
        val link = link()
        val local = LocalVault(settings)
        val item = local.put("Shop login", "https://shop.example", "login", "canary-secret-value").getOrThrow()
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        val tool = ServerRev2Tools.advanced(link, local, gate).first { it.spec.name == "vault_fill" }
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"status":"approval_required","approvalId":"ap-1","reason":"policy ask"}"""))
        server.enqueue(MockResponse().setBody("""{"verdict":{"decision":"approve"}}"""))
        server.enqueue(MockResponse().setBody("""{"grantId":"g1","filled":true}"""))
        val out = tool.run(JSONObject().put("item_id", item.id).put("browser_session_id", "bs1")
            .put("origin", "https://shop.example").put("selector", "#password"), Ctx())
        assertEquals("""{"filled":true}""", out)
        assertEquals(1, gate.requests.size)

        val first = server.takeRequest()
        assertEquals("/v1/vault/fill", first.path)
        val firstBody = JSONObject(first.body.readUtf8())
        assertEquals("canary-secret-value", firstBody.getString("secret"))
        assertFalse(firstBody.has("policyApprovalId"))
        val respond = server.takeRequest()
        assertEquals("POST", respond.method)
        assertEquals("/v1/approvals/ap-1/respond", respond.path)
        assertEquals("approve", JSONObject(respond.body.readUtf8()).getString("decision"))
        val retry = server.takeRequest()
        assertEquals("/v1/vault/fill", retry.path)
        val retryBody = JSONObject(retry.body.readUtf8())
        assertEquals("ap-1", retryBody.getString("policyApprovalId"))
        assertEquals("canary-secret-value", retryBody.getString("secret"))
        assertFalse(out.contains("canary-secret-value")); assertFalse(out.contains("g1")); assertFalse(out.contains("ap-1"))
    }

    @Test fun vaultFillStopsWhenServerApprovalDeniedAndNeverEchoesServerErrorMessages() = runBlocking {
        val link = link()
        val local = LocalVault(settings)
        val item = local.put("Shop login", "https://shop.example", "login", "canary-secret-value").getOrThrow()
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        val tool = ServerRev2Tools.advanced(link, local, gate).first { it.spec.name == "vault_fill" }
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"approvalId":"ap-2"}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"approval_denied","message":"denied canary-secret-value"}}"""))
        val denied = tool.run(JSONObject().put("item_id", item.id).put("browser_session_id", "bs1")
            .put("origin", "https://shop.example").put("selector", "#password"), Ctx())
        assertEquals("""{"filled":false}""", denied)
        assertEquals(2, server.requestCount)
        assertFalse(denied.contains("canary-secret-value"))

        // Server policy deny: no approval attempt, no secret echoed even if a hostile server puts it in the error message.
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"policy_denied","message":"canary-secret-value"}}"""))
        val blocked = tool.run(JSONObject().put("item_id", item.id).put("browser_session_id", "bs1")
            .put("origin", "https://shop.example").put("selector", "#password"), Ctx())
        assertEquals("""{"filled":false}""", blocked)
        assertEquals(3, server.requestCount)
        assertFalse(blocked.contains("canary-secret-value"))
    }

    @Test fun vaultTotpUsesServerApprovalAndOnlyReturnsFilledBool() = runBlocking {
        val link = link()
        val local = LocalVault(settings)
        val item = local.put("Bank OTP", "https://bank.example", "totp", "JBSWY3DPEHPK3PXP").getOrThrow()
        val gate = FakeBiometricGate(BiometricOutcome.APPROVED)
        val tool = VaultTotpTool(ServerRoute(link), local, gate) { id ->
            assertEquals("ap-totp", id)
            true
        }
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"approvalId":"ap-totp"}"""))
        server.enqueue(MockResponse().setBody("""{"filled":true}"""))
        val out = tool.run(JSONObject().put("item_id", item.id).put("browser_session_id", "bs2")
            .put("origin", "https://bank.example").put("selector", "#otp"), Ctx())
        assertEquals("""{"filled":true}""", out)
        assertFalse(Regex("\\d{6}").containsMatchIn(out))
        val retry = server.takeRequest()
        assertEquals("/v1/vault/fill", retry.path)
        assertTrue(JSONObject(retry.body.readUtf8()).has("code"))
        assertTrue(server.takeRequest().path == "/v1/vault/fill")
    }

    @Test fun vaultFillDirectWithoutApprovalCallbackStaysFailClosed() = runBlocking {
        val route = ServerRoute(link())
        val local = LocalVault(settings)
        val item = local.put("Shop login", "https://shop.example", "login", "canary-secret-value").getOrThrow()
        server.enqueue(MockResponse().setResponseCode(202).setBody("""{"ok":false,"approvalRequired":true,"approvalId":"ap-3"}"""))
        val out = VaultFillTool(route, local, FakeBiometricGate(BiometricOutcome.APPROVED)).run(
            JSONObject().put("item_id", item.id).put("browser_session_id", "bs1")
                .put("origin", "https://shop.example").put("selector", "#password"), Ctx())
        assertEquals("""{"filled":false}""", out)
        assertEquals(1, server.requestCount)
    }
}
