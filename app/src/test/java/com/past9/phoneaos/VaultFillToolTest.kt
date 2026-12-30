package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.VaultFillTool
import com.past9.phoneaos.tools.VaultTotpTool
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultFillToolTest {
    private lateinit var server: MockWebServer
    private lateinit var settings: SettingsStore
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()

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
        settings = SettingsStore(ctx); settings.resetAll()
    }

    @After fun tearDown() { server.shutdown() }

    @Test fun fillDecryptsOnPhoneSendsEphemeralSecretAndReturnsOnlyFilledBool() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val local = LocalVault(settings)
        val secret = local.put("Shop login", "https://shop.example", "login", "canary-secret-value").getOrThrow()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"grantId":"g1","filled":true}"""))
        val gate = Gate()
        val out = VaultFillTool(ServerRoute(ServerLink(settings)), local, gate).run(
            JSONObject().put("item_id", secret.id).put("browser_session_id", "bs1")
                .put("origin", "https://shop.example").put("selector", "#password").put("ttl_seconds", 60),
            Ctx(),
        )
        assertEquals(1, gate.requests.size)
        assertTrue(gate.requests.single().details.joinToString("\n").contains("https://shop.example"))
        assertTrue(gate.requests.single().details.joinToString("\n").contains("First use"))
        assertFalse(gate.requests.single().details.joinToString("\n").contains("canary-secret-value"))
        assertEquals("""{"filled":true}""", out)
        assertFalse(out.contains("canary-secret-value"))
        assertFalse(out.contains("g1"))
        val req = server.takeRequest()
        assertEquals("/v1/vault/fill", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertTrue(body.getBoolean("biometric"))
        assertTrue(body.getBoolean("consent"))
        assertEquals("canary-secret-value", body.getString("secret"))
        assertEquals("login", body.getString("kind"))
        assertEquals("https://shop.example", body.getString("origin"))
        assertTrue("first use records consent", local.hasConsent("https://shop.example"))
    }

    @Test fun fillRefusesForeignOriginAndBlockedResponse() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val local = LocalVault(settings)
        val secret = local.put("Shop login", "https://shop.example", "login", "canary-secret-value").getOrThrow()
        val gate = Gate()
        val tool = VaultFillTool(ServerRoute(ServerLink(settings)), local, gate)
        val foreign = tool.run(
            JSONObject().put("item_id", secret.id).put("browser_session_id", "bs1")
                .put("origin", "https://evil.example").put("selector", "#password"),
            Ctx(),
        )
        assertTrue(foreign.startsWith("forbidden"))
        val wrongScheme = tool.run(
            JSONObject().put("item_id", secret.id).put("browser_session_id", "bs1")
                .put("origin", "http://shop.example").put("selector", "#password"),
            Ctx(),
        )
        assertTrue(wrongScheme.startsWith("forbidden"))
        assertEquals("origin mismatches fail before asking biometrics", 0, gate.requests.size)
        gate.outcome = BiometricOutcome.DENIED
        val denied = tool.run(
            JSONObject().put("item_id", secret.id).put("browser_session_id", "bs1")
                .put("origin", "https://shop.example").put("selector", "#password"),
            Ctx(),
        )
        assertEquals("biometric_denied", JSONObject(denied).getString("error"))
        assertFalse(denied.contains("canary-secret-value"))
        assertEquals(0, server.requestCount)
        gate.outcome = BiometricOutcome.APPROVED
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"error":{"code":"host_unavailable","message":"host"}}"""))
        val blocked = tool.run(
            JSONObject().put("item_id", secret.id).put("browser_session_id", "bs1")
                .put("origin", "https://shop.example").put("selector", "#password"),
            Ctx(),
        )
        assertEquals("""{"filled":false}""", blocked)
    }

    @Test fun cancelAndLockoutFailClosedWithoutConsentOrNetwork() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val local = LocalVault(settings)
        val secret = local.put("Shop login", "https://shop.example", "login", "canary-secret-value").getOrThrow()
        val tool = VaultFillTool(ServerRoute(ServerLink(settings)), local, Gate())
        for (outcome in listOf(BiometricOutcome.CANCELLED, BiometricOutcome.LOCKED_OUT)) {
            var calls = 0
            val gate = object : BiometricGate {
                override suspend fun confirm(request: com.past9.phoneaos.vaultgate.BiometricConfirmRequest): BiometricOutcome { calls++; return outcome }
            }
            val out = VaultFillTool(ServerRoute(ServerLink(settings)), local, gate).run(
                JSONObject().put("item_id", secret.id).put("browser_session_id", "bs1")
                    .put("origin", "https://shop.example").put("selector", "#password"),
                Ctx(),
            )
            assertEquals("biometric_denied", JSONObject(out).getString("error"))
            assertEquals(1, calls)
            assertFalse(out.contains("canary-secret-value"))
            assertFalse("no consent on $outcome", local.hasConsent("https://shop.example"))
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun totpGeneratesOnPhoneDeliversEphemeralCodeAndReturnsOnlyFilledBool() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val local = LocalVault(settings)
        val item = local.put("Bank OTP", "https://bank.example", "totp", "JBSWY3DPEHPK3PXP").getOrThrow()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"grantId":"g2","filled":true}"""))
        val gate = Gate()
        val out = VaultTotpTool(ServerRoute(ServerLink(settings)), local, gate).run(
            JSONObject().put("item_id", item.id).put("browser_session_id", "bs2")
                .put("origin", "https://bank.example").put("selector", "#otp").put("ttl_seconds", 30)
                .put("reason", "bank login"),
            Ctx(),
        )
        assertEquals(1, gate.requests.size)
        assertTrue(gate.requests.single().details.joinToString("\n").contains("https://bank.example"))
        assertEquals("""{"filled":true}""", out)
        assertFalse(out.contains("g2"))
        assertFalse(Regex("\\d{6}").containsMatchIn(out))
        val req = server.takeRequest()
        assertEquals("/v1/vault/fill", req.path)
        val body = JSONObject(req.body.readUtf8())
        assertTrue(Regex("^\\d{6}$").matches(body.getString("code")))
        assertEquals("totp", body.getString("kind"))
        assertTrue(body.getBoolean("biometric"))
        assertTrue(body.getBoolean("consent"))
        assertEquals("https://bank.example", body.getString("origin"))
        assertEquals("#otp", body.getString("selector"))
        assertFalse("totp must not send a secret field", body.has("secret"))
        assertTrue("first use records consent", local.hasConsent("https://bank.example"))
    }

    @Test fun totpRefusesNonTotpItemForeignOriginAndSecretInput() = runBlocking {
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
        val local = LocalVault(settings)
        val login = local.put("Shop login", "https://shop.example", "login", "canary-secret-value").getOrThrow()
        val gate = Gate()
        val tool = VaultTotpTool(ServerRoute(ServerLink(settings)), local, gate)
        val wrongKind = tool.run(
            JSONObject().put("item_id", login.id).put("browser_session_id", "bs2")
                .put("origin", "https://shop.example").put("selector", "#otp"),
            Ctx(),
        )
        assertTrue(wrongKind.startsWith("invalid_input"))
        val otp = local.put("Bank OTP", "https://bank.example", "totp", "JBSWY3DPEHPK3PXP").getOrThrow()
        val foreign = tool.run(
            JSONObject().put("item_id", otp.id).put("browser_session_id", "bs2")
                .put("origin", "https://evil.example").put("selector", "#otp"),
            Ctx(),
        )
        assertTrue(foreign.startsWith("forbidden"))
        val injected = tool.run(
            JSONObject().put("item_id", otp.id).put("browser_session_id", "bs2")
                .put("origin", "https://bank.example").put("selector", "#otp").put("code", "123456"),
            Ctx(),
        )
        assertTrue(injected.startsWith("forbidden"))
        assertEquals(0, gate.requests.size)
        gate.outcome = BiometricOutcome.UNAVAILABLE
        val denied = tool.run(
            JSONObject().put("item_id", otp.id).put("browser_session_id", "bs2")
                .put("origin", "https://bank.example").put("selector", "#otp"),
            Ctx(),
        )
        assertEquals("biometric_denied", JSONObject(denied).getString("error"))
        assertEquals(1, gate.requests.size)
        assertFalse(gate.requests.single().details.joinToString("\n").contains("JBSWY3DPEHPK3PXP"))
        assertFalse("denied biometric records no consent", local.hasConsent("https://bank.example"))
        assertEquals(0, server.requestCount)
    }
}
