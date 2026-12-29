package com.past9.phoneaos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.checkout.CheckoutFlow
import com.past9.phoneaos.checkout.CheckoutPageBridge
import com.past9.phoneaos.checkout.CheckoutSessionStore
import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.policy.PolicyStore
import com.past9.phoneaos.tools.CheckoutStartTool
import com.past9.phoneaos.tools.CheckoutStatusTool
import com.past9.phoneaos.tools.CheckoutTools
import com.past9.phoneaos.vaultgate.BiometricGate
import com.past9.phoneaos.vaultgate.BiometricOutcome
import com.past9.phoneaos.vaultgate.VaultGateLogic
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
class CheckoutToolsTest {
    private lateinit var settings: SettingsStore
    private lateinit var policy: PolicyStore
    private lateinit var store: CheckoutSessionStore

    private class Ctx : ToolContext {
        override val agentLabel = "main"
        override suspend fun activity(text: String, meta: JSONObject): Long = 0
        override suspend fun updateActivity(id: Long, text: String, meta: JSONObject) {}
        override suspend fun ask(question: String, options: List<String>): String? = null
        override suspend fun notify(title: String, body: String) {}
    }

    private class Gate(var outcome: BiometricOutcome = BiometricOutcome.APPROVED) : BiometricGate {
        val requests = mutableListOf<VaultGateLogic.Request>()
        override suspend fun confirm(request: VaultGateLogic.Request): BiometricOutcome {
            requests += request
            return outcome
        }
    }

    private class Page(var quote: CheckoutFlow.Quote? = CheckoutFlow.Quote("Loja X", 12990, "BRL", listOf("Café", "Bolo"))) : CheckoutPageBridge {
        var captures = 0
        override suspend fun capture(): CheckoutFlow.Quote? { captures++; return quote }
    }

    @Before fun setUp() {
        settings = SettingsStore(ApplicationProvider.getApplicationContext<Context>()); settings.resetAll()
        policy = PolicyStore(settings)
        store = CheckoutSessionStore(idGen = { "co-test" })
        CheckoutSessionStore.shared.clear()
    }

    @Test fun startCapturesQuoteFromPageAndShowsItOnBiometricApprovalCard() = runBlocking {
        assertEquals(listOf("checkout_start", "checkout_status"), CheckoutTools.names)
        val gate = Gate()
        val page = Page()
        val out = JSONObject(CheckoutStartTool(policy, store, gate, page).run(JSONObject(), Ctx()))
        assertEquals(1, page.captures)
        val req = gate.requests.single()
        assertEquals("payment", req.kind)
        assertEquals("Loja X", req.merchant)
        assertEquals("129.90", req.amount)
        assertEquals("BRL", req.currency)
        assertTrue(req.action.contains("Loja X"))
        assertTrue(req.action.contains("129.90 BRL"))
        assertTrue(req.action.contains("Café, Bolo"))
        assertEquals(listOf("Café", "Bolo"), req.fields)
        assertTrue(out.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, out.getString("stage"))
        assertFalse(out.getBoolean("canAutoSubmitPayment"))
        assertFalse(out.getBoolean("cardDataStored"))
        assertFalse(out.getBoolean("secretsAccepted"))
        assertEquals(12990, out.getJSONObject("quote").getInt("totalCents"))
        assertEquals("Café", out.getJSONObject("quote").getJSONArray("items").getString(0))
        assertTrue(out.getString("instruction").contains("no card form"))

        val status = JSONObject(CheckoutStatusTool(policy, store, gate = gate).run(JSONObject().put("id", "co-test"), Ctx()))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, status.getString("stage"))
        assertFalse(status.getBoolean("canAutoSubmitPayment"))
        val done = JSONObject(CheckoutStatusTool(policy, store, gate = gate).run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx()))
        assertTrue(done.getBoolean("completed"))
        assertEquals(CheckoutFlow.Stage.DONE.name, done.getString("stage"))
        assertEquals("user_confirmed_manual_purchase", done.getJSONObject("receipt").getString("source"))
        assertEquals(2, gate.requests.size)
    }

    @Test fun modelSuppliedQuoteIsRefusedAndMissingPageQuoteFailsClosed() = runBlocking {
        val gate = Gate()
        val page = Page()
        val start = CheckoutStartTool(policy, store, gate, page)
        val modelQuote = JSONObject().put("merchant", "Loja Falsa").put("total_cents", 100).put("currency", "USD")
        val refused = start.run(modelQuote, Ctx())
        assertTrue(refused.startsWith("invalid_input"))
        assertEquals("model args are refused before page capture", 0, page.captures)
        assertEquals("and before any biometric prompt", 0, gate.requests.size)
        assertEquals(0, store.size())

        page.quote = null
        val missing = JSONObject(start.run(JSONObject(), Ctx()))
        assertFalse(missing.getBoolean("ok"))
        assertEquals("no_page_quote", missing.getString("error"))
        assertFalse(missing.getBoolean("canAutoSubmitPayment"))
        assertEquals(1, page.captures)
        assertEquals("no approval without a page quote", 0, gate.requests.size)
        assertEquals(0, store.size())
    }

    @Test fun backgroundDeniedAndMissingApprovalNeverReachManualStage() = runBlocking {
        val bgGate = Gate(BiometricOutcome.UNAVAILABLE)
        val bg = JSONObject(CheckoutStartTool(policy, store, bgGate, Page()).run(JSONObject(), Ctx()))
        assertFalse(bg.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.AWAIT_APPROVAL.name, bg.getString("stage"))
        assertEquals(1, bgGate.requests.size)
        val deniedStore = CheckoutSessionStore(idGen = { "co-deny" })
        val deniedGate = Gate(BiometricOutcome.DENIED)
        val denied = JSONObject(CheckoutStartTool(policy, deniedStore, deniedGate, Page()).run(JSONObject(), Ctx()))
        assertFalse(denied.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, denied.getString("stage"))
        assertEquals("denied", denied.getString("blocked"))
        assertEquals(1, deniedGate.requests.size)
        val unknown = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "nope"), Ctx()))
        assertEquals("not_found", unknown.getString("error"))
    }

    @Test fun killSwitchPausesTheFlowImmediatelyAndRejectsResumeUntilUnpaused() = runBlocking {
        val gate = Gate()
        val page = Page()
        val tool = CheckoutStartTool(policy, store, gate, page)
        val out = JSONObject(tool.run(JSONObject(), Ctx()))
        assertTrue(out.getBoolean("ok"))
        policy.pause("global")
        val paused = JSONObject(CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test"), Ctx()))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, paused.getString("stage"))
        assertTrue(paused.getBoolean("paused"))
        assertFalse(paused.getBoolean("ok"))
        val blockedStartGate = Gate()
        val blockedPage = Page()
        val blockedStart = JSONObject(CheckoutStartTool(policy, CheckoutSessionStore(idGen = { "co-paused" }), blockedStartGate, blockedPage).run(JSONObject(), Ctx()))
        assertFalse(blockedStart.getBoolean("ok"))
        assertEquals(CheckoutFlow.Stage.BLOCKED.name, blockedStart.getString("stage"))
        assertEquals("paused", blockedStart.getString("blocked"))
        assertEquals("kill switch blocks before page capture", 0, blockedPage.captures)
        assertEquals("kill switch blocks before any biometric prompt", 0, blockedStartGate.requests.size)
        policy.resume("global")
    }

    @Test fun secretAndCardArgumentsAreForbiddenAndNeverStored() = runBlocking {
        val canary = "4111111111111111"
        val bad = JSONObject().put("merchant", "Loja X").put("total_cents", 100).put("currency", "USD")
            .put("pan", canary).put("cvv", "123")
        val gate = Gate()
        val page = Page()
        val out = CheckoutStartTool(policy, store, gate, page).run(bad, Ctx())
        assertTrue(out.startsWith("forbidden"))
        assertFalse(out.contains(canary))
        assertEquals(0, store.size())
        assertEquals("refused before page capture", 0, page.captures)
        assertEquals("refused before biometric prompt", 0, gate.requests.size)
        val status = CheckoutStatusTool(policy, store).run(JSONObject().put("id", "co-test").put("secret", "canary"), Ctx())
        assertTrue(status.startsWith("forbidden"))
        assertTrue(CheckoutStartTool(policy, store, gate, page).run(JSONObject(), Ctx()).contains("MANUAL_PURCHASE"))
    }

    @Test fun confirmedManualPurchaseEmitsReceiptToPersistenceHook() = runBlocking {
        val receipts = mutableListOf<JSONObject>()
        val gate = Gate()
        val tools = CheckoutTools.all(policy, store, gate = gate, pageBridge = Page()) { receipt -> receipts += JSONObject(receipt.toString()) }
        val start = tools.single { it.spec.name == "checkout_start" }
        val status = tools.single { it.spec.name == "checkout_status" }
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, started.getString("stage"))
        assertTrue(receipts.isEmpty())
        val done = JSONObject(status.run(JSONObject().put("id", "co-test").put("action", "confirm_manual_purchase"), Ctx()))
        assertTrue(done.getBoolean("completed"))
        val saved = receipts.single()
        assertEquals("Loja X", saved.getString("merchant"))
        assertEquals("129.90 BRL", saved.getString("total"))
        assertEquals(12990, saved.getInt("totalCents"))
        assertEquals("BRL", saved.getString("currency"))
        assertEquals(listOf("Café", "Bolo"), (0 until saved.getJSONArray("items").length()).map { saved.getJSONArray("items").getString(it) })
        assertEquals("user_confirmed_manual_purchase", saved.getString("source"))
        assertFalse(saved.toString().contains("4111111111111111"))
        assertEquals(2, gate.requests.size)
    }

    @Test fun approvalCardHookReceivesQuoteOutsideModelAndParsesIntoCardState() = runBlocking {
        val cards = mutableListOf<JSONObject>()
        val gate = Gate()
        val tools = CheckoutTools.all(policy, store, gate = gate, pageBridge = Page(),
            onCard = { card -> cards += JSONObject(card.toString()) })
        val start = tools.single { it.spec.name == "checkout_start" }
        val started = JSONObject(start.run(JSONObject(), Ctx()))
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, started.getString("stage"))
        assertTrue(cards.size >= 2)
        assertEquals(CheckoutFlow.Stage.AWAIT_APPROVAL.name, cards.first().getString("stage"))
        val last = cards.last()
        assertEquals(CheckoutFlow.Stage.MANUAL_PURCHASE.name, last.getString("stage"))
        val state = com.past9.phoneaos.ui.screens.CheckoutApprovalState.from(last)
        assertTrue(state != null)
        assertEquals("co-test", state!!.id)
        assertEquals("Loja X", state.merchant)
        assertEquals("129.90 BRL", state.totalLine)
        assertEquals(listOf("Café", "Bolo"), state.items)
        assertFalse(state.canAutoSubmitPayment)
        assertFalse(last.toString().contains("4111111111111111"))
    }
}
