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
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.VaultGateLogic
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
    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private class Gate(var outcome: BiometricOutcome = BiometricOutcome.APPROVED) : BiometricGate {
        val requests = mutableListOf<com.past9.phoneaos.vaultgate.BiometricConfirmRequest>()
        override suspend fun confirm(request: com.past9.phoneaos.vaultgate.BiometricConfirmRequest): BiometricOutcome {
            requests += request
            return outcome
        }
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
        val raw = VaultPaymentRequestTool(ServerRoute(link), Gate()).run(JSONObject().put("merchant", "Shop").put("amount_cents", 1290), Ctx())
        assertTrue(raw.startsWith("server_not_configured"))
        assertEquals(0, server.requestCount)
    }

    @Test fun manualPrivateFormInstructionAndNoSecretOrCardDataLeaks() = runBlocking {
        val link = signedIn()
        val gate = Gate()
        val tools = ServerRev2Tools.advanced(link, LocalVault(settings), gate)
        assertTrue(tools.any { it.spec.name == "vault_payment_request" })
        server.enqueue(MockResponse().setBody("""
            {"ok":true,"status":"manual_required","approvalRequired":true,"approvalId":"ap-1","reason":"manual_private_form_no_card_storage",
             "invoice":{"mode":"manual","flow":"private_form_manual","privateForm":true,"manualPurchase":true,"approvalRequired":true,
               "issuerConfigured":false,"merchant":"Shop","value":12.9,"amountCents":1290,"currency":"USD","total":"12.90 USD",
               "pan":"4111111111111111","cvv":"123","secret":"canary-should-not-leak"}}
        """))
        val tool = tools.first { it.spec.name == "vault_payment_request" }
        val out = JSONObject(tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 1290).put("currency", "usd"), Ctx()))
        assertEquals(1, gate.requests.size)
        assertTrue(gate.requests.single().details.joinToString("\n").contains("Shop"))
        assertTrue(gate.requests.single().details.joinToString("\n").contains("USD 12.90"))
        assertFalse(gate.requests.single().details.joinToString("\n").contains("4111111111111111"))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/vault/payment-request", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertEquals("Shop", body.getString("merchant"))
        assertEquals(1290, body.getInt("amountCents"))
        assertEquals("USD", body.getString("currency"))
        assertTrue("payment body carries biometric=true after gate approval", body.getBoolean("biometric"))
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
        val gate = Gate()
        val tool = VaultPaymentRequestTool(ServerRoute(link), gate)
        listOf("secret", "password", "pan", "cvv", "cvc", "card_number", "cardToken", "expiry", "pin").forEach { key ->
            val r = tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 100).put(key, "canary"), Ctx())
            assertTrue("$key: $r", r.startsWith("forbidden"))
        }
        assertTrue(tool.run(JSONObject().put("amount_cents", 100), Ctx()).startsWith("invalid_input"))
        assertTrue(tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 0), Ctx()).startsWith("invalid_input"))
        assertTrue(tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 100).put("currency", "US"), Ctx()).startsWith("invalid_input"))
        assertEquals("validation fails before any biometric prompt", 0, gate.requests.size)
        assertEquals(0, server.requestCount)
        assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))
    }

    @Test fun approvalIsRequiredBeforeRequestingPaymentIntent() = runBlocking {
        val link = signedIn()
        val gate = Gate(BiometricOutcome.UNAVAILABLE)
        val tool = VaultPaymentRequestTool(ServerRoute(link), gate)
        val body = JSONObject().put("merchant", "Shop").put("amount_cents", 1290).put("currency", "usd")
        assertEquals("biometric_denied", JSONObject(tool.run(body, Ctx())).getString("error"))
        gate.outcome = BiometricOutcome.DENIED
        assertEquals("biometric_denied", JSONObject(tool.run(body, Ctx())).getString("error"))
        assertEquals(2, gate.requests.size)
        assertEquals(0, server.requestCount)
        assertNull(server.takeRequest(50, TimeUnit.MILLISECONDS))
    }

    @Test fun promptFormatsZeroAndThreeDecimalCurrenciesAndKeepsBodyIntegerMinorUnits() = runBlocking {
        val link = signedIn()
        val gate = Gate()
        server.enqueue(MockResponse().setBody("""{"ok":true,"status":"manual_required","invoice":{"mode":"manual","issuerConfigured":false,"currency":"JPY","amountCents":500}}"""))
        val tool = VaultPaymentRequestTool(ServerRoute(link), gate)
        tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 500).put("currency", "jpy"), Ctx())
        assertTrue(gate.requests.last().details.joinToString("\n").contains("JPY 500"))
        assertFalse(gate.requests.last().details.joinToString("\n").contains("JPY 5.00"))
        val jpyBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(500, jpyBody.getInt("amountCents"))
        assertEquals("JPY", jpyBody.getString("currency"))
        assertTrue(jpyBody.getBoolean("biometric"))

        server.enqueue(MockResponse().setBody("""{"ok":true,"status":"manual_required","invoice":{"mode":"manual","issuerConfigured":false,"currency":"KWD","amountCents":12345}}"""))
        tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 12345).put("currency", "KWD"), Ctx())
        assertTrue(gate.requests.last().details.joinToString("\n").contains("KWD 12.345"))
        val kwdBody = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(12345, kwdBody.getInt("amountCents"))

        server.enqueue(MockResponse().setBody("""{"ok":true,"status":"manual_required","invoice":{"mode":"manual","issuerConfigured":false,"currency":"KRW","amountCents":9900}}"""))
        tool.run(JSONObject().put("merchant", "Shop").put("amount_cents", 9900).put("currency", "KRW"), Ctx())
        assertTrue(gate.requests.last().details.joinToString("\n").contains("KRW 9900"))
        assertFalse(gate.requests.last().details.joinToString("\n").contains("KRW 99.00"))
        server.takeRequest()
        Unit
    }

    @Test fun merchantIsTruncatedConsistentlyInPromptAndBody() = runBlocking {
        val link = signedIn()
        val gate = Gate()
        val longMerchant = "M".repeat(120) + "EXTRA"
        server.enqueue(MockResponse().setBody("""{"ok":true,"status":"manual_required","invoice":{"mode":"manual","issuerConfigured":false,"currency":"USD","amountCents":100}}"""))
        VaultPaymentRequestTool(ServerRoute(link), gate).run(
            JSONObject().put("merchant", longMerchant).put("amount_cents", 100).put("currency", "USD"), Ctx(),
        )
        val shown = "M".repeat(120)
        assertTrue(gate.requests.single().details.joinToString("\n").contains("Merchant: $shown\n"))
        assertFalse(gate.requests.single().details.joinToString("\n").contains("EXTRA"))
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(shown, body.getString("merchant"))
        assertFalse(body.getString("merchant").contains("EXTRA"))
    }

    @Test fun policyDeniedResponseIsReturnedAsErrorJsonWithoutSecrets() = runBlocking {
        val link = signedIn()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"policy_denied","message":"Blocked by policy"}}"""))
        val out = JSONObject(VaultPaymentRequestTool(ServerRoute(link), Gate()).run(JSONObject().put("merchant", "Shop").put("amount_cents", 500), Ctx()))
        assertEquals("policy_denied", out.getJSONObject("error").getString("code"))
        assertFalse(out.has("invoice"))
    }

    private fun assertNull(value: Any?) = org.junit.Assert.assertNull(value)
}
