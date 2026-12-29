package com.past9.phoneaos

import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.handoff.HandoffStore
import com.past9.phoneaos.server.ServerLink
import com.past9.phoneaos.tools.ServerRoute
import com.past9.phoneaos.tools.VaultFillTool
import com.past9.phoneaos.tools.VaultItemListTool
import com.past9.phoneaos.tools.VaultTotpTool
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.VaultGateLogic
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

/** Server vault items are ciphertext metadata only; the phone lists them honestly and never pretends to fill/TOTP a secret it lacks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultParityTest {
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

    private class Gate : BiometricGate {
        var calls = 0
        override suspend fun confirm(request: VaultGateLogic.Request): BiometricOutcome { calls++; return BiometricOutcome.APPROVED }
    }

    @Before fun setUp() {
        server = MockWebServer(); server.start()
        settings = SettingsStore(ctx); settings.resetAll()
        HandoffStore(settings).save(server.url("/").toString(), "me@example.com", "tok")
    }

    @After fun tearDown() { server.shutdown() }

    private fun serverList(item: JSONObject): String = JSONObject().put("items", JSONArray().put(item)).toString()
    private fun serverItem(id: String = "srv1", label: String = "Server login", origin: String = "https://shop.example", kind: String = "") =
        JSONObject().put("id", id).put("label", label).put("origin", origin).put("algorithm", "aes-256-gcm")
            .put("createdAt", "2026-12-17T10:00:00Z").put("updatedAt", "2026-12-17T10:00:00Z")
            .put("ciphertext", "canary-ciphertext-never-model").put("nonce", "canary-nonce")
            .apply { if (kind.isNotBlank()) put("kind", kind) }

    @Test fun listShowsLocalAndServerMetadataClearlyLabeledWithoutCiphertext() = runBlocking {
        val local = LocalVault(settings)
        val localItem = local.put("Local login", "https://local.example", "login", "local-canary-secret").getOrThrow()
        server.enqueue(MockResponse().setBody(serverList(serverItem())))
        val out = JSONObject(VaultItemListTool(ServerRoute(ServerLink(settings)), local).run(JSONObject(), Ctx()))
        val localArr = out.getJSONArray("local")
        assertEquals(localItem.id, localArr.getJSONObject(0).getString("id"))
        assertEquals("local", localArr.getJSONObject(0).getString("source"))
        assertTrue(localArr.getJSONObject(0).getBoolean("fillable"))
        val serverArr = out.getJSONArray("server")
        assertEquals(1, serverArr.length())
        val s = serverArr.getJSONObject(0)
        assertEquals("srv1", s.getString("id"))
        assertEquals("server", s.getString("source"))
        assertFalse(s.getBoolean("secretOnPhone"))
        assertFalse(s.getBoolean("fillable"))
        assertEquals("server_metadata_only", s.getString("reason"))
        assertTrue(s.getString("note").contains("ciphertext"))
        assertTrue(out.getBoolean("serverConfigured"))
        assertFalse("ciphertext must never be listed", out.toString().contains("canary-ciphertext"))
        assertFalse("nonce must never be listed", out.toString().contains("canary-nonce"))
        assertFalse("local secret must never be listed", out.toString().contains("local-canary-secret"))
        assertEquals("/v1/vault/items", server.takeRequest().path)
    }

    @Test fun serverOnlyItemFillIsHonestAndNeverAsksBiometricsOrPostsSecret() = runBlocking {
        val local = LocalVault(settings)
        val gate = Gate()
        server.enqueue(MockResponse().setBody(serverList(serverItem())))
        val out = VaultFillTool(ServerRoute(ServerLink(settings)), local, gate).run(
            JSONObject().put("item_id", "srv1").put("browser_session_id", "bs1")
                .put("origin", "https://shop.example").put("selector", "#password"), Ctx(),
        )
        val parsed = JSONObject(out)
        assertFalse(parsed.getBoolean("filled"))
        assertEquals("secret_not_on_phone", parsed.getString("error"))
        assertTrue(parsed.getString("message").contains("ciphertext"))
        assertFalse(out.contains("canary-ciphertext") || out.contains("secret_not_on_phone") && out.contains("local-canary"))
        assertEquals(0, gate.calls)
        val req = server.takeRequest()
        assertEquals("/v1/vault/items", req.path)
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setBody(serverList(serverItem())))
        val wrongOrigin = VaultFillTool(ServerRoute(ServerLink(settings)), local, gate).run(
            JSONObject().put("item_id", "srv1").put("browser_session_id", "bs1")
                .put("origin", "https://evil.example").put("selector", "#password"), Ctx(),
        )
        assertTrue(wrongOrigin.startsWith("forbidden"))
        assertEquals(0, gate.calls)
    }

    @Test fun serverOnlyTotpIsHonestAndNeverGeneratesOrSendsCode() = runBlocking {
        val local = LocalVault(settings)
        val gate = Gate()
        server.enqueue(MockResponse().setBody(serverList(serverItem("srv2", "Server OTP", "https://bank.example"))))
        val out = VaultTotpTool(ServerRoute(ServerLink(settings)), local, gate).run(
            JSONObject().put("item_id", "srv2").put("browser_session_id", "bs2")
                .put("origin", "https://bank.example").put("selector", "#otp"), Ctx(),
        )
        val parsed = JSONObject(out)
        assertFalse(parsed.getBoolean("filled"))
        assertEquals("secret_not_on_phone", parsed.getString("error"))
        assertFalse(Regex("\\d{6}").containsMatchIn(out))
        assertEquals(0, gate.calls)
        assertEquals("/v1/vault/items", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test fun serverItemWithTotpKindRoutesToVaultTotp() = runBlocking {
        val local = LocalVault(settings)
        server.enqueue(MockResponse().setBody(serverList(serverItem("srv3", "Server OTP", "https://bank.example", "totp"))))
        val wrongTool = VaultFillTool(ServerRoute(ServerLink(settings)), local, Gate()).run(
            JSONObject().put("item_id", "srv3").put("browser_session_id", "bs2")
                .put("origin", "https://bank.example").put("selector", "#p"), Ctx(),
        )
        assertTrue(wrongTool.startsWith("invalid_input"))
    }
}
