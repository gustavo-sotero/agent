package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.AgentRuntime
import com.past9.phoneaos.agent.AskField
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.data.AppDb
import com.past9.phoneaos.data.PowerMode
import com.past9.phoneaos.data.Provider
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.tools.LocalVaultFillBridge
import com.past9.phoneaos.tools.LocalVaultTools
import com.past9.phoneaos.vault.LocalVault
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.VaultGateLogic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
class LocalVaultAutofillTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private lateinit var settings: SettingsStore
    private lateinit var vault: LocalVault
    private lateinit var bridge: FakeBridge
    private lateinit var tools: Map<String, Tool>
    private var gateOutcome = BiometricOutcome.APPROVED
    private val gateRequests = mutableListOf<com.past9.phoneaos.vaultgate.BiometricConfirmRequest>()
    private val gate = object : BiometricGate {
        override suspend fun confirm(request: com.past9.phoneaos.vaultgate.BiometricConfirmRequest): BiometricOutcome {
            gateRequests += request
            return gateOutcome
        }
    }

    private class FakeBridge(var pageUrl: String? = "https://mail.example.com/login") : LocalVaultFillBridge {
        val filled = mutableListOf<Triple<String?, String?, String>>()
        var accept = true
        var scripted = false
        override suspend fun currentUrl(): String? = pageUrl
        override suspend fun fillSecret(ref: String?, selector: String?, secret: String): Boolean {
            filled += Triple(ref, selector, secret)
            return accept
        }
        override suspend fun scriptedFlow(url: String): Boolean = scripted
    }

    private class Ctx(
        private val answer: String? = null,
        private val fields: Map<String, String>? = null,
        override val agentLabel: String = "main",
    ) : ToolContext {
        var asks = 0
        val activityText = mutableListOf<String>()
        val activityMeta = mutableListOf<JSONObject>()
        val notes = mutableListOf<Pair<String, String>>()
        override suspend fun activity(text: String, meta: JSONObject): Long { activityText += text; activityMeta += meta; return 1 }
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? { asks++; return answer }
        override suspend fun askFields(question: String, fields: List<AskField>): Map<String, String>? { asks++; return this.fields }
        override suspend fun notify(title: String, body: String) { notes += title to body }
    }

    @Before fun setUp() {
        settings = SettingsStore(ctx).also { it.resetAll() }
        vault = LocalVault(settings) { 1_800_000_000_000L }
        bridge = FakeBridge()
        gateOutcome = BiometricOutcome.APPROVED
        gateRequests.clear()
        tools = LocalVaultTools.all(vault, bridge, gate).associateBy { it.spec.name }
    }

    private suspend fun call(name: String, input: JSONObject, c: Ctx): String = tools.getValue(name).run(input, c)

    private fun seed(id: String, label: String, origin: String, kind: String, secret: String) {
        vault.put(label, origin, kind, secret).getOrThrow()
    }

    private fun itemId(label: String = "Mail"): String = vault.list().first { it.label == label }.id

    @Test fun metadataListAndSecureAddNeverPutTheSecretInArgsOrResults() = runBlocking {
        val canary = "canary-secret-do-not-leak-93f1"
        val c = Ctx(fields = mapOf("secret" to canary))
        val refused = call("vault_local_add", JSONObject().put("label", "Bad").put("origin", "https://mail.example.com").put("kind", "login").put("secret", canary), c)
        assertTrue(refused, refused.startsWith("forbidden"))
        assertTrue(vault.list().isEmpty())
        assertFalse(refused.contains(canary))
        assertTrue(c.activityText.none { it.contains(canary) })
        assertTrue(c.activityMeta.none { it.toString().contains(canary) })

        val saved = call("vault_local_add", JSONObject().put("label", "Mail").put("origin", "https://mail.example.com").put("kind", "login"), c)
        val savedObj = JSONObject(saved)
        val id = savedObj.getString("id")
        assertTrue(id.startsWith("v-"))
        assertFalse("add result carries metadata only", saved.contains(canary))
        assertTrue(c.activityText.none { it.contains(canary) })
        assertTrue(c.activityMeta.none { it.toString().contains(canary) })
        assertFalse("metadata extras never hold the secret", (settings.extra("vault_local_meta") ?: "").contains(canary))
        assertEquals(1, vault.list().size)
        assertEquals("https://mail.example.com", vault.list().single().origin)

        // Cards/PAN/CVV are refused even through the secure sheet.
        val card = Ctx(fields = mapOf("secret" to "4111 1111 1111 1111"))
        val cardOut = call("vault_local_add", JSONObject().put("label", "Card").put("origin", "https://shop.example.com").put("kind", "card"), card)
        assertFalse(cardOut.contains("\"id\""))
        assertTrue(cardOut.contains("card"))
        assertEquals(1, vault.list().size)

        val listed = call("vault_local_list", JSONObject(), Ctx())
        assertFalse(listed.contains(canary))
        val item = JSONObject(listed).getJSONArray("items").getJSONObject(0)
        assertEquals(setOf("id", "label", "origin", "kind", "createdAt"), item.keys().asSequence().toSet())
        assertEquals("Mail", item.getString("label"))

        val revoked = JSONObject(call("vault_local_revoke", JSONObject().put("vault_ref", id), Ctx()))
        assertTrue(revoked.getBoolean("revoked"))
        assertTrue(vault.list().isEmpty())
        assertTrue(vault.secretForFill(id, "https://mail.example.com", true) == null)
        assertFalse(JSONObject(call("vault_local_revoke", JSONObject().put("vault_ref", id), Ctx())).getBoolean("revoked"))
        // Tool specs and every output also stay clean.
        assertFalse(tools.values.joinToString { it.spec.toString() }.contains(canary))
    }

    @Test fun originSubstringAttacksAndPageMismatchAreRefused() = runBlocking {
        val canary = "canary-origin-secret-4412"
        seed("v-1", "Mail", "https://mail.example.com", "login", canary)
        val id = itemId()

        // A lookalike host never matches even with approval.
        bridge.pageUrl = "https://mail.example.com.evil.test/login"
        var out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("origin", "https://mail.example.com.evil.test").put("selector", "#pw"), Ctx("Approve")))
        assertFalse(out.getBoolean("filled"))
        assertTrue(bridge.filled.isEmpty())
        assertFalse(vault.hasConsent("https://mail.example.com.evil.test"))

        bridge.pageUrl = "https://notmail.example.com/login"
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx("Approve")))
        assertFalse(out.getBoolean("filled"))
        assertTrue(bridge.filled.isEmpty())

        // The real page plus a spoofed model origin is refused; the page URL is the top-level truth.
        bridge.pageUrl = "https://evil.test/login"
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("origin", "https://mail.example.com").put("selector", "#pw"), Ctx("Approve")))
        assertFalse(out.getBoolean("filled"))
        assertTrue(bridge.filled.isEmpty())

        // The model cannot smuggle a secret value into a fill argument.
        val smuggled = call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw").put("secret", canary), Ctx("Approve"))
        assertTrue(smuggled.startsWith("forbidden"))
        assertFalse(smuggled.contains(canary))
        assertTrue(bridge.filled.isEmpty())
    }

    @Test fun biometricRequiredEveryFillAndFirstUseRecordsPerOriginConsent() = runBlocking {
        val canary = "canary-consent-secret-7720"
        seed("v-2", "Mail", "https://mail.example.com", "login", canary)
        val id = itemId()
        bridge.pageUrl = "https://mail.example.com/login"

        // First use without biometric confirmation (unavailable or denied): nothing filled, no consent recorded.
        gateOutcome = BiometricOutcome.UNAVAILABLE
        var out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("origin", "https://mail.example.com").put("selector", "#pw"), Ctx()))
        assertEquals("biometric_denied", out.getString("error"))
        assertEquals(1, gateRequests.size)
        assertTrue(bridge.filled.isEmpty())
        assertFalse(vault.hasConsent("https://mail.example.com"))
        gateOutcome = BiometricOutcome.DENIED
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx()))
        assertEquals("biometric_denied", out.getString("error"))
        assertEquals(2, gateRequests.size)
        assertTrue(bridge.filled.isEmpty())

        // Approved biometric first use fills and records per-origin consent; result is only {filled:true}, never the secret.
        gateOutcome = BiometricOutcome.APPROVED
        val rawOut = call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx())
        out = JSONObject(rawOut)
        assertTrue(out.getBoolean("filled"))
        assertEquals(setOf("filled"), out.keys().asSequence().toSet())
        assertFalse(rawOut.contains(canary))
        assertEquals(listOf(Triple("", "#pw", canary)).map { it.second to it.third }, bridge.filled.map { it.second to it.third })
        assertTrue(vault.hasConsent("https://mail.example.com"))
        assertTrue(gateRequests.last().details.joinToString("\n").contains("https://mail.example.com"))
        assertTrue(gateRequests.last().details.joinToString("\n").contains("First use"))

        // Every subsequent fill still requires a fresh biometric; consent only replaces the first-use consent step.
        gateOutcome = BiometricOutcome.UNAVAILABLE
        bridge.filled.clear()
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx()))
        assertEquals("biometric_denied", out.getString("error"))
        assertTrue(bridge.filled.isEmpty())
        gateOutcome = BiometricOutcome.APPROVED
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx()))
        assertTrue(out.getBoolean("filled"))
        assertEquals(canary, bridge.filled.single().third)
        assertEquals(5, gateRequests.size)

        // Credential is bound to the exact origin: http or another port never matches even with biometric approval.
        bridge.pageUrl = "http://mail.example.com/login"
        bridge.filled.clear()
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx()))
        assertFalse(out.getBoolean("filled"))
        assertTrue(bridge.filled.isEmpty())
        assertEquals("origin mismatch fails before any biometric prompt", 5, gateRequests.size)

        // An agent-scripted origin shows that reason on every biometric prompt, even after consent.
        gateOutcome = BiometricOutcome.UNAVAILABLE
        bridge.pageUrl = "https://mail.example.com/login"
        bridge.filled.clear()
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw").put("scripted", true), Ctx()))
        assertEquals("biometric_denied", out.getString("error"))
        assertTrue(bridge.filled.isEmpty())
        assertTrue(gateRequests.last().details.joinToString("\n").contains("Agent-scripted"))
        gateOutcome = BiometricOutcome.APPROVED
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw").put("scripted", true), Ctx()))
        assertTrue(out.getBoolean("filled"))

        // A helper/routine context counts as scripted too.
        gateOutcome = BiometricOutcome.UNAVAILABLE
        bridge.filled.clear()
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx(agentLabel = "helper")))
        assertEquals("biometric_denied", out.getString("error"))
        assertTrue(bridge.filled.isEmpty())

        // A merchant/checkout page requires a fresh biometric prompt with the merchant reason.
        seed("v-3", "Shop", "https://shop.example.com", "login", "canary-shop-123")
        val shopId = itemId("Shop")
        vault.grantConsent("https://shop.example.com")
        bridge.pageUrl = "https://shop.example.com/checkout/pay"
        gateOutcome = BiometricOutcome.UNAVAILABLE
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", shopId).put("selector", "#pw"), Ctx()))
        assertEquals("biometric_denied", out.getString("error"))
        assertTrue(gateRequests.last().details.joinToString("\n").contains("Merchant/checkout"))
        gateOutcome = BiometricOutcome.APPROVED
        out = JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", shopId).put("selector", "#pw"), Ctx()))
        assertTrue(out.getBoolean("filled"))
    }

    @Test fun scriptedFlowBridgeForcesBiometricWithScriptedReasonEvenAfterConsent() = runBlocking {
        val canary = "canary-scripted-flow-1190"
        seed("v-4", "Mail", "https://mail.example.com", "login", canary)
        val id = itemId()
        bridge.pageUrl = "https://mail.example.com/login"
        gateOutcome = BiometricOutcome.APPROVED
        assertTrue(JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx())).getBoolean("filled"))
        assertTrue(vault.hasConsent("https://mail.example.com"))
        bridge.scripted = true
        bridge.filled.clear()
        gateOutcome = BiometricOutcome.UNAVAILABLE
        assertEquals("biometric_denied", JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx())).getString("error"))
        assertTrue(bridge.filled.isEmpty())
        assertTrue(gateRequests.last().details.joinToString("\n").contains("Agent-scripted"))
        gateOutcome = BiometricOutcome.APPROVED
        assertTrue(JSONObject(call("vault_local_fill", JSONObject().put("vault_ref", id).put("selector", "#pw"), Ctx())).getBoolean("filled"))
    }

    @Test fun totpKindIsRejectedByLoginFillWithoutPromptingOrFilling() = runBlocking {
        seed("v-otp", "Bank OTP", "https://bank.example", "totp", "JBSWY3DPEHPK3PXP")
        val otpId = itemId("Bank OTP")
        bridge.pageUrl = "https://bank.example/login"
        gateOutcome = BiometricOutcome.APPROVED
        val out = call("vault_local_fill", JSONObject().put("vault_ref", otpId).put("selector", "#otp"), Ctx())
        assertTrue(out.startsWith("invalid_input"))
        assertFalse(out.contains("JBSWY3DPEHPK3PXP"))
        assertTrue(bridge.filled.isEmpty())
        assertTrue(gateRequests.isEmpty())
        assertFalse(vault.hasConsent("https://bank.example"))
    }

    @Test fun featureFlagIsOffByDefaultAndRegistersToolsOnlyWhenOn() {
        assertFalse(settings.localVaultEnabled())
        val db = AppDb.inMemory(ctx)
        settings.setMode(PowerMode.API_KEY); settings.setProvider(Provider.ANTHROPIC); settings.setApiKey(Provider.ANTHROPIC, "sk-test")
        fun names() = AgentRuntime(ctx, db, settings, CoroutineScope(SupervisorJob() + Dispatchers.IO), FakePhone(), providerFactory = { ScriptedProvider() }).tools().map { it.spec.name }.toSet()
        val off = names()
        assertTrue(off.none { it.startsWith("vault_local_") })
        settings.setLocalVaultEnabled(true)
        val on = names()
        listOf("vault_local_list", "vault_local_add", "vault_local_fill", "vault_local_revoke").forEach {
            assertTrue("$it should register when the flag is on", it in on)
            assertTrue("AppKnowledge covers $it", com.past9.phoneaos.agent.AppKnowledge.covers(it))
        }
        assertFalse(settings.localVaultEnabled().not())
        settings.setLocalVaultEnabled(false)
    }
}
