package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ServerRev2Tools
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.VaultPaymentRequestTool
import com.past9.phoneaos.vault.LocalVault
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultPaymentRequestTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private class Ctx(private val answer: String? = null) : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = answer
        override suspend fun notify(title: String, body: String) {}
    }

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ApplicationProvider.getApplicationContext<Context>()); settings.resetAll()
    }
    @After fun tearDown() { server.shutdown() }

    private fun signedIn(): ServerLink {
        HandoffStore(settings).save(server.url("/").toString(), "a@b.c", "tok")
        return ServerLink(settings)
    }

    @Test fun withoutServerTheToolIsOmittedAndStaleRouteRefuses() = runBlocking {
        val link = ServerLink(settings)
        assertTrue(ServerRev2Tools.advanced(link, LocalVault(settings)).isEmpty())
        val raw = VaultPaymentRequestTool(ServerRoute(link)).run(JSONObject().put("merchant", "Shop").put("amount_cents", 1290), Ctx("Approve"))
        assertTrue(raw.startsWith("server_not_configured"))
        assertEquals(0, server.requestCount)
    }

    @Test fun manualPrivateFormInstructionAndNoSecretOrCardDataLeaks() = runBlocking {
        val link = signedIn()
        val tools = ServerRev2Tools.advanced(link, LocalVault(settings))
        assertTrue(tools.any { it.spec.name == "vault_payment_request" })
        server.enqueue(MockResponse().setBody("""
            {"ok":true,"status":"manual_required","approvalRequired":true,"approvalId":"ap-1","reason":"manual_private_form_no_card_storage",
             "invoice":{"mode":"manual","flow":"private_form_manual","privateForm":true,"manualPurchase":true,"approvalRequired":true,
               "issuerConfigured":false,"merchant":"Shop","value":12.9,"amountCents":1290,"currency":"USD","total":"12.90 USD",
               "pan":"4111111111111111","cvv":"123","secret":"canary-should-not-leak"}}
        """))
        val tool = tools.first { it.spec.name == "vault_payment_request" }
        val out = JSONObject(tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 1290).put("currency", "usd"), Ctx("Approve")))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/vault/payment-request", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertEquals("Shop", body.getString("merchant"))
        assertEquals(1290, body.getInt("amountCents"))
        assertEquals("USD", body.getString("currency"))
        assertFalse(body.has("pan")); assertFalse(body.has("cvv")); assertFalse(body.has("secret"))
        assertEquals("manualPrivateForm", true, out.getBoolean("manualPrivateForm"))
        assertEquals("manual", out.getJSONObject("invoice").getString("mode"))
        assertTrue(out.getString("instruction").contains("private checkout form"))
        assertFalse(out.getBoolean("secretsAccepted")); assertFalse(out.getBoolean("cardDataStored"))
        val text = out.toString()
        listOf("4111111111111111", "canary-should-not-leak", "\"cvv\"").forEach { assertFalse("leaked $it", text.contains(it)) }
    }

    @Test fun secretCardAndInvalidArgsAreRejectedBeforeAnyRequest() = runBlocking {
        val link = signedIn()
        val tool = VaultPaymentRequestTool(ServerRoute(link))
        listOf("secret", "password", "pan", "cvv", "cvc", "card_number", "cardToken", "expiry", "pin").forEach { key ->
            val r = tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 100).put(key, "canary"), Ctx())
            assertTrue("$key: $r", r.startsWith("forbidden"))
        }
        assertTrue(tool.run(JSONObject().put("amount_cents", 100), Ctx()).startsWith("invalid_input"))
        assertTrue(tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 0), Ctx()).startsWith("invalid_input"))
        assertTrue(tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 100).put("currency", "US"), Ctx()).startsWith("invalid_input"))
        assertEquals(0, server.requestCount)
        assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))
    }

    @Test fun approvalIsRequiredBeforeRequestingPaymentIntent() = runBlocking {
        val link = signedIn()
        val tool = VaultPaymentRequestTool(ServerRoute(link))
        val body = JSONObject().put("merchant", "Shop").put("amount_cents", 1290).put("currency", "usd")
        assertTrue(tool.run(body, Ctx()).startsWith("approval_required"))
        assertTrue(tool.run(body, Ctx("Decline")).startsWith("policy_denied"))
        assertEquals(0, server.requestCount)
        assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))
    }

    @Test fun policyDeniedResponseIsReturnedAsErrorJsonWithoutSecrets() = runBlocking {
        val link = signedIn()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"policy_denied","message":"Blocked by policy"}}"""))
        val out = JSONObject(VaultPaymentRequestTool(ServerRoute(link)).run(JSONObject().put("merchant", "Shop").put("amount_cents", 500), Ctx("Approve")))
        assertEquals("policy_denied", out.getJSONObject("error").getString("code"))
        assertFalse(out.has("invoice"))
    }

    private fun assertNull(value: Any?) = org.junit.Assert.assertNull(value)
}
